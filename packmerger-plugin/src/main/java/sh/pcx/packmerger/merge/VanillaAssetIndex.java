package sh.pcx.packmerger.merge;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonParser;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * The asset paths the vanilla client ships for one Minecraft version, so a reference
 * into the {@code minecraft} namespace can be told apart from a typo.
 *
 * <p>It holds the names of the files under {@code assets/minecraft/} in the client jar,
 * plus the vanilla atlas definitions ({@code assets/minecraft/atlases/*.json}, a few KB)
 * so atlas coverage can be checked. Sounds are not in the client jar: the launcher
 * downloads them through the version's asset index, whose {@code objects} keys
 * ({@code minecraft/sounds/...}) are added by {@link #withAssetObjects} when that index
 * could be read ({@link #hasAssetObjects()}). No asset content is kept.</p>
 *
 * <p>Built by {@link #fromClientJar} and cached on disk by {@link VanillaAssets}.</p>
 */
public final class VanillaAssetIndex {

    /** First line of the cache file; a different line means the file is from another format. */
    static final String HEADER = "# PackMerger vanilla asset index v1";

    /** Line marking an index that includes the asset index objects (sounds). */
    private static final String OBJECTS_LINE = "@objects";

    private final String version;
    private final Set<String> paths;
    private final Map<String, String> atlases;
    private final boolean assetObjects;

    VanillaAssetIndex(String version, Set<String> paths, Map<String, String> atlases) {
        this(version, paths, atlases, false);
    }

    VanillaAssetIndex(String version, Set<String> paths, Map<String, String> atlases, boolean assetObjects) {
        this.version = version;
        this.paths = Collections.unmodifiableSet(new HashSet<>(paths));
        this.atlases = Collections.unmodifiableMap(new TreeMap<>(atlases));
        this.assetObjects = assetObjects;
    }

    /**
     * @return {@code true} if the index includes the asset index objects, so a missing
     *         {@code assets/minecraft/sounds/...} file is really missing
     */
    public boolean hasAssetObjects() {
        return assetObjects;
    }

    /**
     * @param objectKeys the keys of the version asset index's {@code objects}
     *                   ({@code minecraft/sounds/ambient/cave/cave1.ogg}, ...)
     * @return this index plus those under {@code minecraft/}, as {@code assets/minecraft/...}
     */
    public VanillaAssetIndex withAssetObjects(Set<String> objectKeys) {
        Set<String> all = new HashSet<>(paths);
        for (String key : objectKeys) {
            if (key.startsWith("minecraft/")) all.add("assets/" + key);
        }
        return new VanillaAssetIndex(version, all, atlases, true);
    }

    /** Reads the {@code objects} keys of a version asset index JSON. */
    public static Set<String> assetObjectKeys(InputStream json) throws IOException {
        try {
            JsonElement root = JsonParser.parseReader(new InputStreamReader(json, StandardCharsets.UTF_8));
            JsonElement objects = root.isJsonObject() ? root.getAsJsonObject().get("objects") : null;
            if (objects == null || !objects.isJsonObject()) throw new IOException("the asset index has no objects");
            return new TreeSet<>(objects.getAsJsonObject().keySet());
        } catch (com.google.gson.JsonParseException e) {
            throw new IOException("invalid asset index JSON", e);
        }
    }

    /** @return the Minecraft version the index was built for */
    public String version() {
        return version;
    }

    /** @return how many files the index lists */
    public int size() {
        return paths.size();
    }

    /** @return {@code true} if the vanilla client ships {@code path} (e.g. {@code assets/minecraft/textures/block/stone.png}) */
    public boolean contains(String path) {
        return paths.contains(path);
    }

    /**
     * @param atlas the atlas name, e.g. {@code blocks}
     * @return the vanilla atlas's {@code sources}, or {@code null} if this version has no such atlas
     */
    public JsonArray atlasSources(String atlas) {
        String json = atlases.get(atlas);
        if (json == null) return null;
        try {
            JsonElement root = JsonParser.parseString(json);
            if (!root.isJsonObject()) return null;
            JsonElement sources = root.getAsJsonObject().get("sources");
            return sources != null && sources.isJsonArray() ? sources.getAsJsonArray() : null;
        } catch (RuntimeException e) {
            return null;
        }
    }

    /**
     * Reads the entry names of a client jar (streamed; nothing is extracted to disk).
     * Atlas definitions are read in full; every other entry is skipped.
     *
     * @param jar the client jar's bytes; read to the end, not closed
     */
    public static VanillaAssetIndex fromClientJar(InputStream jar, String version) throws IOException {
        Set<String> paths = new TreeSet<>();
        Map<String, String> atlases = new TreeMap<>();
        ZipInputStream zin = new ZipInputStream(jar);
        ZipEntry entry;
        while ((entry = zin.getNextEntry()) != null) {
            String name = entry.getName();
            if (entry.isDirectory() || !name.startsWith("assets/minecraft/")) continue;
            paths.add(name);
            if (name.startsWith("assets/minecraft/atlases/") && name.endsWith(".json")) {
                String atlas = name.substring("assets/minecraft/atlases/".length(), name.length() - ".json".length());
                atlases.put(atlas, new String(zin.readAllBytes(), StandardCharsets.UTF_8));
            }
        }
        if (paths.isEmpty()) throw new IOException("the client jar has no assets/minecraft/ files");
        return new VanillaAssetIndex(version, paths, atlases);
    }

    /** Writes the index as UTF-8 text (one path per line; atlases as {@code @atlas <name> <json>}). */
    public void write(OutputStream out) throws IOException {
        Writer w = new OutputStreamWriter(out, StandardCharsets.UTF_8);
        w.write(HEADER + "\n");
        w.write("@version " + version + "\n");
        if (assetObjects) w.write(OBJECTS_LINE + "\n");
        for (Map.Entry<String, String> a : atlases.entrySet()) {
            // Compact JSON so the definition fits one line.
            w.write("@atlas " + a.getKey() + " " + JsonParser.parseString(a.getValue()) + "\n");
        }
        for (String p : new TreeSet<>(paths)) {
            w.write(p);
            w.write('\n');
        }
        w.flush();
    }

    /** Reads what {@link #write} wrote. */
    public static VanillaAssetIndex read(InputStream in) throws IOException {
        BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
        if (!HEADER.equals(r.readLine())) throw new IOException("not a vanilla asset index (or an older format)");
        String version = null;
        Set<String> paths = new HashSet<>();
        Map<String, String> atlases = new TreeMap<>();
        boolean objects = false;
        String line;
        while ((line = r.readLine()) != null) {
            if (line.isEmpty()) continue;
            if (line.equals(OBJECTS_LINE)) {
                objects = true;
            } else if (line.startsWith("@version ")) {
                version = line.substring("@version ".length());
            } else if (line.startsWith("@atlas ")) {
                String rest = line.substring("@atlas ".length());
                int space = rest.indexOf(' ');
                if (space > 0) atlases.put(rest.substring(0, space), rest.substring(space + 1));
            } else {
                paths.add(line);
            }
        }
        if (version == null || paths.isEmpty()) throw new IOException("truncated vanilla asset index");
        return new VanillaAssetIndex(version, paths, atlases, objects);
    }
}
