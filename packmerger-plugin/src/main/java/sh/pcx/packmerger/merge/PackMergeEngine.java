package sh.pcx.packmerger.merge;

import com.google.gson.JsonObject;
import sh.pcx.packmerger.PackMergerBootstrap;
import sh.pcx.packmerger.config.ConfigManager;
import sh.pcx.packmerger.merge.strategy.AtlasMergeStrategy;
import sh.pcx.packmerger.merge.strategy.BlockstateMergeStrategy;
import sh.pcx.packmerger.merge.strategy.EquipmentMergeStrategy;
import sh.pcx.packmerger.merge.strategy.FontMergeStrategy;
import sh.pcx.packmerger.merge.strategy.ItemDefinitionMergeStrategy;
import sh.pcx.packmerger.merge.strategy.LanguageMergeStrategy;
import sh.pcx.packmerger.merge.strategy.MergeContext;
import sh.pcx.packmerger.merge.strategy.MergeStrategy;
import sh.pcx.packmerger.merge.strategy.ModelMergeStrategy;
import sh.pcx.packmerger.merge.strategy.ModelPolicy;
import sh.pcx.packmerger.merge.strategy.PackMcmetaMergeStrategy;
import sh.pcx.packmerger.merge.strategy.SoundsMergeStrategy;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import java.util.function.Supplier;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import sh.pcx.packmerger.PluginLogger;

/**
 * Core merge engine that combines multiple Minecraft resource packs into a single output zip.
 *
 * <p>The merge strategy is priority-based: packs are processed from lowest to highest priority
 * so that higher-priority files overwrite lower-priority ones. This applies to non-JSON files
 * (textures, sounds, etc.) which use a simple last-write-wins approach.</p>
 *
 * <p>Certain JSON files receive format-specific merge treatment via registered
 * {@link MergeStrategy} implementations instead of being overwritten. Each strategy
 * encapsulates the correct semantics for its format — e.g. the model strategy concat-
 * dedups {@code overrides} arrays so that two packs adding CustomModelData to the
 * same vanilla item (the QualityArmory compatibility case) both survive. See the
 * {@code sh.pcx.packmerger.merge.strategy} package.</p>
 *
 * <p>The engine also supports custom overrides: placing a {@code pack.mcmeta} or
 * {@code pack.png} directly in the packs folder (not inside a pack) overrides the
 * merged pack's metadata and icon regardless of priority.</p>
 *
 * <p>Called from {@link PackMerger#mergeAndUpload} on an async thread. This class
 * does not interact with the Bukkit API and is safe to run off the main thread.</p>
 *
 * @see JsonMerger
 * @see PackValidator
 * @see PackMerger#mergeAndUpload(org.bukkit.command.CommandSender)
 */
public class PackMergeEngine {

    /** Reference to the owning plugin for config access and logging. */
    private final PackMergerBootstrap plugin;

    /** Colored console logger. */
    private final PluginLogger logger;

    /**
     * JSON merge strategies checked in registration order — the first matching
     * strategy is used, so list more specific patterns before more general ones.
     */
    private final List<MergeStrategy> mergeStrategies;

    /**
     * Populated during the most recent {@link #merge()} call; {@code null} until
     * the first merge completes. Exposes which pack contributed each output file.
     */
    private MergeProvenance lastProvenance;

    /** Packs the most recent {@link #merge()} left out (unreadable, or over a merge.limits cap). */
    private volatile List<String> lastRejectedPacks = List.of();

    /** What the output optimisation of the most recent merge did ({@code null} when it was off). */
    private volatile OutputOptimizer.Result lastOptimization;

    /** Supplies the running Minecraft version (for the generated default pack.mcmeta). */
    private final Supplier<String> minecraftVersion;

