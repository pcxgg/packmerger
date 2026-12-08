package sh.pcx.packmerger.config;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A config.yml that is not valid YAML never turns into the defaults: the last one that loaded is used. */
class ConfigFilesTest {

    @TempDir
    Path folder;

    private final List<String> info = new ArrayList<>();
    private final List<String> warnings = new ArrayList<>();
    private final List<Throwable> failures = new ArrayList<>();

    private static final String CUSTOM = """
            config-version: 12
            # The admin's own comment.
            priority:
              - "base-pack.zip"
              - "overlay-pack.zip"
            upload:
              provider: "s3"
              auto-upload: true
            distribution:
              required: true
            """;

    /** The custom config with a YAML error on line 4 (a list item under a scalar). */
    private static final String BROKEN = """
            config-version: 12
            priority:
              - "base-pack.zip"
             bad: [unclosed
            """;

    private Path file(String name) {
        return folder.resolve(name);
    }

    private void write(String name, String text) throws Exception {
        Files.writeString(file(name), text, StandardCharsets.UTF_8);
    }

    private String text(String name) throws Exception {
        return Files.readString(file(name), StandardCharsets.UTF_8);
    }

    private ConfigFiles.Loaded load() throws Exception {
        return ConfigFiles.load(folder, ConfigMigrationTest.bundled(), info::add, warnings::add,
                (message, error) -> failures.add(error));
    }

    private ConfigFiles.Loaded loadForStartup() throws Exception {
        return ConfigFiles.loadForStartup(folder, ConfigMigrationTest.bundled(), info::add, warnings::add,
                (message, error) -> failures.add(error));
    }

    private List<String> backups() throws Exception {
        try (Stream<Path> files = Files.list(folder)) {
            return files.map(p -> p.getFileName().toString()).filter(n -> n.contains("-backup")).toList();
        }
    }

    @Test
    void theFirstStartWritesTheBundledConfigAndItsLastGoodCopy() throws Exception {
        ConfigFiles.Loaded loaded = load();

        assertEquals(ConfigFiles.Source.CONFIG, loaded.source());
        assertNull(loaded.fallback());
        assertEquals(ConfigMigrationTest.bundled(), text(ConfigFiles.CONFIG));
        assertEquals(ConfigMigrationTest.bundled(), text(ConfigFiles.LAST_GOOD));
        assertFalse(Files.exists(file(ConfigFiles.LAST_GOOD + ".tmp")), "the temporary file is moved into place");
        assertTrue(warnings.isEmpty(), warnings.toString());
    }

    @Test
    void theLastGoodCopyIsTheLoadedFileByteForByte() throws Exception {
        write(ConfigFiles.CONFIG, CUSTOM);

        ConfigFiles.Loaded loaded = load();

        assertEquals(CUSTOM, text(ConfigFiles.LAST_GOOD), "comments and all, nothing the real file does not have");
        assertEquals(List.of("base-pack.zip", "overlay-pack.zip"), loaded.yaml().getStringList("priority"));
        assertTrue(loaded.yaml().getBoolean("distribution.enabled"),
                "a key the file does not list has the bundled default");
    }

    @Test
    void aBrokenConfigAtStartFallsBackToTheLastOneThatLoaded() throws Exception {
        write(ConfigFiles.CONFIG, CUSTOM);
        load();
        write(ConfigFiles.CONFIG, BROKEN);

        ConfigFiles.Loaded loaded = loadForStartup();

        assertEquals(ConfigFiles.Source.LAST_GOOD, loaded.source());
        assertEquals(List.of("base-pack.zip", "overlay-pack.zip"), loaded.yaml().getStringList("priority"));
        assertEquals("s3", loaded.yaml().getString("upload.provider"));
        assertTrue(loaded.yaml().getBoolean("distribution.required"));
        String fallback = loaded.fallback();
        assertNotNull(fallback);
        assertTrue(fallback.startsWith("config.yml cannot be used (config.yml is not valid YAML ("), fallback);
        assertTrue(fallback.contains("line 4, column"), fallback);
        assertTrue(fallback.contains("last configuration that loaded (config.last-good.yml)"), fallback);
        assertTrue(fallback.contains("/pm reload"), fallback);
        assertFalse(fallback.contains("\n"), "one line");
        assertEquals(BROKEN, text(ConfigFiles.CONFIG), "the broken file is left alone");
        assertEquals(CUSTOM, text(ConfigFiles.LAST_GOOD), "not overwritten from a failed load");
        assertTrue(warnings.isEmpty(), warnings.toString());
    }

    @Test
    void aBrokenConfigAtTheFirstStartRunsOnSafeDefaults() throws Exception {
        write(ConfigFiles.CONFIG, BROKEN);

        ConfigFiles.Loaded loaded = loadForStartup();

        assertEquals(ConfigFiles.Source.SAFE_DEFAULTS, loaded.source());
        YamlConfiguration yaml = loaded.yaml();
        assertFalse(yaml.getBoolean("merge.auto-merge-on-startup", true));
        assertFalse(yaml.getBoolean("merge.hot-reload.enabled", true));
        assertFalse(yaml.getBoolean("plugin-packs.watch.enabled", true));
        assertFalse(yaml.getBoolean("upload.auto-upload", true));
        assertFalse(yaml.getBoolean("service.enabled", true));
        assertTrue(yaml.getBoolean("distribution.enabled"), "everything else is the bundled default");
        assertEquals(ConfigMigration.CURRENT, yaml.getInt("config-version", 0));
        String fallback = loaded.fallback();
        assertTrue(fallback.contains("no earlier configuration to fall back on"), fallback);
        assertTrue(fallback.contains("WITHOUT MERGING OR UPLOADING ON ITS OWN"), fallback);
        assertTrue(fallback.contains("/pm reload"), fallback);
        assertEquals(BROKEN, text(ConfigFiles.CONFIG));
        assertFalse(Files.exists(file(ConfigFiles.LAST_GOOD)), "no copy is made from a failed load");
    }

