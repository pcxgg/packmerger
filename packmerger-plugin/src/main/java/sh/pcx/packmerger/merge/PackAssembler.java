package sh.pcx.packmerger.merge;

import com.google.gson.JsonObject;
import sh.pcx.packmerger.merge.strategy.MergeContext;
import sh.pcx.packmerger.merge.strategy.MergeStrategy;
import sh.pcx.packmerger.merge.strategy.PackMcmetaMergeStrategy;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * The Bukkit-free core of a merge: packs are added from lowest to highest priority and
 * the result is the map of output paths to bytes that {@link DeterministicZip} writes.
 *
 * <p>Rules this class owns:</p>
 * <ul>
 *   <li><b>A pack is applied whole or not at all.</b> A pack is read completely first
 *       (under the {@link MergeLimits}); only when that worked are its files applied.
 *       A pack that cannot be read, or breaks a cap, leaves no trace in the output.</li>
 *   <li><b>Caps.</b> One file may not exceed {@code maxEntryBytes}; everything held may
 *       not exceed {@code maxTotalBytes} or {@code maxEntries}. The total is checked
 *       before a pack is applied against what is already held plus the pack's own files
 *       (files the pack would overwrite are not subtracted), so the cap is also a bound
 *       on the memory in use while the pack is being read.</li>
 *   <li><b>Entry names.</b> Entries with a {@code ..} path segment are skipped.</li>
 *   <li><b>Priority on unparsable JSON.</b> For a path that has a merge strategy, the
 *       highest-priority pack always decides the output. If its file is not a JSON
 *       object it cannot be merged, so it is written as the raw bytes it shipped and
 *       everything lower-priority packs contributed to that path is dropped; the
 *       provenance records it as the winner with a note, and validation reports the
 *       invalid JSON. If a lower-priority file is the unparsable one, it is dropped as
 *       soon as a higher-priority pack ships valid JSON for the path.</li>
 *   <li><b>A strategy that throws</b> on unexpected content does not abort the pack: the
 *       higher-priority file wins whole and the failure is recorded as a note.</li>
 * </ul>
 */
public final class PackAssembler {

    /** Where the assembler reports what it did (the engine wires this to the console). */
    public interface Log {
        void warning(String message);

        void debug(String message);
    }

    /** Thrown while reading a pack that must be left out of the merge. */
    static final class PackRejectedException extends IOException {
        PackRejectedException(String message) {
            super(message);
        }
    }

    /**
     * Outcome of {@link #addPack}.
     *
     * @param rejection why the pack was left out, or {@code null} if it was applied
     * @param files     how many of its files were applied
     */
    public record Result(String rejection, int files) {
        public boolean rejected() {
            return rejection != null;
        }
    }

    /** Filenames (lowercase) considered junk/OS metadata. */
    private static final Set<String> JUNK_FILES = Set.of(
            ".ds_store", "thumbs.db", "desktop.ini", ".gitignore", ".gitattributes");

    /** Directory names (lowercase) considered junk. */
    private static final Set<String> JUNK_DIRS = Set.of("__macosx", ".git");

    private static final String MCMETA = "pack.mcmeta";

    private final List<MergeStrategy> strategies;
    private final MergeLimits limits;
    private final boolean stripJunk;
    private final Log log;

    /** Raw output files (no strategy, or unparsable JSON), keyed by normalized path. */
    private final Map<String, byte[]> files = new LinkedHashMap<>();
    /** Parsed JSON of strategy-merged paths, serialised by {@link #finish()}. */
    private final Map<String, JsonObject> json = new LinkedHashMap<>();
    /** Bytes accounted per path (for strategy-merged JSON: the sum of its sources). */
    private final Map<String, Long> sizes = new HashMap<>();
    private long totalBytes;
    private final MergeProvenance.Builder provenance = new MergeProvenance.Builder();

    public PackAssembler(List<MergeStrategy> strategies, MergeLimits limits, boolean stripJunk, Log log) {
        this.strategies = List.copyOf(strategies);
        this.limits = limits == null ? MergeLimits.UNLIMITED : limits;
        this.stripJunk = stripJunk;
        this.log = log;
    }

