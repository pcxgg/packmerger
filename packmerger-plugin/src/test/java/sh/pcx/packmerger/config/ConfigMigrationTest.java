package sh.pcx.packmerger.config;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** config.yml from before the PCX service: update-check moves to service, with a backup. */
class ConfigMigrationTest {

    @TempDir
    Path folder;

    static String bundled() throws Exception {
        try (InputStream in = ConfigMigrationTest.class.getClassLoader().getResourceAsStream("config.yml")) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private Path write(String text) throws Exception {
        Path file = folder.resolve("config.yml");
        Files.writeString(file, text, StandardCharsets.UTF_8);
        return file;
    }

    private static YamlConfiguration read(Path file) throws Exception {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.loadFromString(Files.readString(file, StandardCharsets.UTF_8));
        return yaml;
    }

    private static final String V11 = """
            # My own comment.
            config-version: 11
            server-name: "lobby"
            log-level: "info"
            # Update Check
            update-check:
              enabled: %s
              url: "https://raw.githubusercontent.com/pcxgg/packmerger/master/versions.json"
            """;

    @Test
    void anUpdateCheckThatWasOnBecomesTheServiceSectionWithABackup() throws Exception {
        String old = V11.formatted("true");
        Path file = write(old);

        ConfigMigration.Result result = ConfigMigration.migrate(file, bundled());

        assertEquals("config.v11-backup.yml", result.backup());
        assertEquals(old, Files.readString(folder.resolve("config.v11-backup.yml")));
        YamlConfiguration now = read(file);
        assertEquals(12, now.getInt("config-version"));
        assertFalse(now.contains("update-check"));
        for (String key : List.of("enabled", "updates", "announcements", "compatibility", "changelog", "languages",
                "reports")) {
            assertTrue(now.getBoolean("service." + key), key);
        }
        assertEquals("lobby", now.getString("server-name"));
        String text = Files.readString(file);
        assertTrue(text.contains("# My own comment."), text);
        assertTrue(text.contains("api.pcx.sh"), "the service section brings its comments:\n" + text);
        assertEquals(2, result.notes().size(), result.notes().toString());
        assertFalse(Files.exists(folder.resolve("config.yml.migrating")));
    }

    @Test
    void theFullOldBundledConfigChangesOnlyInTheVersionAndTheReplacedSection() throws Exception {
        String now = bundled();
        int at = now.indexOf("# =============================================================================\n# PCX Service");
        String service = now.substring(at);
        String old = now.replace("config-version: " + ConfigMigration.CURRENT, "config-version: 11")
                .replace(service, OLD_SECTION);
        Path file = write(old);

        ConfigMigration.migrate(file, now);

        assertEquals(now.replace("  enabled: true\n  # Tell admins", "  enabled: false\n  # Tell admins"),
                Files.readString(file), "every other line, comment and quote is kept as it was");
    }

    /**
     * The config.yml released with 1.3.0 (from tag v1.3.0; config-version 6), as an admin edited
     * it: every value it had is still there after the update, except update-check, which became
     * service, and the backup is the file as it was, named after version 6 (as the README says).
     */
    @Test
    void theReleased130ConfigKeepsEveryValueAndIsBackedUpAsVersion6() throws Exception {
        String released;
        try (InputStream in = getClass().getClassLoader().getResourceAsStream("migration/config-1.3.0.yml")) {
            assertNotNull(in, "migration/config-1.3.0.yml");
            released = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        String old = released.replace("server-name: \"\"", "server-name: \"lobby\"  # my own comment")
                .replace("update-check:\n  enabled: true", "update-check:\n  enabled: false");
        Path file = write(old);
        YamlConfiguration before = read(file);
        assertEquals(6, before.getInt("config-version"));

        ConfigMigration.Result result = ConfigMigration.migrate(file, bundled());

        assertEquals("config.v6-backup.yml", result.backup());
        assertEquals(old, Files.readString(folder.resolve("config.v6-backup.yml")));
        String migrated = Files.readString(file);
        assertTrue(migrated.contains("server-name: \"lobby\"  # my own comment"), "the admin's comment stays");
        YamlConfiguration after = read(file);
        assertEquals(ConfigMigration.CURRENT, after.getInt("config-version"));
        assertFalse(after.getBoolean("service.enabled"), "update-check.enabled: false carried over");
        assertFalse(after.contains("update-check"));
        for (String key : before.getKeys(true)) {
            if (key.equals("config-version") || key.startsWith("update-check") || before.isConfigurationSection(key)) {
                continue;
            }
            assertEquals(before.get(key), after.get(key), key);
        }
    }

    /** The end of the 1.3.x bundled config.yml. */
    private static final String OLD_SECTION = """
            # =============================================================================
            # Update Check
            # =============================================================================

            # PackMerger polls a small versions.json file in the GitHub repo on enable to
            # see if a newer release is available. Results are logged to the console and
            # admins see a one-line chat notice on join. No auto-download; everything is
            # advisory.
            #
            # This is an outbound request to raw.githubusercontent.com (GitHub), which sees
            # your server's IP address; nothing else is sent. Disable this if your server
            # doesn't have outbound internet or you don't want the startup HTTP call.
            update-check:
              enabled: false
              url: "https://raw.githubusercontent.com/pcxgg/packmerger/master/versions.json"
            """;

    @Test
    void anAdminsOwnCommentAboveTheOldSectionStays() throws Exception {
        Path file = write("config-version: 11\nlog-level: info\n\n# Ask Steve before changing this.\nupdate-check:\n"
                + "  enabled: true\n");
        ConfigMigration.migrate(file, bundled());
        String text = Files.readString(file);
        assertTrue(text.contains("# Ask Steve before changing this.\n"), text);
        assertTrue(text.startsWith("config-version: 12\nlog-level: info\n"), text);
    }

    @Test
    void anUpdateCheckThatWasOffSwitchesTheServiceOff() throws Exception {
        Path file = write(V11.formatted("false"));

        ConfigMigration.Result result = ConfigMigration.migrate(file, bundled());

        YamlConfiguration now = read(file);
        assertFalse(now.getBoolean("service.enabled", true));
        assertFalse(ServiceSettings.read(now).checks(), "nothing is asked");
        assertTrue(result.notes().stream().anyMatch(note -> note.contains("service.enabled: false")),
                result.notes().toString());
    }

    @Test
    void aUrlOfItsOwnIsNamedAsNoLongerUsed() throws Exception {
        Path file = write(V11.formatted("true").replace(
                "https://raw.githubusercontent.com/pcxgg/packmerger/master/versions.json", "https://mirror.example/v.json"));
        assertTrue(ConfigMigration.migrate(file, bundled()).notes().stream()
                .anyMatch(note -> note.contains("https://mirror.example/v.json")));

        Path again = write(V11.formatted("true").replace("pcxgg/packmerger/master", "PCX-Network/PackMerger/main"));
        assertTrue(ConfigMigration.migrate(again, bundled()).notes().stream()
                .noneMatch(note -> note.contains("no longer used")), "an old default is not news");
    }

    @Test
    void anOlderConfigWithUpdateCheckIsBroughtToTheCurrentVersion() throws Exception {
        Path file = write("config-version: 8\nupdate-check:\n  enabled: true\n");

        ConfigMigration.Result result = ConfigMigration.migrate(file, bundled());

        assertEquals("config.v8-backup.yml", result.backup());
        assertEquals("config-version: 8\nupdate-check:\n  enabled: true\n",
                Files.readString(folder.resolve("config.v8-backup.yml")));
        YamlConfiguration now = read(file);
        assertEquals(ConfigMigration.CURRENT, now.getInt("config-version"));
        assertTrue(now.getBoolean("service.enabled"));
        assertFalse(now.contains("update-check"));
        assertTrue(result.notes().stream().anyMatch(note -> note.contains("config-version 8 is now 12")),
                result.notes().toString());
    }

    @Test
    void anOlderConfigWithoutUpdateCheckIsBroughtToTheCurrentVersion() throws Exception {
        String old = "# Mine.\nconfig-version: 10   # do not touch\nserver-name: \"lobby\"\n";
        Path file = write(old);

        ConfigMigration.Result result = ConfigMigration.migrate(file, bundled());

        assertEquals("config.v10-backup.yml", result.backup());
        assertEquals(old, Files.readString(folder.resolve("config.v10-backup.yml")));
        assertEquals("# Mine.\nconfig-version: 12   # do not touch\nserver-name: \"lobby\"\n", Files.readString(file));
        assertFalse(ConfigMigration.migrate(file, bundled()).migrated(), "once is enough");
    }

    @Test
    void aVersion11ConfigWithoutUpdateCheckIsBroughtToTheCurrentVersion() throws Exception {
        Path file = write("config-version: 11\nlog-level: info\n");

        assertEquals("config.v11-backup.yml", ConfigMigration.migrate(file, bundled()).backup());
        assertEquals("config-version: 12\nlog-level: info\n", Files.readString(file));
    }

    @Test
    void aConfigFromBeforeConfigVersionGetsTheLine() throws Exception {
        Path file = write("# Old.\n\nserver-name: \"lobby\"\nupdate-check:\n  enabled: false\n");

        ConfigMigration.Result result = ConfigMigration.migrate(file, bundled());

        assertEquals("config.v0-backup.yml", result.backup());
        YamlConfiguration now = read(file);
        assertEquals(ConfigMigration.CURRENT, now.getInt("config-version"));
        assertEquals("lobby", now.getString("server-name"));
        assertFalse(now.getBoolean("service.enabled", true));
        assertTrue(Files.readString(file).startsWith("# Old.\n\nconfig-version: 12\n\nserver-name:"),
                Files.readString(file));
    }

    @Test
    void aFailedWriteLeavesNoBackupOrTemporaryFile() throws Exception {
        Path file = write(V11.formatted("true"));
        Files.createDirectories(folder.resolve("config.yml.migrating").resolve("in-the-way"));

        try {
            ConfigMigration.migrate(file, bundled());
        } catch (java.io.IOException expected) {
            // the temporary file cannot be written
        }

        assertFalse(Files.exists(folder.resolve("config.v11-backup.yml")));
        assertEquals(V11.formatted("true"), Files.readString(file));
    }

    @Test
    void aBackupIsNeverOverwritten() throws Exception {
        Files.writeString(folder.resolve("config.v11-backup.yml"), "older backup");
        Path file = write(V11.formatted("true"));

        assertEquals("config.v11-backup-1.yml", ConfigMigration.migrate(file, bundled()).backup());
        assertEquals("older backup", Files.readString(folder.resolve("config.v11-backup.yml")));
    }

    @Test
    void aCurrentOrBrokenOrMissingConfigIsLeftAlone() throws Exception {
        Path current = write("config-version: 12\nservice:\n  enabled: false\n");
        assertFalse(ConfigMigration.migrate(current, bundled()).migrated());
        assertEquals("config-version: 12\nservice:\n  enabled: false\n", Files.readString(current));
        assertNull(ConfigMigration.migrate(current, bundled()).unreadable());

        Path broken = write("config-version: 11\nupdate-check: [unclosed\n");
        ConfigMigration.Result unreadable = ConfigMigration.migrate(broken, bundled());
        assertFalse(unreadable.migrated());
        assertNotNull(unreadable.unreadable(), "the parse problem is returned");
        assertTrue(unreadable.unreadable().contains("line 3"), unreadable.unreadable());
        assertFalse(unreadable.unreadable().contains("\n"), "one line");

        assertFalse(ConfigMigration.migrate(folder.resolve("absent.yml"), bundled()).migrated());
        try (var files = Files.list(folder)) {
            assertEquals(1, files.count(), "no backup written");
        }
    }

    @Test
    void theBundledConfigIsCurrentAndHasTheServiceSectionInsteadOfUpdateCheck() throws Exception {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.loadFromString(bundled());
        assertEquals(ConfigMigration.CURRENT, yaml.getInt("config-version"));
        assertNull(yaml.get("update-check"));
        assertEquals(ServiceSettings.DEFAULTS, ServiceSettings.read(yaml));
        assertEquals("en", yaml.getString("language"));
    }

    @Test
    void eachServicePartNeedsTheMasterSwitch() {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("service.announcements", false);
        ServiceSettings some = ServiceSettings.read(yaml);
        assertTrue(some.updates() && some.compatibility() && some.checks());
        assertFalse(some.announcements());

        yaml.set("service.enabled", false);
        ServiceSettings off = ServiceSettings.read(yaml);
        assertFalse(off.updates() || off.announcements() || off.compatibility() || off.changelog()
                || off.languages() || off.reports() || off.checks());
    }
}
