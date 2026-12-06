package sh.pcx.packmerger.merge;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * {@code /pm lint}: checks a merged pack for problems the client shows as missing
 * textures, magenta-black squares or silently ignored files. Bukkit-free.
 *
 * <ul>
 *   <li><b>font-collision</b>: a character defined by two providers of one font file
 *       (only the first one's glyph is drawn).</li>
 *   <li><b>invalid-path</b>: a file under {@code assets/} whose namespace or path has
 *       characters a resource location cannot contain (upper case, spaces, ...); the
 *       client ignores it.</li>
 *   <li><b>missing-model</b> / <b>missing-texture</b>: a reference from a model
 *       ({@code parent}, {@code textures}), blockstate, item definition or bitmap font
 *       to a file neither the pack nor (with the vanilla asset index) the client has.
 *       Without the index, references into {@code minecraft} that the pack does not ship
 *       are assumed vanilla.</li>
 *   <li><b>missing-sound</b>: a sound file named in a {@code sounds.json} event that neither
 *       the pack nor (with the vanilla asset index, which includes the launcher's sound
 *       objects) the client has. References to other events ({@code "type": "event"}) are
 *       not checked. Without the index's sound list, {@code minecraft} sounds are assumed
 *       vanilla.</li>
 *   <li><b>atlas-gap</b>: a model texture that exists but is in no source of the block
 *       or item atlas, so it renders as the missing texture. Vanilla atlas sources come
 *       from the index; without it only the {@code block/} and {@code item/} directories
 *       are assumed, and {@code entity/} textures are not reported.</li>
 *   <li><b>oversized-texture</b>: a PNG wider or taller than the limit (an animated
 *       texture's height is its frame strip and is not checked).</li>
 * </ul>
 *
 * <p>Files inside overlay directories are checked too; their references resolve against
 * the root files and the overlay's own.</p>
 */
public final class PackLinter {

    /** A lint category, in report order. */
    public enum Category {
        FONT_COLLISION("font-collision"),
        INVALID_PATH("invalid-path"),
        MISSING_MODEL("missing-model"),
        MISSING_TEXTURE("missing-texture"),
        MISSING_SOUND("missing-sound"),
        ATLAS_GAP("atlas-gap"),
        OVERSIZED_TEXTURE("oversized-texture");

        private final String id;

        Category(String id) {
            this.id = id;
        }

        public String id() {
            return id;
        }
    }

    /** One problem: where it is and what is wrong. */
    public record Finding(Category category, String path, String detail) {
        public String line() {
            return "[" + category.id() + "] " + path + ": " + detail;
        }
    }

    /**
     * The result of a lint run.
     *
     * @param findings sorted by category, then path
     * @param notes    what limited the run (e.g. no vanilla index)
     */
    public record Report(List<Finding> findings, List<String> notes) {
        /** @return the number of findings per category, in category order (zero counts left out) */
        public Map<Category, Integer> counts() {
            Map<Category, Integer> counts = new LinkedHashMap<>();
            for (Category c : Category.values()) {
                int n = (int) findings.stream().filter(f -> f.category() == c).count();
                if (n > 0) counts.put(c, n);
            }
            return counts;
        }

        /** @return the report as text lines (notes, then findings) */
        public List<String> lines() {
            List<String> out = new ArrayList<>();
            for (String n : notes) out.add("note: " + n);
            for (Finding f : findings) out.add(f.line());
            return out;
        }
    }

    /** Characters a resource location's namespace and path may use. */
    private static final Pattern NAMESPACE = Pattern.compile("[a-z0-9_.-]+");
    private static final Pattern RESOURCE_PATH = Pattern.compile("[a-z0-9_./-]+");

    /** Used without a vanilla index: the vanilla block atlas's directory sources. */
    private static final List<String> FALLBACK_ATLAS_DIRS = List.of("block/", "item/");

    private final int maxTextureSize;
    private final VanillaAssetIndex vanilla;

    /**
     * @param maxTextureSize largest accepted texture side in pixels; 0 turns the check off
     * @param vanilla        the running version's vanilla index, or {@code null}
     */
    public PackLinter(int maxTextureSize, VanillaAssetIndex vanilla) {
        this.maxTextureSize = maxTextureSize;
        this.vanilla = vanilla;
    }

    /** Lints a merged pack zip. */
    public Report lint(File pack) throws IOException {
        Map<String, byte[]> json = new LinkedHashMap<>();
        Map<String, byte[]> pngHeads = new LinkedHashMap<>();
        Set<String> all = new LinkedHashSet<>();
        try (ZipFile zf = new ZipFile(pack)) {
            Enumeration<? extends ZipEntry> en = zf.entries();
            while (en.hasMoreElements()) {
                ZipEntry e = en.nextElement();
                if (e.isDirectory()) continue;
                String name = e.getName().replace('\\', '/');
                all.add(name);
                String lower = name.toLowerCase();
                boolean wanted = lower.endsWith(".json") || lower.endsWith(".mcmeta");
                boolean png = lower.endsWith(".png");
                if (!wanted && !png) continue;
                try (InputStream in = zf.getInputStream(e)) {
                    if (wanted) json.put(name, in.readAllBytes());
                    else pngHeads.put(name, in.readNBytes(24));
                }
            }
        }
        return lint(all, json, pngHeads);
    }

    /**
     * Lints from file contents in memory (tests, and callers that already hold them).
     *
     * @param all      every file path in the pack
     * @param json     the {@code .json} and {@code .mcmeta} files' bytes
     * @param pngHeads at least the first 24 bytes of each {@code .png}
     */
    public Report lint(Set<String> all, Map<String, byte[]> json, Map<String, byte[]> pngHeads) {
        List<Finding> findings = new ArrayList<>();
        List<String> notes = new ArrayList<>();
        if (vanilla == null) {
            notes.add("no vanilla asset index: references into minecraft: that the pack does not ship are "
                    + "assumed vanilla, and the atlas check assumes the block/ and item/ directories "
                    + "(validation.vanilla-assets)");
        } else if (!vanilla.hasAssetObjects()) {
            notes.add("the vanilla asset index has no sound list: minecraft: sounds the pack does not ship are "
                    + "assumed vanilla");
        }

        Set<String> overlays = OutputOptimizer.overlayDirectories(json);
        // The files a reference can resolve to: root files, plus overlay files at their root path.
        Set<String> present = new HashSet<>();
        for (String p : all) present.add(rootPath(p, overlays));

        AtlasCoverage atlas = atlasCoverage(json, overlays);

        for (String path : all) {
            checkPath(path, overlays, findings);
        }

        for (Map.Entry<String, byte[]> e : json.entrySet()) {
            String path = e.getKey();
            String root = rootPath(path, overlays);
            JsonElement parsed;
            try {
                parsed = JsonParser.parseString(new String(e.getValue(), StandardCharsets.UTF_8));
            } catch (RuntimeException malformed) {
                continue; // /pm validate reports JSON syntax
            }
            try {
                if (root.matches("assets/[^/]+/models/.+\\.json")) {
                    lintModel(path, parsed, present, atlas, findings);
                } else if (root.matches("assets/[^/]+/blockstates/.+\\.json")) {
                    lintBlockstate(path, parsed, present, findings);
                } else if (root.matches("assets/[^/]+/items/.+\\.json")) {
                    lintItemDefinition(path, parsed, present, findings);
                } else if (root.matches("assets/[^/]+/font/.+\\.json")) {
                    lintFont(path, parsed, present, findings);
                } else if (root.matches("assets/[^/]+/sounds\\.json")) {
                    lintSounds(path, parsed, present, findings);
                }
            } catch (RuntimeException unexpectedShape) {
                // A field of an unexpected type: what was found before it is kept.
            }
        }

        if (maxTextureSize > 0) {
            for (Map.Entry<String, byte[]> e : pngHeads.entrySet()) {
                String root = rootPath(e.getKey(), overlays);
                if (!root.matches("assets/[^/]+/textures/.+")) continue;
                int[] size = pngSize(e.getValue());
                if (size == null) continue;
                boolean animated = isAnimated(json.get(e.getKey() + ".mcmeta"));
                boolean tooWide = size[0] > maxTextureSize;
                boolean tooTall = !animated && size[1] > maxTextureSize;
                if (tooWide || tooTall) {
                    findings.add(new Finding(Category.OVERSIZED_TEXTURE, e.getKey(), size[0] + "x" + size[1]
                            + " is larger than " + maxTextureSize + " px (validation.lint.max-texture-size)"));
                }
            }
        }

        findings.sort(Comparator.comparing(Finding::category).thenComparing(Finding::path)
                .thenComparing(Finding::detail));
        // One reference can be reported from two places only through identical lines; drop repeats.
        List<Finding> unique = new ArrayList<>(new LinkedHashSet<>(findings));
        return new Report(List.copyOf(unique), List.copyOf(notes));
    }

    // ---- paths ----

    private static void checkPath(String path, Set<String> overlays, List<Finding> findings) {
        String root = rootPath(path, overlays);
        if (!root.startsWith("assets/")) return;
        String[] parts = root.split("/", 3);
        if (parts.length < 3) return;
        if (!NAMESPACE.matcher(parts[1]).matches()) {
            findings.add(new Finding(Category.INVALID_PATH, path, "namespace '" + parts[1]
                    + "' may only use a-z 0-9 _ . - (the client ignores the file)"));
        } else if (!RESOURCE_PATH.matcher(parts[2]).matches()) {
            findings.add(new Finding(Category.INVALID_PATH, path,
                    "path may only use a-z 0-9 _ . - / (the client ignores the file)"));
        }
    }

    /** {@code <overlay>/assets/...} to {@code assets/...}; other paths unchanged. */
    static String rootPath(String path, Set<String> overlays) {
        for (String dir : overlays) {
            if (path.startsWith(dir + "/")) return path.substring(dir.length() + 1);
        }
        return path;
    }

    // ---- references ----

    /** {@code ns:path} (default namespace minecraft) to {@code [ns, path]}. */
    private static String[] id(String ref) {
        int colon = ref.indexOf(':');
        return colon < 0 ? new String[] {"minecraft", ref} : new String[] {ref.substring(0, colon), ref.substring(colon + 1)};
    }

    /** @return {@code true} if the referenced file is known not to exist */
    private boolean missing(String file, String namespace, Set<String> present) {
        if (present.contains(file) || present.contains(file.toLowerCase())) return false;
        if (!namespace.equals("minecraft")) return true;
        return vanilla != null && !vanilla.contains(file);
    }

    /**
     * Checks the sound files of a {@code sounds.json}: each event's {@code sounds} entries
     * name {@code <ns>:<path>}, the file {@code assets/<ns>/sounds/<path>.ogg}.
     */
    private void lintSounds(String path, JsonElement parsed, Set<String> present, List<Finding> findings) {
        if (!parsed.isJsonObject()) return;
        for (Map.Entry<String, JsonElement> event : parsed.getAsJsonObject().entrySet()) {
            if (!event.getValue().isJsonObject()) continue;
            JsonElement sounds = event.getValue().getAsJsonObject().get("sounds");
            if (sounds == null || !sounds.isJsonArray()) continue;
            for (JsonElement sound : sounds.getAsJsonArray()) {
                String name = null;
                if (sound.isJsonPrimitive()) {
                    name = sound.getAsString();
                } else if (sound.isJsonObject()) {
                    JsonObject o = sound.getAsJsonObject();
                    JsonElement type = o.get("type");
                    if (type != null && type.isJsonPrimitive() && type.getAsString().equals("event")) continue;
                    JsonElement n = o.get("name");
                    if (n != null && n.isJsonPrimitive()) name = n.getAsString();
                }
                if (name == null || name.isEmpty()) continue;
                String[] id = id(name);
                String file = "assets/" + id[0] + "/sounds/" + id[1] + ".ogg";
                if (present.contains(file) || present.contains(file.toLowerCase())) continue;
                boolean knownMissing = !id[0].equals("minecraft")
                        || (vanilla != null && vanilla.hasAssetObjects() && !vanilla.contains(file));
                if (knownMissing) {
                    findings.add(new Finding(Category.MISSING_SOUND, path, "event " + event.getKey()
                            + " references missing sound " + name));
                }
            }
        }
    }

    private void checkModelRef(String from, String ref, Set<String> present, List<Finding> findings) {
        if (ref.isEmpty()) return;
        String[] id = id(ref);
        if (id[1].startsWith("builtin/")) return; // builtin/generated, builtin/entity
        String file = "assets/" + id[0] + "/models/" + id[1] + ".json";
        if (missing(file, id[0], present)) {
            findings.add(new Finding(Category.MISSING_MODEL, from, "references missing model " + ref));
        }
    }

    /** @return {@code true} if the texture exists (or is assumed to) */
    private boolean checkTextureRef(String from, String ref, Set<String> present, List<Finding> findings) {
        String[] id = id(ref);
        if (id[1].equals("missingno")) return false;
        String file = "assets/" + id[0] + "/textures/" + id[1] + ".png";
        if (missing(file, id[0], present)) {
            findings.add(new Finding(Category.MISSING_TEXTURE, from, "references missing texture " + ref));
            return false;
        }
        return true;
    }

    private void lintModel(String path, JsonElement parsed, Set<String> present, AtlasCoverage atlas,
                           List<Finding> findings) {
        if (!parsed.isJsonObject()) return;
        JsonObject model = parsed.getAsJsonObject();
        JsonElement parent = model.get("parent");
        if (parent != null && parent.isJsonPrimitive()) checkModelRef(path, parent.getAsString(), present, findings);
        JsonElement textures = model.get("textures");
        if (textures == null || !textures.isJsonObject()) return;
        for (Map.Entry<String, JsonElement> t : textures.getAsJsonObject().entrySet()) {
            if (!t.getValue().isJsonPrimitive()) continue;
            String ref = t.getValue().getAsString();
            if (ref.startsWith("#") || ref.isEmpty()) continue;
            if (checkTextureRef(path, ref, present, findings) && !atlas.covers(ref)) {
                findings.add(new Finding(Category.ATLAS_GAP, path, "texture " + ref
                        + " is in no source of the block/item atlas (add it to assets/minecraft/atlases/blocks.json)"));
            }
        }
    }

    private void lintBlockstate(String path, JsonElement parsed, Set<String> present, List<Finding> findings) {
        if (!parsed.isJsonObject()) return;
        JsonObject bs = parsed.getAsJsonObject();
        if (bs.has("variants") && bs.get("variants").isJsonObject()) {
            for (Map.Entry<String, JsonElement> v : bs.getAsJsonObject("variants").entrySet()) {
                applyModels(path, v.getValue(), present, findings);
            }
        }
        if (bs.has("multipart") && bs.get("multipart").isJsonArray()) {
            for (JsonElement part : bs.getAsJsonArray("multipart")) {
                if (part.isJsonObject() && part.getAsJsonObject().has("apply")) {
                    applyModels(path, part.getAsJsonObject().get("apply"), present, findings);
                }
            }
        }
    }

    private void applyModels(String path, JsonElement apply, Set<String> present, List<Finding> findings) {
        if (apply.isJsonArray()) {
            for (JsonElement el : apply.getAsJsonArray()) applyModels(path, el, present, findings);
        } else if (apply.isJsonObject()) {
            JsonElement m = apply.getAsJsonObject().get("model");
            if (m != null && m.isJsonPrimitive()) checkModelRef(path, m.getAsString(), present, findings);
        }
    }

    /** Item definitions: every string {@code model} (a model reference) and {@code base} (special models). */
    private void lintItemDefinition(String path, JsonElement node, Set<String> present, List<Finding> findings) {
        if (node.isJsonArray()) {
            for (JsonElement el : node.getAsJsonArray()) lintItemDefinition(path, el, present, findings);
        } else if (node.isJsonObject()) {
            for (Map.Entry<String, JsonElement> e : node.getAsJsonObject().entrySet()) {
                JsonElement v = e.getValue();
                if ((e.getKey().equals("model") || e.getKey().equals("base"))
                        && v.isJsonPrimitive() && v.getAsJsonPrimitive().isString()) {
                    checkModelRef(path, v.getAsString(), present, findings);
                } else {
                    lintItemDefinition(path, v, present, findings);
                }
            }
        }
    }

    private void lintFont(String path, JsonElement parsed, Set<String> present, List<Finding> findings) {
        String collisions = PackValidator.fontGlyphCollisions(parsed);
        if (collisions != null) findings.add(new Finding(Category.FONT_COLLISION, path, collisions));
        if (!parsed.isJsonObject() || !parsed.getAsJsonObject().has("providers")) return;
        JsonElement providers = parsed.getAsJsonObject().get("providers");
        if (!providers.isJsonArray()) return;
        for (JsonElement p : providers.getAsJsonArray()) {
            if (!p.isJsonObject()) continue;
            JsonObject provider = p.getAsJsonObject();
            JsonElement type = provider.get("type");
            JsonElement file = provider.get("file");
            if (type == null || file == null || !file.isJsonPrimitive()) continue;
            String t = type.getAsString();
            if (!t.equals("bitmap") && !t.equals("minecraft:bitmap")) continue;
            String[] id = id(file.getAsString());
            String texture = "assets/" + id[0] + "/textures/" + id[1];
            if (missing(texture, id[0], present)) {
                findings.add(new Finding(Category.MISSING_TEXTURE, path, "bitmap provider references missing texture "
                        + file.getAsString()));
            }
        }
    }

    // ---- atlases ----

    /** Which texture ids the block and item atlases stitch. */
    static final class AtlasCoverage {
        private final List<String> prefixes = new ArrayList<>();
        private final Set<String> singles = new HashSet<>();
        private boolean lenientEntity;

        boolean covers(String ref) {
            String[] id = id(ref);
            String full = id[0] + ":" + id[1];
            if (singles.contains(full)) return true;
            for (String prefix : prefixes) {
                if (id[1].startsWith(prefix)) return true;
            }
            return lenientEntity && id[1].startsWith("entity/");
        }

        void add(JsonArray sources) {
            for (JsonElement s : sources) {
                if (!s.isJsonObject()) continue;
                JsonObject src = s.getAsJsonObject();
                String type = src.has("type") ? src.get("type").getAsString() : "";
                if (type.startsWith("minecraft:")) type = type.substring("minecraft:".length());
                switch (type) {
                    case "directory" -> {
                        String prefix = src.has("prefix") ? src.get("prefix").getAsString()
                                : src.has("source") ? src.get("source").getAsString() + "/" : null;
                        if (prefix != null) prefixes.add(prefix);
                    }
                    case "single" -> {
                        String sprite = src.has("sprite") ? src.get("sprite").getAsString()
                                : src.has("resource") ? src.get("resource").getAsString() : null;
                        if (sprite != null) singles.add(normalize(sprite));
                    }
                    case "unstitch" -> {
                        if (src.has("regions") && src.get("regions").isJsonArray()) {
                            for (JsonElement r : src.getAsJsonArray("regions")) {
                                if (r.isJsonObject() && r.getAsJsonObject().has("sprite")) {
                                    singles.add(normalize(r.getAsJsonObject().get("sprite").getAsString()));
                                }
                            }
                        }
                    }
                    case "paletted_permutations" -> {
                        if (!src.has("textures") || !src.has("permutations")) break;
                        String separator = src.has("separator") ? src.get("separator").getAsString() : "_";
                        for (JsonElement tex : src.getAsJsonArray("textures")) {
                            for (String key : src.getAsJsonObject("permutations").keySet()) {
                                singles.add(normalize(tex.getAsString() + separator + key));
                            }
                        }
                    }
                    default -> {
                        // filter removes sprites; ignoring it can only hide a gap, never invent one.
                    }
                }
            }
        }

        private static String normalize(String ref) {
            String[] id = id(ref);
            return id[0] + ":" + id[1];
        }
    }

    private AtlasCoverage atlasCoverage(Map<String, byte[]> json, Set<String> overlays) {
        AtlasCoverage coverage = new AtlasCoverage();
        boolean vanillaKnown = false;
        if (vanilla != null) {
            for (String atlas : List.of("blocks", "items")) {
                JsonArray sources = vanilla.atlasSources(atlas);
                if (sources != null) {
                    coverage.add(sources);
                    vanillaKnown = true;
                }
            }
        }
        if (!vanillaKnown) {
            coverage.prefixes.addAll(FALLBACK_ATLAS_DIRS);
            coverage.lenientEntity = true;
        }
        for (Map.Entry<String, byte[]> e : json.entrySet()) {
            String root = rootPath(e.getKey(), overlays);
            if (!root.equals("assets/minecraft/atlases/blocks.json") && !root.equals("assets/minecraft/atlases/items.json")) {
                continue;
            }
            try {
                JsonElement parsed = JsonParser.parseString(new String(e.getValue(), StandardCharsets.UTF_8));
                if (parsed.isJsonObject() && parsed.getAsJsonObject().has("sources")
                        && parsed.getAsJsonObject().get("sources").isJsonArray()) {
                    coverage.add(parsed.getAsJsonObject().getAsJsonArray("sources"));
                }
            } catch (RuntimeException malformed) {
                // reported by /pm validate
            }
        }
        return coverage;
    }

    // ---- textures ----

    /** @return {@code [width, height]} from a PNG's IHDR chunk, or {@code null} if it is not a PNG */
    static int[] pngSize(byte[] head) {
        if (head == null || head.length < 24) return null;
        byte[] signature = {(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1a, '\n'};
        for (int i = 0; i < 8; i++) {
            if (head[i] != signature[i]) return null;
        }
        if (head[12] != 'I' || head[13] != 'H' || head[14] != 'D' || head[15] != 'R') return null;
        return new int[] {readInt(head, 16), readInt(head, 20)};
    }

    private static int readInt(byte[] b, int off) {
        return ((b[off] & 0xff) << 24) | ((b[off + 1] & 0xff) << 16) | ((b[off + 2] & 0xff) << 8) | (b[off + 3] & 0xff);
    }

    private static boolean isAnimated(byte[] mcmeta) {
        if (mcmeta == null) return false;
        try {
            JsonElement el = JsonParser.parseString(new String(mcmeta, StandardCharsets.UTF_8));
            return el.isJsonObject() && el.getAsJsonObject().has("animation");
        } catch (RuntimeException e) {
            return false;
        }
    }
}