    /** One file of a pack, read into memory. */
    private record SourceFile(String path, byte[] data) {}

    /**
     * Reads {@code packFile} (a zip or an unzipped pack directory) and, if that worked
     * within the caps, applies its files on top of what was added before. Call this from
     * the lowest-priority pack to the highest.
     */
    public Result addPack(String packName, File packFile) {
        List<SourceFile> read;
        try {
            read = packFile.isDirectory() ? readDirectory(packFile.toPath()) : readZip(packFile);
        } catch (PackRejectedException e) {
            return new Result(e.getMessage(), 0);
        } catch (IOException | RuntimeException e) {
            // ZipFile reports a corrupt archive as ZipException or, for some damage, as an
            // unchecked exception; either way nothing of the pack has been applied yet.
            return new Result("could not be read (" + e.getClass().getSimpleName() + ": " + e.getMessage() + ")", 0);
        }

        long packBytes = 0;
        for (SourceFile f : read) packBytes += f.data().length;
        if (limits.totalTooLarge(totalBytes + packBytes)) {
            return new Result("adding its " + MergeLimits.describe(packBytes) + " (uncompressed) to the "
                    + MergeLimits.describe(totalBytes) + " already merged exceeds merge.limits.max-total-size-mb ("
                    + MergeLimits.describe(limits.maxTotalBytes()) + ")", 0);
        }
        if (limits.tooManyEntries((long) fileCount() + read.size())) {
            return new Result("adding its " + read.size() + " files to the " + fileCount()
                    + " already merged exceeds merge.limits.max-entries (" + limits.maxEntries() + ")", 0);
        }

        for (SourceFile f : read) apply(f.path(), f.data(), packName);
        return new Result(null, read.size());
    }

    // ---------------------------------------------------------------------
    // Reading
    // ---------------------------------------------------------------------