    /**
     * Creates a new merge engine instance.
     *
     * @param plugin the owning PackMergerBootstrap plugin
     */
    public PackMergeEngine(PackMergerBootstrap plugin) {
        this.plugin = plugin;
        this.logger = plugin.getPluginLogger();
        this.minecraftVersion = () -> plugin.getPlatform().minecraftVersion();
        // Read on every merge so /pm reload applies a changed merge.model-policy.
        Supplier<ModelPolicy> modelPolicy = () -> plugin.getConfigManager().getModelPolicy();
        // Every assets/ pattern also matches the same path inside an overlay directory.
        this.mergeStrategies = List.of(
                new PackMcmetaMergeStrategy(),    // pack.mcmeta — overlays.entries concat dedup by directory, format range repair
                new SoundsMergeStrategy(),        // sounds.json — checked before models/ to avoid shadowing
                new ModelMergeStrategy(modelPolicy),      // models/**.json — overrides dedup by predicate, sorted by CMD; rest per model-policy
                new BlockstateMergeStrategy(modelPolicy), // blockstates/**.json — multipart dedup by when; rest per model-policy
                new AtlasMergeStrategy(),         // atlases/**.json — sources concat (1.19.3+)
                new ItemDefinitionMergeStrategy(),// items/**.json    — range_dispatch/select union, else high wins whole (1.21.4+)
                new EquipmentMergeStrategy(),     // equipment/**.json — deep-merge (1.21.2+)
                new FontMergeStrategy(),          // font/**.json — providers concat
                new LanguageMergeStrategy()       // lang/**.json — translation-key union
        );
    }

    /**
     * Performs the full merge of all discovered resource packs and writes the output zip.
     *
     * <p>The merge process:</p>
     * <ol>
     *   <li>Discover available packs in the packs folder (zips and directories)</li>
     *   <li>Build a priority-ordered pack list, factoring in per-server configs</li>
     *   <li>Iterate packs from lowest to highest priority, merging files into memory
     *       ({@link PackAssembler}; bounded by {@code merge.limits})</li>
     *   <li>Apply custom pack.mcmeta/pack.png overrides if present</li>
     *   <li>Generate a default pack.mcmeta if none exists</li>
     *   <li>Write the final zip to the output folder</li>
     * </ol>
     *
     * @return the output zip {@link File}, or {@code null} if no packs were found or the merge
     *         produced no files
     * @throws IOException if reading source packs or writing the output zip fails
     */
    /** @return the format-aware JSON strategies, in match order (shared with cluster staging) */
    public List<MergeStrategy> getMergeStrategies() {
        return mergeStrategies;
    }

    public File merge() throws IOException {
        return merge(null);
    }

