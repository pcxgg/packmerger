package sh.pcx.packmerger.common.testkit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.fail;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

/**
 * Test kit: what every config file and the code that reads it must agree on. A test extends it
 * once per config file (the plugin's config.yml, the proxy's config.properties) with the parsed
 * bundled file and the call that reads its settings.
 *
 * <p>The contract: the bundled file reads without a problem; every key in it is read by the code
 * (a key nobody reads is a setting that does nothing); every key the code reads is in it (a
 * setting admins cannot find); a wrong value at any key, of any type, is reported and does not
 * throw, so one typo never takes the plugin down; an empty file gives the defaults without a
 * problem; an old file is brought to the current version, which the bundled file declares.
 *
 * <p>A key counts as read when the code asked for it or for a section above it (a section read as
 * a whole, such as a map the admin fills). Keys read by other code than the settings reader go in
 * {@link #readElsewhere()}; keys read on purpose without a line in the file (hidden switches) in
 * {@link #absentOnPurpose()}. Keys read only when another setting is switched on are found
 * through {@link #variants}.
 *
 * <p>PackMerger's port of the template's contract: PackMerger reads its config through Bukkit's
 * YAML API and its proxy config through {@code java.util.Properties}, not the template's
 * {@code ConfigReader}, and has one migration function instead of a list of steps. So a test
 * supplies {@link #read}, which reads a file the way the plugin does and records what it asked
 * for, and {@link #migratedVersionOfTheOldestFile()}. The checks themselves are the template's.
 */
public abstract class ConfigContract {

    /** The bundled file, parsed: nested maps, lists and scalars. */
    protected abstract Map<?, ?> bundled() throws Exception;

    /**
     * Reads the settings from {@code file} the way the plugin does: every path the code asks for
     * goes into {@code asked}; returns the problems it reported (warnings for the console).
     */
    protected abstract List<String> read(Map<?, ?> file, Set<String> asked) throws Exception;

    /** The key holding the layout version, or null for a file that has none. */
    protected String versionKey() {
        return "config-version";
    }

    /** The layout version this build writes. */
    protected abstract int currentVersion();

    /** The version a file written before {@link #versionKey()} existed has once the plugin migrated it. */
    protected abstract int migratedVersionOfTheOldestFile() throws Exception;

    /** Keys in the file that other code reads (the layout version, by the migration). */
    protected Set<String> readElsewhere() {
        return versionKey() == null ? Set.of() : Set.of(versionKey());
    }

    /** Keys the code reads that the bundled file leaves out on purpose. */
    protected Set<String> absentOnPurpose() {
        return Set.of();
    }

    /**
     * Keys where {@link #wrongValue()} is a valid value after all, each with the reason. Not for
     * keys that should report it: those are bugs.
     */
    protected Map<String, String> theWrongValueIsValidAt() {
        return Map.of();
    }

    /** A value no key takes: a section holding a list. */
    protected Object wrongValue() {
        return Map.of("not", List.of("a", "value"));
    }

    /**
     * The bundled file and the variants of it that switch on what the bundled values leave off,
     * so that keys read only then count as read, built with {@link #with}.
     */
    protected List<Map<?, ?>> variants(Map<?, ?> bundled) {
        return List.of(bundled);
    }

    /** Reads {@code file} and returns the problems reported. */
    protected List<String> problems(Map<?, ?> file) throws Exception {
        return read(file, new LinkedHashSet<>());
    }

    /** Every leaf of {@code map} (a scalar, a list or an empty section) by its dotted path. */
    protected static Map<String, Object> leaves(Map<?, ?> map) {
        Map<String, Object> out = new LinkedHashMap<>();
        collect("", map, out);
        return out;
    }

