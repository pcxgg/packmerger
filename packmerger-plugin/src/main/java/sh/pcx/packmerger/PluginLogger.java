package sh.pcx.packmerger;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.Bukkit;

import java.util.logging.Level;

/**
 * Console logging system with MiniMessage-colored category tags and
 * configurable log levels.
 *
 * <p>
 * Informational and debug messages are sent to the console via
 * {@link Bukkit#getConsoleSender()} for colored output; warnings and errors go through the
 * plugin's logger at {@code WARNING} and {@code SEVERE}, so they are warnings and errors in the
 * server log. Message content is appended as {@link Component#text(String)} (not
 * parsed by
 * MiniMessage) to prevent tag injection from file paths or user input.
 * </p>
 *
 * <p>
 * Log levels control which messages are shown:
 * </p>
 * <ul>
 * <li>{@code DEBUG} — show everything (verbose)</li>
 * <li>{@code INFO} — normal operation (default)</li>
 * <li>{@code WARNING} — only warnings and errors</li>
 * <li>{@code ERROR} — only errors</li>
 * </ul>
 *
 * <p>
 * Category methods ({@link #merge}, {@link #upload}) are cosmetic tags at INFO
 * level.
 * </p>
 */
public class PluginLogger {

    /** Log levels in ascending severity order. */
    public enum LogLevel {
        DEBUG, INFO, WARNING, ERROR;

        /**
         * Parses a log level from a string, defaulting to {@link #INFO} if
         * unrecognized.
         *
         * @param name the level name (case-insensitive)
         * @return the matching log level, or INFO if invalid
         */
        public static LogLevel fromString(String name) {
            try {
                return valueOf(name.toUpperCase());
            } catch (IllegalArgumentException e) {
                return INFO;
            }
        }
    }

    private final PackMergerBootstrap plugin;
    private LogLevel minLevel;
    private static final MiniMessage MINI_MESSAGE = MiniMessage.miniMessage();
    /** Remembers the last error for {@code /pm report}; sends nothing. Null until set. */
    private volatile sh.pcx.packmerger.service.ErrorReports reports;

    /**
     * Creates a new plugin logger with the given minimum log level.
     *
     * @param plugin the owning plugin instance (used for stack trace logging)
     * @param level  the minimum log level as a string (e.g. "info", "debug")
     */
    public PluginLogger(PackMergerBootstrap plugin, String level) {
        this.plugin = plugin;
        this.minLevel = LogLevel.fromString(level);
    }

    /**
     * Updates the minimum log level. Called on config reload.
     *
     * @param level the new minimum log level as a string
     */
    public void setLevel(String level) {
        this.minLevel = LogLevel.fromString(level);
    }

    /** Where errors are remembered for {@code /pm report} (whatever the log level). */
    public void setErrorReports(sh.pcx.packmerger.service.ErrorReports reports) {
        this.reports = reports;
    }

    private void remember(boolean severe, String message, Throwable throwable) {
        sh.pcx.packmerger.service.ErrorReports sink = reports;
        if (sink != null) {
            sink.remember(severe, message, throwable);
        }
    }

    private boolean isEnabled(LogLevel level) {
        return level.ordinal() >= minLevel.ordinal();
    }

    private void log(String tag, String message) {
        Component component = MINI_MESSAGE.deserialize(
                "<white>[PackMerger]</white> " + tag).append(Component.text(" " + message));
        // Before enable finishes (or after disable) there may be no platform layer yet.
        if (plugin.getPlatform() != null) {
            plugin.getPlatform().sendMessage(Bukkit.getConsoleSender(), component);
        } else {
            plugin.getLogger().info(message);
        }
    }

    /** General operational messages. */
    public void info(String message) {
        if (!isEnabled(LogLevel.INFO))
            return;
        log("<white>[INFO]</white>", message);
    }

    /** Merge operation messages. */
    public void merge(String message) {
        if (!isEnabled(LogLevel.INFO))
            return;
        log("<aqua>[MERGE]</aqua>", message);
    }

    /** Upload and hosting messages. */
    public void upload(String message) {
        if (!isEnabled(LogLevel.INFO))
            return;
        log("<green>[UPLOAD]</green>", message);
    }

    /**
     * Validation-pipeline messages (pack_format checks, orphan reports, rollback
     * decisions).
     */
    public void validation(String message) {
        if (!isEnabled(LogLevel.INFO))
            return;
        log("<light_purple>[VALIDATION]</light_purple>", message);
    }

    /** Remote pack fetch messages (HTTP downloads, cache hits, fetch failures). */
    public void remote(String message) {
        if (!isEnabled(LogLevel.INFO))
            return;
        log("<blue>[REMOTE]</blue>", message);
    }

    /**
     * Non-fatal issue warnings, logged at {@link Level#WARNING} through the plugin's logger (the
     * server prefixes {@code [PackMerger]}), so the server log, log filters and monitoring see a
     * warning, not an INFO line.
     */
    public void warning(String message) {
        if (!isEnabled(LogLevel.WARNING))
            return;
        plugin.getLogger().log(Level.WARNING, message);
    }

    /** Non-fatal issue warnings with a stack trace, as one {@link Level#WARNING} record. */
    public void warning(String message, Throwable throwable) {
        remember(false, message, throwable);
        if (!isEnabled(LogLevel.WARNING))
            return;
        plugin.getLogger().log(Level.WARNING, message, throwable);
    }

    /** Failure messages, logged at {@link Level#SEVERE} (an ERROR line in the server log). */
    public void error(String message) {
        remember(true, message, null);
        if (!isEnabled(LogLevel.ERROR))
            return;
        plugin.getLogger().log(Level.SEVERE, message);
    }

    /** Failure messages with a stack trace, as one {@link Level#SEVERE} record. */
    public void error(String message, Throwable throwable) {
        remember(true, message, throwable);
        if (!isEnabled(LogLevel.ERROR))
            return;
        plugin.getLogger().log(Level.SEVERE, message, throwable);
    }

    /** Verbose debug messages, disabled by default. */
    public void debug(String message) {
        if (!isEnabled(LogLevel.DEBUG))
            return;
        log("<gray>[DEBUG]</gray>", message);
    }
}