    /**
     * Like {@link #merge()}, but writes the output zip to {@code targetOverride}
     * instead of {@link PackMerger#getOutputFile()}. Callers that want
     * rollback-on-validation-failure pass a temp file here, validate the result,
     * and then atomically rename to the real output if validation passed.
     *
     * <p>The provenance sidecar ({@code <target>.provenance.json}) is written
     * alongside {@code targetOverride} with the same name stem, so rollback
     * can delete both together.</p>
     *
     * @param targetOverride the target zip location, or {@code null} to use
     *                       {@link PackMerger#getOutputFile()} (legacy path)
     */
    public File merge(File targetOverride) throws IOException {
        File packsFolder = plugin.getPacksFolder();
        ConfigManager config = plugin.getConfigManager();

        // Step 1: Discover available packs (zips and directories with assets/ or pack.mcmeta)
        List<String> availablePacks = discoverPacks(packsFolder);
        if (availablePacks.isEmpty()) {
            logger.warning("No resource packs found in " + packsFolder.getAbsolutePath());
            return null;
        }

        logger.merge("Discovered " + availablePacks.size() + " pack(s): " + availablePacks);

        // Step 2: Build ordered pack list based on priority config and per-server settings
        List<String> orderedPacks = buildPackOrder(availablePacks, config);

        logger.merge("Merge order (highest priority first): " + orderedPacks);

        // Check for custom pack.mcmeta and pack.png overrides placed directly in the packs folder
        File customMcmeta = new File(packsFolder, "pack.mcmeta");
        File customIcon = new File(packsFolder, "pack.png");

        // Step 3: Merge all packs. The assembler holds the output in memory (bounded by
        // merge.limits) and applies each pack whole or not at all.
        PackAssembler assembler = new PackAssembler(mergeStrategies, config.getMergeLimits(),
                config.isStripJunkFiles(), new PackAssembler.Log() {
                    @Override
                    public void warning(String message) {
                        logger.warning(message);
                    }

                    @Override
                    public void debug(String message) {
                        logger.debug(message);
                    }
                });
        List<String> rejected = new ArrayList<>();

        // Process packs in REVERSE order (lowest priority first) so that higher-priority
        // packs overwrite lower-priority ones for plain files, or take precedence in the
        // JSON merge strategies
        for (int i = orderedPacks.size() - 1; i >= 0; i--) {
            String packName = orderedPacks.get(i);
            File packFile = resolvePackFile(packsFolder, packName);

            if (!packFile.exists()) {
                logger.warning("Pack not found: " + packName + " (skipping)");
                continue;
            }
            if (!packFile.isDirectory() && !packFile.getName().endsWith(".zip")) continue;

            int filesBefore = assembler.fileCount();
            PackAssembler.Result result = assembler.addPack(packName, packFile);
            if (result.rejected()) {
                logger.error("Pack left out of the merge: " + packName + " — " + result.rejection());
                rejected.add(packName);
                continue;
            }
            logger.merge("Merged pack: " + packName + " (" + (assembler.fileCount() - filesBefore) + " new files)");
        }
        this.lastRejectedPacks = List.copyOf(rejected);

        // Step 4: Apply custom overrides — these take precedence over everything
        if (customMcmeta.exists() && customMcmeta.isFile()) {
            logger.merge("Using custom pack.mcmeta from packs folder");
            assembler.applyCustomMcmeta(Files.readAllBytes(customMcmeta.toPath()), "<custom:pack.mcmeta>");
        }

        if (customIcon.exists() && customIcon.isFile()) {
            logger.merge("Using custom pack.png from packs folder");
            assembler.putExternal("pack.png", Files.readAllBytes(customIcon.toPath()), "<custom:pack.png>");
        }

        // Step 5: Ensure a pack.mcmeta exists — Minecraft requires it for valid resource
        // packs. The format is the running server's, so the generated file is not
        // reported (or shown to players) as made for another version.
        int defaultFormat = PackFormatRegistry.formatOrNewest(minecraftVersion.get());
        if (assembler.ensurePackMcmeta(defaultFormat)) {
            logger.merge("No pack.mcmeta found, generating default (pack format " + defaultFormat + ")");
        }

        // Step 6: Serialize merged JSON objects back into bytes
        Map<String, byte[]> mergedFiles = assembler.finish();
        MergeProvenance.Builder provenance = assembler.provenance();

        if (mergedFiles.isEmpty()) {
            logger.warning("No files to merge after processing all packs");
            return null;
        }

        // Step 7: Write the output zip. Callers that want rollback-on-validation-failure
        // pass a temp target via {@link #merge(File)}; the default merge() writes
        // directly to plugin.getOutputFile() for backwards compatibility.
        File outputFile = targetOverride != null ? targetOverride : plugin.getOutputFile();
        outputFile.getParentFile().mkdirs();

        // Step 6b: Optional output optimisation (merge.optimization; all off by default).
        OutputOptimizer.Options optimization = config.getOutputOptimization();
        OutputOptimizer.Result optimized = null;
        if (optimization.minifyJson() || optimization.pruneOrphans()) {
            optimized = OutputOptimizer.optimize(mergedFiles, optimization);
            for (String path : optimized.pruned()) provenance.remove(path);
        }
        this.lastOptimization = optimized;

        DeterministicZip.write(outputFile, mergedFiles, config.getCompressionLevel(), optimization.storePrecompressed());

        // Log the final file size for operator awareness
        long sizeBytes = outputFile.length();
        String sizeStr = formatSize(sizeBytes);
        logger.merge("Merged pack written: " + outputFile.getName() + " (" + sizeStr + ")");
        if (optimized != null) {
            logger.merge("Output optimisation: " + optimized.describe());
            if (!optimized.pruned().isEmpty()) {
                logger.debug("Pruned orphan files: " + optimized.pruned());
            }
        }
        if (optimization.storePrecompressed()) {
            logger.debug("PNG and OGG entries stored uncompressed (merge.optimization.store-precompressed)");
        }

        // Warn if the pack exceeds the configured size threshold
        int warningMb = config.getSizeWarningMb();
        if (warningMb > 0) {
            long sizeMb = sizeBytes / (1024 * 1024);
            if (sizeMb > warningMb) {
                logger.warning("Merged pack is " + sizeStr +
                        ", which exceeds the configured threshold of " + warningMb +
                        " MB. Large packs may cause download failures for players on slow connections.");
            }
        }

        // Freeze provenance and persist alongside the output zip so restarts
        // don't blank the state for /pm inspect and API consumers.
        this.lastProvenance = provenance.build(orderedPacks, Instant.now());
        int noted = this.lastProvenance.notedCount();
        if (noted > 0) {
            logger.merge(noted + " file(s) have merge notes (collisions resolved or metadata repaired); "
                    + "see /pm inspect collisions or the provenance sidecar");
        }
        writeProvenance(outputFile, this.lastProvenance);

        return outputFile;
    }