    private static void collect(String prefix, Map<?, ?> map, Map<String, Object> out) {
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            String path = prefix + entry.getKey();
            if (entry.getValue() instanceof Map<?, ?> child && !child.isEmpty()) {
                collect(path + ".", child, out);
            } else {
                out.put(path, entry.getValue());
            }
        }
    }

    /** The value at a dotted path of nested maps, or null. */
    protected static Object at(Map<?, ?> map, String path) {
        Object node = map;
        for (String part : path.split("\\.")) {
            if (!(node instanceof Map<?, ?> m)) {
                return null;
            }
            node = m.get(part);
        }
        return node;
    }

    /** A deep copy of {@code map} with {@code path} set to {@code value}. */
    protected static Map<String, Object> with(Map<?, ?> map, String path, Object value) {
        Map<String, Object> copy = new LinkedHashMap<>();
        int dot = path.indexOf('.');
        String head = dot < 0 ? path : path.substring(0, dot);
        boolean found = false;
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            String key = String.valueOf(entry.getKey());
            Object v = entry.getValue();
            if (key.equals(head)) {
                found = true;
                v = dot < 0 ? value : with(v instanceof Map<?, ?> m ? m : Map.of(), path.substring(dot + 1), value);
            }
            copy.put(key, v);
        }
        if (!found) {
            copy.put(head, dot < 0 ? value : with(Map.of(), path.substring(dot + 1), value));
        }
        return copy;
    }

    private static boolean readOrUnder(String path, Set<String> asked) {
        for (String prefix = path; ; prefix = prefix.substring(0, prefix.lastIndexOf('.'))) {
            if (asked.contains(prefix)) {
                return true;
            }
            if (prefix.indexOf('.') < 0) {
                return false;
            }
        }
    }

    private Set<String> asked() throws Exception {
        Set<String> asked = new LinkedHashSet<>();
        for (Map<?, ?> variant : variants(bundled())) {
            read(variant, asked);
        }
        return asked;
    }

    @Test
    public void theBundledFileReadsWithoutProblems() throws Exception {
        for (Map<?, ?> variant : variants(bundled())) {
            assertEquals(List.of(), problems(variant));
        }
    }

    @Test
    public void everyKeyInTheBundledFileIsReadByTheCode() throws Exception {
        Set<String> asked = asked();
        Set<String> unread = new TreeSet<>();
        for (String path : leaves(bundled()).keySet()) {
            if (!readElsewhere().contains(path) && !readOrUnder(path, asked)) {
                unread.add(path);
            }
        }
        assertEquals(Set.of(), unread, "keys in the bundled file that no code reads");
    }

    @Test
    public void everyKeyTheCodeReadsIsInTheBundledFile() throws Exception {
        Map<?, ?> file = bundled();
        Set<String> missing = new TreeSet<>();
        for (String path : asked()) {
            if (at(file, path) == null && !leaves(file).containsKey(path) && !absentOnPurpose().contains(path)) {
                missing.add(path);
            }
        }
        assertEquals(Set.of(), missing, "keys the code reads that the bundled file lacks");
    }

    @Test
    public void aWrongValueAtAnyKeyIsReportedAndNeverThrows() throws Exception {
        Map<?, ?> file = bundled();
        List<String> silent = new ArrayList<>();
        for (String path : leaves(file).keySet()) {
            if (readElsewhere().contains(path) || theWrongValueIsValidAt().containsKey(path)) {
                continue;
            }
            boolean reported = false;
            for (Map<?, ?> variant : variants(file)) {
                try {
                    reported |= !problems(with(variant, path, wrongValue())).isEmpty();
                } catch (RuntimeException e) {
                    fail(path + ": a wrong value threw " + e, e);
                    return;
                }
            }
            if (!reported) {
                silent.add(path);
            }
        }
        assertEquals(List.of(), silent, "keys where a wrong value is taken without a report");
    }

    @Test
    public void anEmptyFileGivesTheDefaultsWithoutProblems() throws Exception {
        assertEquals(List.of(), problems(Map.of()));
    }

    @Test
    public void anOldFileIsBroughtToTheCurrentVersionTheBundledFileDeclares() throws Exception {
        Assumptions.assumeTrue(versionKey() != null, "this file has no layout version");
        Object declared = at(bundled(), versionKey());
        assertFalse(declared == null, "the bundled file has no " + versionKey());
        assertEquals(String.valueOf(currentVersion()), String.valueOf(declared));
        assertEquals(currentVersion(), migratedVersionOfTheOldestFile());
    }
}
