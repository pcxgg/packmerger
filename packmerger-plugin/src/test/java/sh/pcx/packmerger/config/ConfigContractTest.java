package sh.pcx.packmerger.config;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.io.TempDir;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.yaml.snakeyaml.Yaml;
import sh.pcx.packmerger.common.testkit.ConfigContract;
import sh.pcx.packmerger.testkit.BukkitYaml;
import sh.pcx.packmerger.testkit.RecordingYaml;

/**
 * config.yml against the kit's config contract: the settings are read by {@link ConfigManager}
 * from a file that records every key asked for, with the bundled file as its defaults, as at load.
 */
class ConfigContractTest extends ConfigContract {

    @TempDir
    Path folder;

    // The self-host port is derived from the server's port: the settings need a server.
    @BeforeEach
    void startServer() {
        MockBukkit.mock();
    }

    @AfterEach
    void stopServer() {
        MockBukkit.unmock();
    }

    /** The bundled file as written: keys with no value (remote-packs:) stay, which Bukkit's parser drops. */
    @Override
    protected Map<?, ?> bundled() throws Exception {
        return new Yaml().load(BukkitYaml.resource("config.yml"));
    }

    @Override
    protected List<String> read(Map<?, ?> file, Set<String> asked) throws Exception {
        RecordingYaml yaml = new RecordingYaml(file, asked);
        yaml.setDefaults(new RecordingYaml(bundled(), new LinkedHashSet<>()));
        List<String> problems = new ArrayList<>();
        ConfigManager.read(yaml, problems::add);
        return problems;
    }

    @Override
    protected int currentVersion() {
        return ConfigMigration.CURRENT;
    }

    /** A config.yml from before config-version existed, through the migration. */
    @Override
    protected int migratedVersionOfTheOldestFile() throws Exception {
        Path file = folder.resolve("config.yml");
        Files.writeString(file, "server-name: \"lobby\"\nupdate-check:\n  enabled: true\n", StandardCharsets.UTF_8);
        ConfigMigration.migrate(file, BukkitYaml.resource("config.yml"));
        return YamlConfiguration.loadConfiguration(file.toFile()).getInt("config-version", 0);
    }

    @Override
    protected Set<String> absentOnPurpose() {
        // distribution.cache: removed in 1.3.0, read only to tell the admin it can go. The Discord
        // templates: optional overrides of the built-in texts, shown commented out in the file.
        return Set.of("distribution.cache", "notifications.discord.templates.rollback",
                "notifications.discord.templates.upload-failure", "notifications.discord.templates.hosting-problem",
                "notifications.discord.templates.hosting-recovered", "notifications.discord.templates.publish");
    }

    @Override
    protected List<Map<?, ?>> variants(Map<?, ?> bundled) {
        // The Discord details are read only once the webhook is switched on.
        return List.of(bundled, with(with(bundled, "notifications.discord.enabled", true),
                "notifications.discord.webhook-url", "https://discord.com/api/webhooks/1/kit"));
    }

    @Override
    protected Map<String, String> theWrongValueIsValidAt() {
        return Map.of("bedrock.item-model-base-item-overrides",
                "each entry maps an item model to a list of Java items, which is the shape of the wrong value: "
                        + "{not: [a, value]} maps the model minecraft:not to the items minecraft:a and minecraft:value");
    }
}
