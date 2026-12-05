package sh.pcx.packmerger.config;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/**
 * Parses {@code bedrock.item-model-base-items} and {@code bedrock.item-model-base-item-overrides}:
 * the Java items custom {@code item_model}s are mapped under in Geyser's mappings.
 * Invalid ids are dropped with a warning; ids without a namespace get {@code minecraft:}.
 */
final class BedrockItemModels {

    private static final Pattern ID = Pattern.compile("[a-z0-9_.-]+:[a-z0-9_./-]+");

    private BedrockItemModels() {}

    /** @return the valid, namespaced ids of {@code raw} (a list, or a single string) */
    static List<String> ids(Object raw, String key, Consumer<String> warn) {
        List<String> out = new ArrayList<>();
        List<?> values = raw instanceof List<?> l ? l : raw == null ? List.of() : List.of(raw);
        for (Object v : values) {
            String id = v == null ? "" : v.toString().trim().toLowerCase(Locale.ROOT);
            if (id.isEmpty()) continue;
            if (id.indexOf(':') < 0) id = "minecraft:" + id;
            if (!ID.matcher(id).matches()) {
                warn.accept(key + ": '" + v + "' is not an item id — ignored");
                continue;
            }
            if (!out.contains(id)) out.add(id);
        }
        return out;
    }

    /** @return item model id to Java item ids, for each entry of {@code raw} with at least one valid id */
    static Map<String, List<String>> overrides(Map<String, Object> raw, String key, Consumer<String> warn) {
        Map<String, List<String>> out = new LinkedHashMap<>();
        if (raw == null) return out;
        raw.forEach((model, items) -> {
            String m = model.trim().toLowerCase(Locale.ROOT);
            if (m.indexOf(':') < 0) m = "minecraft:" + m;
            if (!ID.matcher(m).matches()) {
                warn.accept(key + ": '" + model + "' is not an item model id — ignored");
                return;
            }
            List<String> ids = ids(items, key + "." + model, warn);
            if (ids.isEmpty()) {
                warn.accept(key + "." + model + " lists no valid Java item — the default base items are used");
                return;
            }
            out.put(m, List.copyOf(ids));
        });
        return out;
    }
}
