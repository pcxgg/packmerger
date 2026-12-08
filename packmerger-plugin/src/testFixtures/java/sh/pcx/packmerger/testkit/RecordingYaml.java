package sh.pcx.packmerger.testkit;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.MemorySection;
import org.bukkit.configuration.file.YamlConfiguration;

/**
 * Test kit: a Bukkit YAML file built from nested maps that remembers every path the code asks for,
 * in this section or any below it, for {@code ConfigContract}. Every getter of Bukkit's sections
 * ({@code getInt}, {@code getConfigurationSection}, {@code isSet}...) asks through
 * {@code get(path, default)}; only the outermost ask is recorded, so walking down a dotted path does
 * not count the sections on the way as read. Values are stored as Bukkit stores a loaded file: a
 * map becomes a section and a null leaves the key out.
 */
public final class RecordingYaml extends YamlConfiguration {

    private final Set<String> asked;
    private int depth;

    /** {@code values} as a file whose reads go into {@code asked}. */
    public RecordingYaml(Map<?, ?> values, Set<String> asked) {
        this.asked = asked;
        fill(this, values);
    }

    private static void fill(ConfigurationSection section, Map<?, ?> values) {
        for (Map.Entry<?, ?> entry : values.entrySet()) {
            String key = String.valueOf(entry.getKey());
            if (entry.getValue() instanceof Map<?, ?> child) {
                Section created = new Section(section, key);
                section.set(key, created);
                fill(created, child);
            } else if (entry.getValue() != null) {
                section.set(key, entry.getValue() instanceof List<?> list ? List.copyOf(list) : entry.getValue());
            }
        }
    }

    Object record(String path, Supplier<Object> read) {
        if (depth++ == 0) {
            asked.add(path);
        }
        try {
            return read.get();
        } finally {
            depth--;
        }
    }

    @Override
    public Object get(String path, Object def) {
        return record(path, () -> super.get(path, def));
    }

    /** A section below the root, recording through it. */
    private static final class Section extends MemorySection {

        Section(ConfigurationSection parent, String key) {
            super(parent, key);
        }

        @Override
        public Object get(String path, Object def) {
            String full = getCurrentPath().isEmpty() ? path : getCurrentPath() + "." + path;
            return ((RecordingYaml) getRoot()).record(full, () -> super.get(path, def));
        }
    }
}