    private List<SourceFile> readZip(File zipFile) throws IOException {
        List<SourceFile> out = new ArrayList<>();
        int unsafe = 0;
        long packBytes = 0;
        try (ZipFile zf = new ZipFile(zipFile)) {
            if (limits.tooManyEntries(zf.size())) {
                throw new PackRejectedException("it has " + zf.size() + " entries, more than merge.limits.max-entries ("
                        + limits.maxEntries() + ")");
            }
            // Many third-party packs are zipped with a wrapper folder (MyPack/assets/...).
            String rootPrefix = detectRootPrefix(zf);
            if (rootPrefix != null) {
                log.debug("Stripping root folder prefix '" + rootPrefix + "' from " + zipFile.getName());
            }

            Enumeration<? extends ZipEntry> entries = zf.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                if (entry.isDirectory()) continue;

                String path = normalizePath(entry.getName());
                if (path.isEmpty()) continue;
                if (hasParentSegment(path)) {
                    unsafe++;
                    continue;
                }
                if (rootPrefix != null) {
                    if (path.startsWith(rootPrefix)) path = path.substring(rootPrefix.length());
                    if (path.isEmpty()) continue;
                }
                if (stripJunk && isJunkFile(path)) {
                    log.debug("Stripping junk: " + path);
                    continue;
                }

                // The declared size is only a hint (and can lie); the read below is bounded too.
                if (limits.entryTooLarge(entry.getSize())) throw entryTooLarge(path, entry.getSize());
                byte[] data;
                try (InputStream is = zf.getInputStream(entry)) {
                    data = readBounded(is, path);
                }
                packBytes += data.length;
                if (limits.totalTooLarge(packBytes)) throw packTooLarge(packBytes);
                out.add(new SourceFile(path, data));
            }
        }
        warnUnsafe(zipFile.getName(), unsafe);
        return out;
    }

    private List<SourceFile> readDirectory(Path base) throws IOException {
        List<SourceFile> out = new ArrayList<>();
        List<Path> regular;
        try (var stream = Files.walk(base)) {
            regular = stream.filter(Files::isRegularFile).toList();
        }
        int unsafe = 0;
        long packBytes = 0;
        for (Path filePath : regular) {
            String path = normalizePath(base.relativize(filePath).toString());
            if (path.isEmpty()) continue;
            if (hasParentSegment(path)) {
                unsafe++;
                continue;
            }
            if (stripJunk && isJunkFile(path)) {
                log.debug("Stripping junk: " + path);
                continue;
            }
            byte[] data;
            try {
                if (limits.entryTooLarge(Files.size(filePath))) throw entryTooLarge(path, Files.size(filePath));
                try (InputStream is = Files.newInputStream(filePath)) {
                    data = readBounded(is, path);
                }
            } catch (PackRejectedException e) {
                throw e;
            } catch (IOException e) {
                // A single unreadable file in a pack folder (locked, mid-write) is skipped, as before.
                log.warning("Failed to read file: " + filePath + " (" + e.getMessage() + ")");
                continue;
            }
            packBytes += data.length;
            if (limits.totalTooLarge(packBytes)) throw packTooLarge(packBytes);
            if (limits.tooManyEntries(out.size() + 1L)) {
                throw new PackRejectedException("it has more than merge.limits.max-entries (" + limits.maxEntries()
                        + ") files");
            }
            out.add(new SourceFile(path, data));
        }
        warnUnsafe(base.getFileName().toString(), unsafe);
        return out;
    }

    /** Reads a stream fully, failing as soon as it yields more than the per-file cap. */
    private byte[] readBounded(InputStream in, String path) throws IOException {
        long cap = limits.maxEntryBytes();
        if (cap <= 0) return in.readAllBytes();
        // Ask for one byte more than allowed: getting it proves the file is over the cap
        // without reading (or inflating) the rest of it.
        byte[] data = in.readNBytes((int) Math.min(Integer.MAX_VALUE - 8L, cap + 1));
        if (data.length > cap) throw entryTooLarge(path, -1);
        return data;
    }

    private PackRejectedException entryTooLarge(String path, long size) {
        return new PackRejectedException("its file " + path + " is "
                + (size >= 0 ? MergeLimits.describe(size) : "larger than the cap") + " uncompressed, over "
                + "merge.limits.max-entry-size-mb (" + MergeLimits.describe(limits.maxEntryBytes()) + ")");
    }

    private PackRejectedException packTooLarge(long sizeSoFar) {
        return new PackRejectedException("it is larger than merge.limits.max-total-size-mb ("
                + MergeLimits.describe(limits.maxTotalBytes()) + ") on its own (stopped reading at "
                + MergeLimits.describe(sizeSoFar) + " uncompressed)");
    }

    private void warnUnsafe(String pack, int unsafe) {
        if (unsafe > 0) {
            log.warning("Skipped " + unsafe + " entr" + (unsafe == 1 ? "y" : "ies") + " of " + pack
                    + " whose path contains a '..' segment");
        }
    }

    /** @return {@code true} if a normalized path has a {@code ..} segment (it would escape the pack root) */
    static boolean hasParentSegment(String normalizedPath) {
        for (String segment : normalizedPath.split("/")) {
            if (segment.equals("..")) return true;
        }
        return false;
    }

    /**
     * Detects whether all entries in a zip share a common root folder (the zip contains
     * {@code MyPack/assets/...} instead of {@code assets/...}).
     *
     * @return the prefix to strip (e.g. {@code "MyPack/"}), or {@code null}
     */
    private static String detectRootPrefix(ZipFile zf) {
        boolean hasRootAssets = false;
        boolean hasRootMcmeta = false;
        Set<String> topLevelDirs = new HashSet<>();

        Enumeration<? extends ZipEntry> entries = zf.entries();
        while (entries.hasMoreElements()) {
            String name = normalizePath(entries.nextElement().getName());
            if (name.isEmpty()) continue;
            if (name.startsWith("assets/") || name.equals("assets")) hasRootAssets = true;
            if (name.equals(MCMETA)) hasRootMcmeta = true;
            int slash = name.indexOf('/');
            if (slash > 0) topLevelDirs.add(name.substring(0, slash));
        }
        if (hasRootAssets || hasRootMcmeta) return null;

        if (topLevelDirs.size() == 1) {
            String prefix = topLevelDirs.iterator().next() + "/";
            entries = zf.entries();
            while (entries.hasMoreElements()) {
                String name = normalizePath(entries.nextElement().getName());
                if (name.startsWith(prefix + "assets/") || name.equals(prefix + MCMETA)) return prefix;
            }
        }
        return null;
    }

    /** Hidden/dot files, OS metadata, VCS files and anything inside a junk directory. */
    static boolean isJunkFile(String path) {
        String lower = path.toLowerCase(Locale.ROOT).replace('\\', '/');
        String fileName = lower.contains("/") ? lower.substring(lower.lastIndexOf('/') + 1) : lower;
        if (fileName.startsWith(".")) return true;
        if (JUNK_FILES.contains(fileName)) return true;
        for (String part : lower.split("/")) {
            if (JUNK_DIRS.contains(part)) return true;
        }
        return false;
    }

    /** Backslashes to forward slashes, leading slashes stripped. */
    static String normalizePath(String path) {
        return path.replace('\\', '/').replaceAll("^/+", "");
    }

    // ---------------------------------------------------------------------
    // Applying
    // ---------------------------------------------------------------------

    /** Applies one file of {@code packName}, which has higher priority than everything applied so far. */
    private void apply(String path, byte[] data, String packName) {
        MergeStrategy strategy = findStrategy(path);
        if (strategy == null) {
            // No strategy: the higher-priority pack's file replaces the lower one.
            putRaw(path, data);
            provenance.record(path, packName, null, false);
            return;
        }

        JsonObject newJson = JsonMerger.parseJson(new String(data, StandardCharsets.UTF_8));
        if (newJson == null) {
            // Not mergeable. This pack outranks everything before it, so its bytes win as
            // they are; a merged JSON from lower packs must not overwrite them later.
            String lower = provenance.winnerOf(path);
            boolean hadLower = json.remove(path) != null || files.containsKey(path);
            putRaw(path, data);
            provenance.recordRawOverride(path, packName);
            String msg = "Invalid JSON in mergeable file " + path + " from " + packName
                    + ": it cannot be merged and is written as raw bytes"
                    + (hadLower && lower != null
                    ? "; the content from lower-priority pack(s) (last: " + lower + ") is dropped because "
                    + packName + " has higher priority" : "");
            log.warning(msg);
            provenance.note(path, msg);
            return;
        }

        JsonObject existing = json.get(path);
        if (existing == null) {
            // First parsable occurrence. A lower pack's unparsable raw copy is superseded.
            if (files.remove(path) != null) {
                String msg = "replaced the unparsable copy from " + provenance.winnerOf(path) + " with the valid JSON from "
                        + packName;
                log.debug("Merge note for " + path + ": " + msg);
                provenance.note(path, msg);
            }
            json.put(path, newJson);
            account(path, data.length);
            provenance.record(path, packName, strategy.name(), false);
            return;
        }

        // Warnings and notes go to the console and into the provenance record, so
        // /pm inspect shows which packs collided and what was rewritten.
        MergeContext ctx = new MergeContext(path, packName, provenance.winnerOf(path),
                msg -> {
                    log.warning(msg);
                    provenance.note(path, msg);
                },
                msg -> {
                    log.debug("Merge note for " + path + ": " + msg);
                    provenance.note(path, msg);
                });
        JsonObject merged;
        boolean wasMerged = true;
        try {
            merged = strategy.merge(newJson, existing, ctx);
        } catch (RuntimeException e) {
            // Unexpected shapes (a string where an array belongs, ...) must not abort the
            // pack half-applied: the higher-priority file wins whole.
            ctx.warn(path + " from " + packName + " could not be merged with " + ctx.lowLabel() + " ("
                    + e.getClass().getSimpleName() + ": " + e.getMessage() + "); " + packName + " wins whole");
            merged = newJson;
            wasMerged = false;
        }
        json.put(path, merged);
        account(path, sizes.getOrDefault(path, 0L) + data.length);
        provenance.record(path, packName, strategy.name(), wasMerged);
        log.debug("JSON merged (" + strategy.name() + "): " + path);
    }

    private void putRaw(String path, byte[] data) {
        json.remove(path);
        files.put(path, data);
        account(path, data.length);
    }

    private void account(String path, long size) {
        Long old = sizes.put(path, size);
        totalBytes += size - (old == null ? 0 : old);
    }

    private MergeStrategy findStrategy(String path) {
        for (MergeStrategy s : strategies) {
            if (s.matches(path)) return s;
        }
        return null;
    }

    // ---------------------------------------------------------------------
    // Overrides and output
    // ---------------------------------------------------------------------

    /**
     * Applies the operator's {@code packs/pack.mcmeta}. It replaces the merged metadata,
     * except that the merged {@code overlays} and {@code filter} blocks are kept (see
     * {@link PackMcmetaMergeStrategy#applyCustom}); when the merge has none, or the
     * custom file is not a JSON object, the file is used byte for byte.
     */
    public void applyCustomMcmeta(byte[] custom, String source) {
        JsonObject merged = json.get(MCMETA);
        JsonObject customJson = JsonMerger.parseJson(new String(custom, StandardCharsets.UTF_8));
        List<String> notes = new ArrayList<>();
        JsonObject combined = null;
        if (customJson == null) {
            if (merged != null && (merged.has("overlays") || merged.has("filter"))) {
                notes.add("the custom pack.mcmeta is not a JSON object, so the overlays/filter declared by the "
                        + "merged packs could not be carried over");
            }
        } else {
            MergeContext ctx = new MergeContext(MCMETA, "the custom pack.mcmeta", "the merged packs",
                    notes::add, notes::add);
            combined = PackMcmetaMergeStrategy.applyCustom(customJson, merged, ctx);
            if (combined != null) {
                notes.add(0, "kept the overlays/filter declared by the merged packs alongside the custom pack.mcmeta");
            }
        }
        byte[] bytes = combined == null ? custom : JsonMerger.toJson(combined).getBytes(StandardCharsets.UTF_8);
        putRaw(MCMETA, bytes);
        provenance.recordExternal(MCMETA, source);
        for (String note : notes) {
            log.warning("pack.mcmeta: " + note);
            provenance.note(MCMETA, note);
        }
    }

    /** Puts a file that does not come from a pack (the custom {@code pack.png}). */
    public void putExternal(String path, byte[] data, String source) {
        putRaw(path, data);
        provenance.recordExternal(path, source);
    }

    /**
     * Generates a minimal {@code pack.mcmeta} when no pack supplied one.
     *
     * @param packFormat the resource-pack format of the running server
     * @return {@code true} if one was generated
     */
    public boolean ensurePackMcmeta(int packFormat) {
        if (files.containsKey(MCMETA) || json.containsKey(MCMETA)) return false;
        putRaw(MCMETA, defaultMcmeta(packFormat).getBytes(StandardCharsets.UTF_8));
        provenance.recordExternal(MCMETA, "<generated:default>");
        return true;
    }

    /**
     * The generated default metadata. Formats above
     * {@value PackMcmetaMergeStrategy#LAST_LEGACY_FORMAT} (1.21.9+) are declared with
     * {@code min_format}/{@code max_format}, older ones with {@code pack_format}.
     */
    static String defaultMcmeta(int packFormat) {
        String format = packFormat > PackMcmetaMergeStrategy.LAST_LEGACY_FORMAT
                ? "\"min_format\": " + packFormat + ",\n    \"max_format\": " + packFormat
                : "\"pack_format\": " + packFormat;
        return "{\n  \"pack\": {\n    " + format + ",\n    \"description\": \"Merged resource pack by PackMerger\"\n  }\n}";
    }

    /** @return how many output files are held */
    public int fileCount() {
        return files.size() + json.size();
    }

    /** @return the uncompressed bytes accounted so far */
    public long totalBytes() {
        return totalBytes;
    }

    /** @return the provenance of everything applied so far */
    public MergeProvenance.Builder provenance() {
        return provenance;
    }

    /** Serialises the merged JSON and returns every output file, keyed by path. */
    public Map<String, byte[]> finish() {
        Map<String, byte[]> out = new LinkedHashMap<>(files);
        for (Map.Entry<String, JsonObject> e : json.entrySet()) {
            out.put(e.getKey(), JsonMerger.toJson(e.getValue()).getBytes(StandardCharsets.UTF_8));
        }
        return out;
    }
}
