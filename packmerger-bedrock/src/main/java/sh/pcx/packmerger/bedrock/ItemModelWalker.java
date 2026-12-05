package sh.pcx.packmerger.bedrock;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Flattens a 1.21.4+ item-definition model tree ({@code assets/<ns>/items/<id>.json})
 * into the leaves Geyser's v2 custom-item mappings can express: each reachable
 * {@code minecraft:model} with the list of Geyser predicates that lead to it.
 *
 * <p>Supported nodes and properties (what Geyser's v2 predicates cover):</p>
 * <ul>
 *   <li>{@code range_dispatch} on {@code custom_model_data}, {@code damage}, {@code count}</li>
 *   <li>{@code select} on {@code custom_model_data}, {@code charge_type}, {@code trim_material},
 *       {@code context_dimension}</li>
 *   <li>{@code condition} on {@code custom_model_data}, {@code broken}, {@code damaged},
 *       {@code has_component}</li>
 *   <li>{@code composite}: its first model only (Bedrock items have one model)</li>
 * </ul>
 * Anything else ({@code special}, {@code bundle/selected_item}, other properties) is
 * recorded as a warning and that branch is skipped. A {@code fallback} becomes a leaf
 * without the branch's predicate; Geyser tries definitions with more predicates first.
 */
final class ItemModelWalker {

    /**
     * One reachable model.
     *
     * @param predicates Geyser v2 predicates (ANDed), outermost first
     * @param modelRef   the Java model reference
     * @param nameHint   a short, readable suffix describing the predicates (may be empty)
     */
    record Leaf(List<JsonObject> predicates, String modelRef, String nameHint) {}

    private static final int MAX_DEPTH = 16;
    private static final int MAX_LEAVES = 4096;

    private static final Set<String> RANGE_PROPERTIES = Set.of("custom_model_data", "damage", "count");
    private static final Set<String> SELECT_PROPERTIES =
            Set.of("custom_model_data", "charge_type", "trim_material", "context_dimension");
    private static final Set<String> CONDITION_PROPERTIES =
            Set.of("custom_model_data", "broken", "damaged", "has_component");

    private final String path;
    private final List<String> warnings;
    private final List<Leaf> leaves = new ArrayList<>();

    private ItemModelWalker(String path, List<String> warnings) {
        this.path = path;
        this.warnings = warnings;
    }

    /** @return every leaf of {@code model}, in document order */
    static List<Leaf> walk(JsonObject model, String path, List<String> warnings) {
        ItemModelWalker w = new ItemModelWalker(path, warnings);
        w.visit(model, List.of(), "", 0);
        return w.leaves;
    }

    private void visit(JsonElement el, List<JsonObject> preds, String hint, int depth) {
        if (el == null || !el.isJsonObject()) return;
        if (depth > MAX_DEPTH) {
            warnings.add("skipped a branch of " + path + ": nested deeper than " + MAX_DEPTH);
            return;
        }
        if (leaves.size() >= MAX_LEAVES) return;
        JsonObject node = el.getAsJsonObject();
        String type = BedrockConverter.stripNs(asString(node.get("type")));
        if (type == null) {
            warnings.add("skipped a branch of " + path + ": model node without a type");
            return;
        }
        switch (type) {
            case "model" -> {
                String ref = asString(node.get("model"));
                if (ref != null) leaves.add(new Leaf(preds, ref, hint));
            }
            case "range_dispatch" -> rangeDispatch(node, preds, hint, depth);
            case "select" -> select(node, preds, hint, depth);
            case "condition" -> condition(node, preds, hint, depth);
            case "composite" -> {
                JsonElement models = node.get("models");
                if (models != null && models.isJsonArray() && !models.getAsJsonArray().isEmpty()) {
                    if (models.getAsJsonArray().size() > 1) {
                        warnings.add("composite model in " + path + ": only its first part is converted");
                    }
                    visit(models.getAsJsonArray().get(0), preds, hint, depth + 1);
                }
            }
            default -> warnings.add("skipped a branch of " + path + ": model type '" + type
                    + "' has no Bedrock equivalent");
        }
    }

    private void rangeDispatch(JsonObject node, List<JsonObject> preds, String hint, int depth) {
        String property = BedrockConverter.stripNs(asString(node.get("property")));
        if (!RANGE_PROPERTIES.contains(property)) {
            warnings.add("skipped " + path + ": range_dispatch on '" + property + "' is not supported by Geyser");
            return;
        }
        JsonElement entries = node.get("entries");
        if (entries != null && entries.isJsonArray()) {
            for (JsonElement e : entries.getAsJsonArray()) {
                if (!e.isJsonObject()) continue;
                JsonObject entry = e.getAsJsonObject();
                JsonElement threshold = entry.get("threshold");
                if (threshold == null || !threshold.isJsonPrimitive() || !threshold.getAsJsonPrimitive().isNumber()) {
                    continue;
                }
                JsonObject p = new JsonObject();
                p.addProperty("type", "range_dispatch");
                p.addProperty("property", property);
                p.add("threshold", threshold);
                copy(node, p, "scale");
                if ("custom_model_data".equals(property)) p.addProperty("index", intOr(node.get("index"), 0));
                if (!"custom_model_data".equals(property)) copy(node, p, "normalize");
                String h = ("custom_model_data".equals(property) ? "cmd" : property) + number(threshold);
                visit(entry.get("model"), with(preds, p), join(hint, h), depth + 1);
            }
        }
        visit(node.get("fallback"), preds, hint, depth + 1);
    }

    private void select(JsonObject node, List<JsonObject> preds, String hint, int depth) {
        String property = BedrockConverter.stripNs(asString(node.get("property")));
        if (!SELECT_PROPERTIES.contains(property)) {
            warnings.add("skipped " + path + ": select on '" + property + "' is not supported by Geyser");
            return;
        }
        JsonElement cases = node.get("cases");
        if (cases != null && cases.isJsonArray()) {
            for (JsonElement c : cases.getAsJsonArray()) {
                if (!c.isJsonObject()) continue;
                JsonObject kase = c.getAsJsonObject();
                List<String> values = new ArrayList<>();
                JsonElement when = kase.get("when");
                if (when != null && when.isJsonArray()) {
                    for (JsonElement w : when.getAsJsonArray()) {
                        if (w.isJsonPrimitive()) values.add(w.getAsString());
                    }
                } else if (when != null && when.isJsonPrimitive()) {
                    values.add(when.getAsString());
                }
                for (String v : values) {
                    JsonObject p = new JsonObject();
                    p.addProperty("type", "match");
                    p.addProperty("property", property);
                    p.addProperty("value", v);
                    if ("custom_model_data".equals(property)) p.addProperty("index", intOr(node.get("index"), 0));
                    visit(kase.get("model"), with(preds, p), join(hint, BedrockConverter.stripNs(v)), depth + 1);
                }
            }
        }
        visit(node.get("fallback"), preds, hint, depth + 1);
    }

    private void condition(JsonObject node, List<JsonObject> preds, String hint, int depth) {
        String property = BedrockConverter.stripNs(asString(node.get("property")));
        if (!CONDITION_PROPERTIES.contains(property)) {
            warnings.add("skipped " + path + ": condition on '" + property + "' is not supported by Geyser");
            return;
        }
        for (boolean expected : new boolean[]{true, false}) {
            JsonObject p = new JsonObject();
            p.addProperty("type", "condition");
            p.addProperty("property", property);
            p.addProperty("expected", expected);
            if ("custom_model_data".equals(property)) p.addProperty("index", intOr(node.get("index"), 0));
            if ("has_component".equals(property)) copy(node, p, "component");
            String h = (expected ? "" : "not_") + ("custom_model_data".equals(property) ? "flag" : property);
            visit(node.get(expected ? "on_true" : "on_false"), with(preds, p), join(hint, h), depth + 1);
        }
    }

    // ------------------------------------------------------------------ helpers

    private static List<JsonObject> with(List<JsonObject> preds, JsonObject p) {
        List<JsonObject> out = new ArrayList<>(preds);
        out.add(p);
        return List.copyOf(out);
    }

    private static String join(String a, String b) {
        return a.isEmpty() ? b : a + "_" + b;
    }

    private static String number(JsonElement n) {
        double d = n.getAsDouble();
        return d == Math.rint(d) ? Long.toString((long) d) : Double.toString(d);
    }

    private static void copy(JsonObject from, JsonObject to, String key) {
        JsonElement v = from.get(key);
        if (v != null && v.isJsonPrimitive()) to.add(key, v);
    }

    private static int intOr(JsonElement el, int dflt) {
        if (el instanceof JsonPrimitive p && p.isNumber()) return p.getAsInt();
        return dflt;
    }

    private static String asString(JsonElement el) {
        return el != null && el.isJsonPrimitive() ? el.getAsString() : null;
    }
}
