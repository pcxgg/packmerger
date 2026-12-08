package sh.pcx.packmerger.config;

import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/**
 * Reads {@code config.yml} from the data folder: writes the bundled file on first start, brings
 * an older file to the current {@code config-version} ({@link ConfigMigration}) and returns it
 * parsed, with the bundled file as its defaults. Values are checked by {@link ConfigManager}.
 *
 * <p>A config.yml that cannot be parsed at all must not quietly turn into the defaults: those
 * would merge in another order, publish through another host and send other distribution
 * settings. Every config that loads is copied to {@value #LAST_GOOD}, byte for byte as it was
 * read, and only from a load that succeeded. At startup ({@link #loadForStartup}) a broken
 * config.yml is replaced by that copy, or, without one, by {@linkplain #safeDefaults safe
 * defaults} that merge, upload and contact nothing on their own. On {@code /pm reload}
 * ({@link #load}) a broken file is an {@link Unreadable} and the settings in use stay. A broken
 * config.yml is never migrated or written, and the migration never reads the last-good copy.
 *
 * <p>Blocking file work: called at enable and from {@code /pm reload} (off the main thread).</p>
 */
public final class ConfigFiles {

    public static final String CONFIG = "config.yml";
    /** Copy of the last config.yml that loaded, used at startup when config.yml is broken. */
    public static final String LAST_GOOD = "config.last-good.yml";

    /** Where the settings in use came from. */
    public enum Source {
        /** config.yml itself. */
        CONFIG(ConfigFiles.CONFIG),
        /** config.yml was broken at startup: the copy of the last one that loaded. */
        LAST_GOOD(ConfigFiles.LAST_GOOD),
        /** config.yml was broken at startup and there was no usable copy: {@link #safeDefaults}. */
        SAFE_DEFAULTS("the safe defaults");

        private final String fileName;

        Source(String fileName) {
            this.fileName = fileName;
        }

        /** The file the settings were read from, for console lines. */
        public String fileName() {
            return fileName;
        }
    }

    /**
     * @param yaml     the settings to read, with the bundled config.yml as defaults
     * @param source   where they came from
     * @param fallback why config.yml itself was not used, for the console; null when it was
     */
    public record Loaded(YamlConfiguration yaml, Source source, String fallback) {
    }

    /** config.yml is not valid YAML (or cannot be read); the message says where and why, on one line. */
    public static final class Unreadable extends Exception {
        private final String problem;

        Unreadable(String problem, boolean yaml, Throwable cause) {
            super(CONFIG + (yaml ? " is not valid YAML (" : " cannot be read (") + problem + ")", cause);
            this.problem = problem;
        }

        /** The parse problem with its line and column, without the file name. */
        public String problem() {
            return problem;
        }
    }

    private ConfigFiles() {
    }

    /**
     * Reads config.yml for {@code /pm reload} and the commands that change it. Nothing is written
     * when it does not parse.
     *
     * @param bundled the config.yml inside the jar
     * @param info    one-off information (migration steps)
     * @param warning problems that do not stop the load (last-good copy not saved)
     * @param failed  a migration that failed, with its exception
     * @throws Unreadable when config.yml is not valid YAML or cannot be read
     */
    public static Loaded load(Path dataFolder, String bundled, Consumer<String> info, Consumer<String> warning,
                              BiConsumer<String, Throwable> failed) throws Unreadable {
        Path config = dataFolder.resolve(CONFIG);
        try {
            Files.createDirectories(dataFolder);
            if (!Files.exists(config)) {
                Files.writeString(config, bundled, StandardCharsets.UTF_8);
            }
        } catch (IOException e) {
            throw new Unreadable("it cannot be written: " + oneLine(e), false, e);
        }
        // Parsed before the migration, so a broken file is never handed to it.
        read(config);
        ConfigManager.migrate(config, bundled, info, warning, failed);
        String text = read(config);
        YamlConfiguration yaml = parse(text, bundled);
        saveLastGood(dataFolder, text, warning);
        return new Loaded(yaml, Source.CONFIG, null);
    }

