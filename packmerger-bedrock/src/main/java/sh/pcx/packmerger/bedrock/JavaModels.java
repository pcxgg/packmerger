package sh.pcx.packmerger.bedrock;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Resolves Java block/item models from the merged pack, following their {@code parent}
 * chain the way the client does: a child's textures override its parents', the nearest
 * model that declares {@code elements} supplies them, and {@code #variable} texture
 * references are resolved against the merged texture map.
 *
 * <p>Vanilla parents are not in the pack. The chain stops at them; the flat-item parents
 * ({@code item/generated}, {@code builtin/generated}, {@code item/handheld*}) are
 * recognised so the converter knows the model is a flat icon (and whether it is held
 * like a tool).</p>
 */
final class JavaModels {

    private static final int MAX_DEPTH = 32;

    /**
     * A model with its parent chain applied.
     *
     * @param ref           the model reference it was resolved from
     * @param textures      texture variable to texture reference, {@code #} references resolved
     *                      (variables that resolve to nothing are left out)
     * @param elements      the effective {@code elements}, or {@code null} if no model in the chain has any
     * @param flat          the chain ends at a flat-item parent ({@code item/generated} and similar)
     * @param handheld      the chain passes through {@code item/handheld*}
     * @param vanillaParent the vanilla parent the chain stopped at (not in the pack), or {@code null}
     */
    record Resolved(String ref, Map<String, String> textures, JsonArray elements, boolean flat,
                    boolean handheld, String vanillaParent) {

        /** @return the {@code layer0} texture, or {@code null} */
        String layer0() {
            return textures.get("layer0");
        }
    }

    private final Map<String, byte[]> entries;
    private final List<String> warnings;
    private final Map<String, Resolved> cache = new HashMap<>();

    JavaModels(Map<String, byte[]> entries, List<String> warnings) {
        this.entries = entries;
        this.warnings = warnings;
    }

    /** @return the resolved model, or {@code null} (with a warning) if it is missing or unreadable */
    Resolved resolve(String modelRef) {
        if (modelRef == null) return null;
        String ref = normalize(modelRef);
        if (cache.containsKey(ref)) return cache.get(ref);
        Resolved r = load(ref);
        cache.put(ref, r);
        return r;
    }

    private Resolved load(String ref) {
        Map<String, JsonElement> rawTextures = new LinkedHashMap<>();
        JsonArray elements = null;
        boolean flat = false;
        boolean handheld = false;
        String vanillaParent = null;

        Set<String> seen = new HashSet<>();
        String current = ref;
        for (int depth = 0; current != null; depth++) {
            if (depth >= MAX_DEPTH || !seen.add(current)) {
                warnings.add("model parent chain too deep or circular at " + current + " (from " + ref + ")");
                break;
            }
            String path = modelPath(current);
            byte[] bytes = entries.get(path);
            if (bytes == null) {
                String p = BedrockConverter.pathOf(current);
                if (depth > 0 && "minecraft".equals(BedrockConverter.namespaceOf(current))) {
                    if (p.equals("item/generated") || p.equals("builtin/generated")) flat = true;
                    else if (p.startsWith("item/handheld")) {
                        flat = true;
                        handheld = true;
                    } else {
                        vanillaParent = current;
                    }
                    break;
                }
                warnings.add("model not found: " + path + (depth > 0 ? " (parent of " + ref + ")" : ""));
                if (depth == 0) return null;
                break;
            }
            JsonObject model;
            try {
                model = JsonParser.parseString(new String(bytes, StandardCharsets.UTF_8)).getAsJsonObject();
            } catch (RuntimeException ex) {
                warnings.add("unparseable model: " + path);
                if (depth == 0) return null;
                break;
            }
            JsonElement tex = model.get("textures");
            if (tex != null && tex.isJsonObject()) {
                for (Map.Entry<String, JsonElement> t : tex.getAsJsonObject().entrySet()) {
                    rawTextures.putIfAbsent(t.getKey(), t.getValue());
                }
            }
            JsonElement el = model.get("elements");
            if (elements == null && el != null && el.isJsonArray()) elements = el.getAsJsonArray();
            String p = BedrockConverter.pathOf(current);
            if ("minecraft".equals(BedrockConverter.namespaceOf(current)) && p.startsWith("item/handheld")) {
                handheld = true;
            }
            JsonElement parent = model.get("parent");
            current = parent != null && parent.isJsonPrimitive() ? normalize(parent.getAsString()) : null;
        }

        Map<String, String> textures = new LinkedHashMap<>();
        for (String key : rawTextures.keySet()) {
            String v = resolveVariable(key, rawTextures);
            if (v != null) textures.put(key, v);
        }
        return new Resolved(ref, textures, elements, flat && elements == null, handheld, vanillaParent);
    }

    /** Follows {@code #name} references; {@code null} if the chain ends nowhere or loops. */
    static String resolveVariable(String key, Map<String, JsonElement> raw) {
        String current = key;
        for (int i = 0; i < MAX_DEPTH; i++) {
            JsonElement v = raw.get(current);
            String s = textureValue(v);
            if (s == null) return null;
            if (!s.startsWith("#")) return s;
            current = s.substring(1);
        }
        return null;
    }

    /** A texture value is a string, or (1.21.5+) an object with a {@code sprite}. */
    private static String textureValue(JsonElement v) {
        if (v == null) return null;
        if (v.isJsonPrimitive()) return v.getAsString();
        if (v.isJsonObject()) {
            JsonElement sprite = v.getAsJsonObject().get("sprite");
            if (sprite != null && sprite.isJsonPrimitive()) return sprite.getAsString();
        }
        return null;
    }

    static String normalize(String ref) {
        return ref.indexOf(':') >= 0 ? ref : "minecraft:" + ref;
    }

    static String modelPath(String ref) {
        return "assets/" + BedrockConverter.namespaceOf(ref) + "/models/" + BedrockConverter.pathOf(ref) + ".json";
    }
}
