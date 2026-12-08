package sh.pcx.packmerger.pcxapi;

/**
 * An opt-in error report for {@code POST /v1/reports}, built only when an admin asks for one.
 * Every field is cut to the service's limits when the report is made, so what the admin is shown
 * ({@link #preview}) is exactly what {@link #toJson} sends. The config must already have gone
 * through {@link Secrets#strip}. Immutable; any thread.
 *
 * @param error  the last error and its stack trace
 * @param config the stripped config, may be empty
 * @param notes  what the admin adds, may be empty
 */
public record ErrorReport(String plugin, String pluginVersion, String platform, String minecraftVersion,
                          String javaVersion, String error, String config, String notes) {

    static final int SHORT_LIMIT = 64;
    static final int ERROR_LIMIT = 131_072;
    static final int CONFIG_LIMIT = 98_304;
    static final int NOTES_LIMIT = 4_000;

    public ErrorReport {
        plugin = cut(plugin, 40);
        pluginVersion = cut(pluginVersion, 40);
        platform = orUnknown(cut(platform, SHORT_LIMIT));
        minecraftVersion = orUnknown(cut(minecraftVersion, SHORT_LIMIT));
        javaVersion = orUnknown(cut(javaVersion, SHORT_LIMIT));
        error = cut(error, ERROR_LIMIT);
        if (error.isBlank()) {
            error = "No error was recorded since the server started.";
        }
        config = cut(config, CONFIG_LIMIT);
        notes = cut(notes, NOTES_LIMIT);
    }

    /** The request body. */
    public String toJson() {
        StringBuilder out = new StringBuilder("{");
        field(out, "plugin", plugin);
        field(out, "plugin_version", pluginVersion);
        field(out, "platform", platform);
        field(out, "minecraft_version", minecraftVersion);
        field(out, "java_version", javaVersion);
        field(out, "error", error);
        if (!config.isEmpty()) {
            field(out, "config", config);
        }
        if (!notes.isEmpty()) {
            field(out, "notes", notes);
        }
        out.setLength(out.length() - 1);
        return out.append('}').toString();
    }

    /** Everything that will be sent, as plain text for the admin to read before confirming. */
    public String preview() {
        return "Plugin:     " + plugin + " " + pluginVersion + "\n"
                + "Platform:   " + platform + "\n"
                + "Minecraft:  " + minecraftVersion + "\n"
                + "Java:       " + javaVersion + "\n"
                + "\n== Error ==\n" + error + "\n"
                + "\n== Config (secrets stripped) ==\n" + (config.isEmpty() ? "(none)\n" : config)
                + "\n== Notes ==\n" + (notes.isEmpty() ? "(none)" : notes) + "\n";
    }

    private static void field(StringBuilder out, String name, String value) {
        out.append(Json.quote(name)).append(':').append(Json.quote(value)).append(',');
    }

    private static String cut(String text, int limit) {
        if (text == null) {
            return "";
        }
        return text.length() <= limit ? text : text.substring(0, limit);
    }

    private static String orUnknown(String text) {
        return text.isBlank() ? "unknown" : text;
    }
}