    /**
     * {@link #load}, except that a config.yml that cannot be read is replaced (see the class
     * comment) instead of failing. {@link Loaded#fallback()} says when that happened.
     */
    public static Loaded loadForStartup(Path dataFolder, String bundled, Consumer<String> info,
                                        Consumer<String> warning, BiConsumer<String, Throwable> failed) {
        try {
            return load(dataFolder, bundled, info, warning, failed);
        } catch (Unreadable e) {
            String error = e.getMessage();
            Path lastGood = dataFolder.resolve(LAST_GOOD);
            if (Files.isRegularFile(lastGood)) {
                try {
                    String text = Files.readString(lastGood, StandardCharsets.UTF_8);
                    YamlConfiguration yaml = parse(text, bundled);
                    return new Loaded(yaml, Source.LAST_GOOD, CONFIG + " cannot be used (" + error + "). PackMerger "
                            + "runs with the last configuration that loaded (" + LAST_GOOD + ") until " + CONFIG
                            + " is fixed; then run /pm reload.");
                } catch (IOException unreadable) {
                    warning.accept(LAST_GOOD + " cannot be read either: " + oneLine(unreadable));
                } catch (Unreadable unreadable) {
                    warning.accept(LAST_GOOD + " cannot be read either: " + unreadable.problem());
                }
            }
            return new Loaded(safeDefaults(bundled), Source.SAFE_DEFAULTS, CONFIG + " cannot be used (" + error
                    + ") and there is no earlier configuration to fall back on. PackMerger runs on the defaults "
                    + "WITHOUT MERGING OR UPLOADING ON ITS OWN: no automatic merge, upload or file watching, and "
                    + "the PCX service is not contacted, until " + CONFIG + " is fixed; then run /pm reload.");
        }
    }

    /**
     * The bundled settings with everything that would act on its own switched off: the startup
     * merge, uploads (so no pack, not even the previous one, is published through a host the
     * real config may not use), the packs-folder and plugin-pack watchers, and the PCX service
     * (which the real config may have switched off). Commands still work.
     */
    static YamlConfiguration safeDefaults(String bundled) {
        YamlConfiguration yaml;
        try {
            // The bundled values themselves (config-version included), not only as defaults.
            yaml = bundledDefaults(bundled);
        } catch (InvalidConfigurationException e) {
            // A broken bundled file is caught by the build; the explicit values below still apply.
            yaml = new YamlConfiguration();
        }
        yaml.set("merge.auto-merge-on-startup", false);
        yaml.set("merge.hot-reload.enabled", false);
        yaml.set("plugin-packs.watch.enabled", false);
        yaml.set("upload.auto-upload", false);
        yaml.set("service.enabled", false);
        return yaml;
    }

    /**
     * Why config.yml cannot be used right now, or null when it parses (or does not exist yet).
     * Commands that write config.yml ask first, so a broken file is never overwritten.
     */
    public static String problem(Path dataFolder) {
        Path config = dataFolder.resolve(CONFIG);
        if (!Files.exists(config)) {
            return null;
        }
        try {
            read(config);
            return null;
        } catch (Unreadable e) {
            return e.problem();
        }
    }

    /** Reads config.yml and checks that it parses. */
    private static String read(Path config) throws Unreadable {
        String text;
        try {
            text = Files.readString(config, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new Unreadable(oneLine(e), false, e);
        }
        try {
            new YamlConfiguration().loadFromString(text);
        } catch (InvalidConfigurationException e) {
            throw new Unreadable(ConfigMigration.describe(e), true, e);
        }
        return text;
    }

    private static YamlConfiguration parse(String text, String bundled) throws Unreadable {
        YamlConfiguration yaml = new YamlConfiguration();
        try {
            yaml.loadFromString(text);
        } catch (InvalidConfigurationException e) {
            throw new Unreadable(ConfigMigration.describe(e), true, e);
        }
        try {
            yaml.setDefaults(bundledDefaults(bundled));
        } catch (InvalidConfigurationException e) {
            // As JavaPlugin#reloadConfig: no defaults when the bundled file cannot be read.
        }
        return yaml;
    }

    private static YamlConfiguration bundledDefaults(String bundled) throws InvalidConfigurationException {
        YamlConfiguration defaults = new YamlConfiguration();
        defaults.loadFromString(bundled == null ? "" : bundled);
        return defaults;
    }

    /**
     * Writes {@code text}, the config.yml that just loaded, to {@value #LAST_GOOD}: to a temporary
     * file first, then moved into place, so a crash never leaves half a copy.
     */
    private static void saveLastGood(Path dataFolder, String text, Consumer<String> warning) {
        Path lastGood = dataFolder.resolve(LAST_GOOD);
        Path temporary = dataFolder.resolve(LAST_GOOD + ".tmp");
        try {
            Files.writeString(temporary, text, StandardCharsets.UTF_8);
            try {
                Files.move(temporary, lastGood, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temporary, lastGood, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            try {
                Files.deleteIfExists(temporary);
            } catch (IOException ignored) {
                // Left behind; overwritten by the next load.
            }
            warning.accept("Could not save " + LAST_GOOD + " (the fallback for a broken config.yml): " + oneLine(e));
        }
    }

    private static String oneLine(Exception e) {
        if (e instanceof InvalidConfigurationException invalid) {
            return ConfigMigration.describe(invalid);
        }
        String message = e.getMessage() == null ? e.toString() : e.getMessage();
        return message.lines().map(String::strip).filter(line -> !line.isEmpty()).findFirst().orElse(message);
    }
}
