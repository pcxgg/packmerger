package sh.pcx.packmerger.config;

import org.bukkit.configuration.ConfigurationSection;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Values in config.yml of the wrong kind, found by comparing the file with the bundled one: a
 * word where a number or {@code true}/{@code false} belongs, a list where one text belongs, a
 * section where a value belongs and the other way round. Bukkit's getters quietly use the default
 * for such a value; this says so on the console instead. Keys the bundled file does not have are
 * not checked (an admin's own sections, keys of older versions).
 */
final class ConfigShape {

    /** Sections whose entries the admin names; each entry is a section of its own. */
    static final Set<String> NAMED_SECTIONS = Set.of("server-packs", "profiles", "remote-packs", "plugin-packs.sources",
            "distribution.variants");

    /** Sections whose entries the admin names, each entry a list or a single text. */
    static final Set<String> NAMED_LISTS = Set.of("bedrock.item-model-base-item-overrides");

    /** Lists that also take a single text. */
    static final Set<String> ONE_OR_A_LIST = Set.of("merge.output-copy-to", "bedrock.item-model-base-items");

    private ConfigShape() {
    }

    /**
     * @param bundled the bundled config.yml (its values give each key's kind); null checks nothing
     * @param actual  the file as read, without the bundled defaults
     * @return one line per value of the wrong kind, naming the key
     */
    static List<String> problems(ConfigurationSection bundled, ConfigurationSection actual) {
        List<String> out = new ArrayList<>();
        if (bundled == null) return out;
        // getValues reads the file's own values: no defaults, and no reads the settings would see.
        Map<String, Object> values = actual.getValues(true);
        for (Map.Entry<String, Object> entry : bundled.getValues(true).entrySet()) {
            String path = entry.getKey();
            if (!values.containsKey(path) || NAMED_SECTIONS.contains(path) || NAMED_LISTS.contains(path)) continue;
            Object expected = entry.getValue();
            Object value = values.get(path);
            String wanted = null;
            if (expected instanceof ConfigurationSection) {
                if (!(value instanceof ConfigurationSection)) wanted = "a section";
            } else if (expected instanceof Boolean) {
                if (!(value instanceof Boolean)) wanted = "true or false";
            } else if (expected instanceof Number) {
                if (!(value instanceof Number)) wanted = "a number";
            } else if (expected instanceof List<?>) {
                if (!(value instanceof List<?>) && !(ONE_OR_A_LIST.contains(path) && scalar(value))) wanted = "a list";
            } else if (!scalar(value)) {
                wanted = "a single value";
            }
            if (wanted != null) out.add(line(path, value, wanted));
        }
        for (String path : NAMED_SECTIONS) {
            named(values, path, true, out);
        }
        for (String path : NAMED_LISTS) {
            named(values, path, false, out);
        }
        return out;
    }

    private static void named(Map<String, Object> values, String path, boolean sections, List<String> out) {
        Object value = values.get(path);
        if (value == null) return;
        if (!(value instanceof ConfigurationSection section)) {
            out.add(line(path, value, "a section"));
            return;
        }
        for (Map.Entry<String, Object> entry : section.getValues(false).entrySet()) {
            Object v = entry.getValue();
            if (sections ? !(v instanceof ConfigurationSection) : !(v instanceof List<?> || scalar(v))) {
                out.add(line(path + "." + entry.getKey(), v, sections ? "a section" : "a list"));
            }
        }
    }

    private static boolean scalar(Object value) {
        return !(value instanceof ConfigurationSection || value instanceof List<?> || value instanceof Map<?, ?>);
    }

    private static String line(String path, Object value, String wanted) {
        String shown = value instanceof ConfigurationSection ? "a section"
                : value instanceof List<?> ? "a list"
                : "'" + value + "'";
        return path + " should be " + wanted + ", not " + shown + "; that value is not used as written.";
    }
}