    /**
     * A merge written for {@code /pm preview}: the file plus what {@link #merge(File)} would
     * have recorded, which the engine's own "last merge" state does not take on.
     */
    public record Candidate(File file, MergeProvenance provenance, List<String> rejectedPacks,
                            OutputOptimizer.Result optimization) {}

    /**
     * Merges into {@code target} like {@link #merge(File)}, but leaves the engine's record
     * of the last merge (provenance for {@code /pm inspect}, rejected packs, optimisation)
     * as it was. The caller must hold the merge lock so no real merge runs meanwhile.
     *
     * @return the candidate, or {@code null} if there was nothing to merge
     */
    public Candidate mergeCandidate(File target) throws IOException {
        MergeProvenance provenance = lastProvenance;
        List<String> rejected = lastRejectedPacks;
        OutputOptimizer.Result optimization = lastOptimization;
        try {
            File file = merge(target);
            return file == null ? null : new Candidate(file, lastProvenance, lastRejectedPacks, lastOptimization);
        } finally {
            lastProvenance = provenance;
            lastRejectedPacks = rejected;
            lastOptimization = optimization;
        }
    }

    /**
     * @return the provenance of the most recent successful merge, or {@code null}
     *         if no merge has completed yet during this plugin's lifetime
     */
    public MergeProvenance getLastProvenance() {
        return lastProvenance;
    }

    /**
     * @return the packs the most recent merge left out because they could not be read
     *         or broke a {@code merge.limits} cap (empty when every pack was merged)
     */
    public List<String> getLastRejectedPacks() {
        return lastRejectedPacks;
    }

    /** @return what {@code merge.optimization} did in the most recent merge, or {@code null} if it was off */
    public OutputOptimizer.Result getLastOptimization() {
        return lastOptimization;
    }

    /**
     * Overwrites the in-memory provenance state, used on plugin startup to
     * restore from the on-disk {@code .merge-provenance.json} so the inspect
     * command has data before any merge runs.
     */
    public void setLastProvenance(MergeProvenance provenance) {
        this.lastProvenance = provenance;
    }

    /**
     * Writes provenance to {@code <outputFile>.provenance.json} (sidecar to the
     * output zip) so rollback-on-validation-failure can delete the zip and its
     * provenance as a pair. Failures are logged but never propagate — provenance
     * is diagnostic, not load-bearing.
     */
    private void writeProvenance(File outputFile, MergeProvenance provenance) {
        File provenanceFile = provenanceSidecar(outputFile);
        try {
            Files.writeString(provenanceFile.toPath(), provenance.toJson(), StandardCharsets.UTF_8);
            logger.debug("Wrote merge provenance: " + provenanceFile.getName());
        } catch (IOException e) {
            logger.warning("Failed to persist merge provenance (" + e.getMessage() + ")");
        }
    }

    /**
     * @return the canonical provenance sidecar path for a given merged pack zip
     */
    public static File provenanceSidecar(File zipFile) {
        return new File(zipFile.getParentFile(), zipFile.getName() + ".provenance.json");
    }

    /**
     * Discovers valid resource packs in the given folder.
     *
     * <p>A file is considered a pack if it is either a {@code .zip} file or a directory
     * containing {@code pack.mcmeta} or an {@code assets/} subdirectory. Custom override
     * files ({@code pack.mcmeta}, {@code pack.png}) and hidden files are excluded.</p>
     *
     * @param packsFolder the directory to scan
     * @return a list of pack filenames/directory names found
     */
    private List<String> discoverPacks(File packsFolder) {
        List<String> packs = new ArrayList<>();
        File[] files = packsFolder.listFiles();
        if (files == null) return packs;

        for (File file : files) {
            String name = file.getName();
            // Skip custom override files — these are applied after the merge
            if (name.equals("pack.mcmeta") || name.equals("pack.png")) continue;
            // Skip hidden/dot files (includes .remote-cache/ which is handled below)
            if (name.startsWith(".")) continue;

            if (file.isDirectory()) {
                // Validate the directory looks like a resource pack
                if (new File(file, "pack.mcmeta").exists() || new File(file, "assets").exists()) {
                    packs.add(name);
                }
            } else if (name.endsWith(".zip")) {
                packs.add(name);
            }
        }

        // Also enumerate remote-cache packs by alias (filename without .zip).
        // Admins reference these in priority: as just "<alias>".
        addStagedAliases(new File(packsFolder, ".remote-cache"), packs);
        // And plugin-sourced packs staged from other installed plugins
        // (Oraxen, Nexo, ItemsAdder, …), referenced by their adapter alias.
        addStagedAliases(new File(packsFolder, ".plugin-packs"), packs);
        // And packs registered by other plugins through the API.
        addStagedAliases(new File(packsFolder, ".api-packs"), packs);
        return packs;
    }

