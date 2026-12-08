package sh.pcx.packmerger.config;

/**
 * The {@code service:} section: what the plugin asks the PCX service (api.pcx.sh) for. Each
 * part needs {@code enabled} as well as its own switch; the accessors answer for both.
 * Immutable; any thread.
 *
 * @param enabled       the master switch: off, the plugin never contacts the service
 * @param updates       tell admins about a newer release
 * @param announcements show the plugin author's announcements to admins
 * @param compatibility warn when this Minecraft version needs a newer plugin version, or this
 *                      plugin version is known to be unsafe
 * @param changelog     {@code /<alias> changelog}
 * @param languages     {@code /<alias> language download <code>}
 * @param reports       {@code /<alias> report}: an error report the admin confirms before sending
 */
public record ServiceSettings(boolean enabled, boolean updates, boolean announcements, boolean compatibility,
                              boolean changelog, boolean languages, boolean reports) {

    /** Everything on, the default. */
    public static final ServiceSettings DEFAULTS = new ServiceSettings(true, true, true, true, true, true, true);

    /** The {@code service:} section of {@code config}; a missing key is on. */
    public static ServiceSettings read(org.bukkit.configuration.ConfigurationSection config) {
        return new ServiceSettings(
                config.getBoolean("service.enabled", DEFAULTS.enabled),
                config.getBoolean("service.updates", DEFAULTS.updates),
                config.getBoolean("service.announcements", DEFAULTS.announcements),
                config.getBoolean("service.compatibility", DEFAULTS.compatibility),
                config.getBoolean("service.changelog", DEFAULTS.changelog),
                config.getBoolean("service.languages", DEFAULTS.languages),
                config.getBoolean("service.reports", DEFAULTS.reports));
    }

    @Override
    public boolean updates() {
        return enabled && updates;
    }

    @Override
    public boolean announcements() {
        return enabled && announcements;
    }

    @Override
    public boolean compatibility() {
        return enabled && compatibility;
    }

    @Override
    public boolean changelog() {
        return enabled && changelog;
    }

    @Override
    public boolean languages() {
        return enabled && languages;
    }

    @Override
    public boolean reports() {
        return enabled && reports;
    }

    /** Whether the start-up check runs at all: something it fetches is wanted. */
    public boolean checks() {
        return updates() || announcements() || compatibility();
    }

    /** Whether a part the check serves (updates, announcements, compatibility) is on here but was off in {@code previous}. */
    public boolean checkSwitchedOn(ServiceSettings previous) {
        return (updates() && !previous.updates())
                || (announcements() && !previous.announcements())
                || (compatibility() && !previous.compatibility());
    }
}