    @Test
    void anUnreadableLastGoodCopyIsReportedAndTheSafeDefaultsUsed() throws Exception {
        write(ConfigFiles.CONFIG, BROKEN);
        write(ConfigFiles.LAST_GOOD, "priority: [\n");

        ConfigFiles.Loaded loaded = loadForStartup();

        assertEquals(ConfigFiles.Source.SAFE_DEFAULTS, loaded.source());
        assertEquals(1, warnings.size(), warnings.toString());
        assertTrue(warnings.get(0).startsWith("config.last-good.yml cannot be read either: "), warnings.get(0));
    }

    @Test
    void aBrokenConfigOnReloadFailsWithoutWritingAnything() throws Exception {
        write(ConfigFiles.CONFIG, CUSTOM);
        load();
        write(ConfigFiles.CONFIG, BROKEN);

        ConfigFiles.Unreadable e = assertThrows(ConfigFiles.Unreadable.class, this::load);

        assertTrue(e.getMessage().startsWith("config.yml is not valid YAML ("), e.getMessage());
        assertTrue(e.problem().contains("line 4, column"), e.problem());
        assertEquals(BROKEN, text(ConfigFiles.CONFIG));
        assertEquals(CUSTOM, text(ConfigFiles.LAST_GOOD), "the last good copy is kept");
        assertEquals(e.problem(), ConfigFiles.problem(folder), "the commands that write config.yml see it too");
    }

    @Test
    void theReloadFailureSaysTheSettingsInUseAreUnchanged() {
        String line = ConfigManager.unchangedMessage("config.yml is not valid YAML (x at line 4, column 2)",
                ConfigFiles.Source.CONFIG);
        assertEquals("config.yml is not valid YAML (x at line 4, column 2). The settings in use are unchanged; "
                + "fix the file and run /pm reload.", line);
        assertTrue(ConfigManager.unchangedMessage("why", ConfigFiles.Source.LAST_GOOD)
                .contains("unchanged (from config.last-good.yml)"));
    }

    @Test
    void aFixedConfigIsUsedAgainAndBecomesTheLastGoodCopy() throws Exception {
        write(ConfigFiles.CONFIG, CUSTOM);
        load();
        write(ConfigFiles.CONFIG, BROKEN);
        assertEquals(ConfigFiles.Source.LAST_GOOD, loadForStartup().source());

        String fixed = CUSTOM.replace("provider: \"s3\"", "provider: \"self-host\"");
        write(ConfigFiles.CONFIG, fixed);
        ConfigFiles.Loaded loaded = load();

        assertEquals(ConfigFiles.Source.CONFIG, loaded.source());
        assertEquals("self-host", loaded.yaml().getString("upload.provider"));
        assertEquals(fixed, text(ConfigFiles.LAST_GOOD));
        assertNull(ConfigFiles.problem(folder));
    }

    @Test
    void aBrokenOlderConfigIsNotMigrated() throws Exception {
        String brokenOld = "config-version: 11\nupdate-check:\n  enabled: false\n bad: [unclosed\n";
        write(ConfigFiles.CONFIG, brokenOld);

        loadForStartup();

        assertEquals(brokenOld, text(ConfigFiles.CONFIG));
        assertTrue(backups().isEmpty(), backups().toString());
        assertTrue(info.isEmpty(), info.toString());
        assertTrue(warnings.isEmpty(), "the fallback line explains it; the migration adds nothing: " + warnings);
    }

    @Test
    void theLastGoodCopyOfAMigratedConfigIsTheMigratedFile() throws Exception {
        write(ConfigFiles.CONFIG, "config-version: 11\nupdate-check:\n  enabled: false\n");

        ConfigFiles.Loaded loaded = load();

        assertEquals(List.of("config.v11-backup.yml"), backups());
        assertEquals(text(ConfigFiles.CONFIG), text(ConfigFiles.LAST_GOOD));
        assertEquals(ConfigMigration.CURRENT, loaded.yaml().getInt("config-version"));
        assertFalse(loaded.yaml().getBoolean("service.enabled", true));
    }

    @Test
    void anOlderLastGoodCopyIsReadAsItIsAndNeverMigrated() throws Exception {
        String old = "config-version: 11\nupdate-check:\n  enabled: false\npriority:\n  - \"a.zip\"\n";
        write(ConfigFiles.LAST_GOOD, old);
        write(ConfigFiles.CONFIG, BROKEN);

        ConfigFiles.Loaded loaded = loadForStartup();

        assertEquals(ConfigFiles.Source.LAST_GOOD, loaded.source());
        assertEquals("config.last-good.yml", loaded.source().fileName(), "the version notice names this file");
        assertEquals(11, loaded.yaml().getInt("config-version"));
        assertEquals(List.of("a.zip"), loaded.yaml().getStringList("priority"));
        assertEquals(old, text(ConfigFiles.LAST_GOOD));
        assertEquals(BROKEN, text(ConfigFiles.CONFIG));
        assertTrue(backups().isEmpty(), backups().toString());
    }
}