    /** Adds every {@code <alias>.zip} in a staging dir to {@code packs} as "{@code <alias>}". */
    private void addStagedAliases(File stageDir, List<String> packs) {
        if (!stageDir.isDirectory()) return;
        File[] cached = stageDir.listFiles();
        if (cached == null) return;
        for (File f : cached) {
            String n = f.getName();
            if (!n.endsWith(".zip")) continue;
            packs.add(n.substring(0, n.length() - ".zip".length()));
        }
    }

    /**
     * Resolves a pack name (as referenced in priority lists) to its actual
     * file location. Local packs live directly in {@code packs/} and their
     * name is the filename; remote-cache packs live in
     * {@code packs/.remote-cache/&lt;alias&gt;.zip} and their name is the alias
     * without the extension.
     */
    private File resolvePackFile(File packsFolder, String packName) {
        File direct = new File(packsFolder, packName);
        if (direct.exists()) return direct;
        File remoteCached = new File(new File(packsFolder, ".remote-cache"), packName + ".zip");
        if (remoteCached.exists()) return remoteCached;
        File pluginStaged = new File(new File(packsFolder, ".plugin-packs"), packName + ".zip");
        if (pluginStaged.exists()) return pluginStaged;
        File apiStaged = new File(new File(packsFolder, ".api-packs"), packName + ".zip");
        if (apiStaged.exists()) return apiStaged;
        return direct;  // return the direct path so the "not found" warning still has a sensible message
    }

    /**
     * Builds the final ordered pack list based on the global priority configuration
     * and per-server include/exclude rules.
     *
     * <p>The ordering logic:</p>
     * <ol>
     *   <li>Packs listed in the priority config are added first, in config order,
     *       excluding any packs in the server's exclude list</li>
     *   <li>Packs found on disk but not in any config are appended at lowest priority
     *       with a console warning</li>
     *   <li>Server-specific additional packs are appended last (below global packs)</li>
     * </ol>
     *
     * @param available the list of pack names discovered on disk
     * @param config    the configuration manager for priority and server-pack settings
     * @return the final ordered list (first = highest priority)
     */
    private List<String> buildPackOrder(List<String> available, ConfigManager config) {
        List<String> priority = new ArrayList<>(config.getPriority());
        List<String> ordered = new ArrayList<>();

        // Resolve per-server include/exclude rules
        ConfigManager.ServerPackConfig serverConfig = config.getServerPackConfig();
        Set<String> excluded = new HashSet<>();
        List<String> additional = new ArrayList<>();

        if (serverConfig != null) {
            excluded.addAll(serverConfig.exclude());
            additional.addAll(serverConfig.additional());
        }

        // First pass: add packs from the priority list in order, respecting server exclusions
        for (String pack : priority) {
            if (available.contains(pack) && !excluded.contains(pack)) {
                ordered.add(pack);
            }
        }

        // Second pass: add packs that exist on disk but aren't in any config list
        // These are sorted by filename (so numeric prefixes like 01_, 02_ are respected)
        List<String> unlisted = new ArrayList<>();
        for (String pack : available) {
            if (!priority.contains(pack) && !additional.contains(pack) && !excluded.contains(pack)) {
                unlisted.add(pack);
            }
        }
        Collections.sort(unlisted);
        ordered.addAll(unlisted);

        // Third pass: add server-specific additional packs at lowest priority (below global)
        for (String pack : additional) {
            if (available.contains(pack) && !ordered.contains(pack)) {
                ordered.add(pack);
            }
        }

        return ordered;
    }

    /**
     * Formats a byte count as a human-readable size string (B, KB, MB, or GB).
     *
     * @param bytes the size in bytes
     * @return a formatted string like "1.5 MB"
     */
    private String formatSize(long bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024) return String.format("%.1f KB", bytes / 1024.0);
        if (bytes < 1024L * 1024 * 1024) return String.format("%.1f MB", bytes / (1024.0 * 1024));
        return String.format("%.1f GB", bytes / (1024.0 * 1024 * 1024));
    }
}
