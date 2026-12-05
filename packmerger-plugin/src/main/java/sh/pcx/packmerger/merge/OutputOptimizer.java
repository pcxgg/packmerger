package sh.pcx.packmerger.merge;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.TypeAdapter;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;

import java.io.IOException;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Shrinks the merged output before it is written ({@code merge.optimization}).
 *
 * <ul>
 *   <li><b>minify-json</b>: every {@code .json} and {@code .mcmeta} file that parses as
 *       strict JSON is written again without whitespace. The parsed value is unchanged
 *       (numbers keep their text, key order is kept), so the client reads the same thing.
 *       A file that does not parse strictly is left byte for byte as it was.</li>
 *   <li><b>prune-orphans</b>: textures and sounds that nothing in the pack references
 *       ({@link OrphanDetector}) are removed, together with a texture's {@code .png.mcmeta}.
 *       Only files the game can reach solely through a pack reference are candidates:
 *       never the {@code minecraft} namespace (the game loads those by path), never
 *       texture folders the game or a server addresses by path (entity, gui, painting,
 *       particle, mob_effect, trims, colormap, misc, environment, map, effect, models),
 *       and only under the root {@code assets/} (not inside overlay directories).</li>
 * </ul>
 *
 * <p>Storing PNG and OGG entries uncompressed ({@code store-precompressed}) is applied by
 * {@link DeterministicZip} when the zip is written.</p>
 *
 * <p>Bukkit-free and deterministic: the same input map and options give the same output.</p>
 */
public final class OutputOptimizer {

    /** {@code merge.optimization} switches. */
    public record Options(boolean minifyJson, boolean pruneOrphans, boolean storePrecompressed) {
        public static final Options NONE = new Options(false, false, false);

        public boolean any() {
            return minifyJson || pruneOrphans || storePrecompressed;
        }
    }

    /**
     * What an optimisation pass did. Byte counts are uncompressed sizes.
     *
     * @param minified       JSON files rewritten smaller
     * @param minifySaved    bytes those rewrites saved
     * @param pruned         paths removed as orphans (with their sidecars), sorted
     * @param prunedBytes    bytes those removals saved
     */
    public record Result(int minified, long minifySaved, List<String> pruned, long prunedBytes) {
        public long savedBytes() {
            return minifySaved + prunedBytes;
        }

        /** One console line, e.g. {@code minified 12 JSON file(s) (-3.1 KB); pruned 2 orphan(s) (-40 KB)}. */
        public String describe() {
            List<String> parts = new ArrayList<>();
            if (minified > 0) parts.add("minified " + minified + " JSON file(s) (-" + PackSizes.format(minifySaved) + ")");
            if (!pruned.isEmpty()) {
                parts.add("pruned " + pruned.size() + " orphan file(s) (-" + PackSizes.format(prunedBytes) + ")");
            }
            if (parts.isEmpty()) return "nothing to shrink";
            return String.join("; ", parts) + ", " + PackSizes.format(savedBytes()) + " uncompressed saved";
        }
    }

    /** Texture folders the game, or a server, reaches by path rather than through a pack file. */
    private static final Set<String> PROTECTED_TEXTURE_DIRS = Set.of(
            "entity", "gui", "painting", "particle", "mob_effect", "trims", "trim", "colormap", "misc",
            "environment", "map", "effect", "models");

    private static final Gson COMPACT = new GsonBuilder().disableHtmlEscaping().create();
    private static final TypeAdapter<JsonElement> ELEMENT = COMPACT.getAdapter(JsonElement.class);

    private OutputOptimizer() {}

    /**
     * Applies {@code options} to {@code files} (path to bytes) in place.
     */
    public static Result optimize(Map<String, byte[]> files, Options options) {
        int minified = 0;
        long minifySaved = 0;
        List<String> pruned = new ArrayList<>();
        long prunedBytes = 0;

        if (options.pruneOrphans()) {
            OrphanDetector.OrphanReport report = OrphanDetector.scan(files, overlayDirectories(files), Integer.MAX_VALUE);
            for (OrphanDetector.Orphan orphan : report.orphans()) {
                if (!prunable(orphan.path())) continue;
                byte[] removed = files.remove(orphan.path());
                if (removed == null) continue;
                pruned.add(orphan.path());
                prunedBytes += removed.length;
                byte[] sidecar = files.remove(orphan.path() + ".mcmeta");
                if (sidecar != null) {
                    pruned.add(orphan.path() + ".mcmeta");
                    prunedBytes += sidecar.length;
                }
            }
            pruned.sort(null);
        }

        if (options.minifyJson()) {
            for (Map.Entry<String, byte[]> e : files.entrySet()) {
                String path = e.getKey().toLowerCase();
                if (!path.endsWith(".json") && !path.endsWith(".mcmeta")) continue;
                byte[] smaller = minify(e.getValue());
                if (smaller != null && smaller.length < e.getValue().length) {
                    minifySaved += e.getValue().length - smaller.length;
                    minified++;
                    e.setValue(smaller);
                }
            }
        }
        return new Result(minified, minifySaved, List.copyOf(pruned), prunedBytes);
    }

    /**
     * @return the compact form of strict JSON, or {@code null} if {@code json} is not
     *         strict JSON (lenient syntax, comments, trailing content)
     */
    @SuppressWarnings("deprecation") // setLenient(false): setStrictness is missing from older Gson builds
    static byte[] minify(byte[] json) {
        try {
            JsonReader reader = new JsonReader(new StringReader(new String(json, StandardCharsets.UTF_8)));
            reader.setLenient(false);
            JsonElement parsed = ELEMENT.read(reader);
            if (reader.peek() != JsonToken.END_DOCUMENT) return null;
            return COMPACT.toJson(parsed).getBytes(StandardCharsets.UTF_8);
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    /** @return {@code true} if an orphan at {@code path} may be removed (see the class comment) */
    static boolean prunable(String path) {
        String[] parts = path.split("/");
        // assets/<ns>/<kind>/...
        if (parts.length < 4 || !parts[0].equals("assets")) return false;
        if (parts[1].equals("minecraft")) return false;
        if (parts[2].equals("sounds")) return path.endsWith(".ogg");
        if (parts[2].equals("textures")) {
            return path.endsWith(".png") && parts.length >= 5 && !PROTECTED_TEXTURE_DIRS.contains(parts[3]);
        }
        return false;
    }

    /** The overlay directories pack.mcmeta lists ({@code overlays.entries[].directory}). */
    static Set<String> overlayDirectories(Map<String, byte[]> files) {
        Set<String> dirs = new LinkedHashSet<>();
        byte[] mcmeta = files.get("pack.mcmeta");
        if (mcmeta == null) return dirs;
        try {
            JsonElement root = JsonParser.parseString(new String(mcmeta, StandardCharsets.UTF_8));
            if (!root.isJsonObject()) return dirs;
            JsonElement overlays = root.getAsJsonObject().get("overlays");
            if (overlays == null || !overlays.isJsonObject()) return dirs;
            JsonElement entries = overlays.getAsJsonObject().get("entries");
            if (entries == null || !entries.isJsonArray()) return dirs;
            for (JsonElement entry : entries.getAsJsonArray()) {
                if (!entry.isJsonObject()) continue;
                JsonElement dir = ((JsonObject) entry).get("directory");
                if (dir != null && dir.isJsonPrimitive()) dirs.add(dir.getAsString());
            }
        } catch (RuntimeException malformed) {
            // No overlays known: nothing extra counts as a reference.
        }
        return dirs;
    }
}
