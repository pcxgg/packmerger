package sh.pcx.packmerger.config;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.configuration.file.YamlConfiguration;
import sh.pcx.packmerger.PackMergerBootstrap;

import java.io.File;

/**
 * Manages player-facing messages loaded from {@code messages_en.yml}, or the
 * {@code messages_<language>.yml} the {@code language} setting names.
 *
 * <p>Messages use MiniMessage formatting with {@code {placeholder}} syntax for dynamic
 * values. Placeholder values are escaped via {@link MiniMessage#escapeTags(String)} before
 * substitution to prevent MiniMessage injection from user-generated content.</p>
 */
public class MessageManager {

    private final PackMergerBootstrap plugin;
    private final MiniMessage miniMessage = MiniMessage.miniMessage();
    private YamlConfiguration messages;

    public MessageManager(PackMergerBootstrap plugin) {
        this.plugin = plugin;
    }

    /** The messages file of a language: {@code messages_en.yml}, {@code messages_de.yml}. */
    public static String messagesFile(String language) {
        return "messages_" + language + ".yml";
    }

    /**
     * Saves the default {@code messages_en.yml} if it doesn't exist, then loads the messages of
     * the {@code language} setting: {@code messages_<language>.yml}, with every key it lacks
     * taken from {@code messages_en.yml}, and a key missing there from the bundled English.
     */
    public void load() {
        File file = new File(plugin.getDataFolder(), messagesFile("en"));
        if (!file.exists()) {
            plugin.saveResource(messagesFile("en"), false);
        }
        YamlConfiguration english = YamlConfiguration.loadConfiguration(file);
        // Keys added in newer versions fall back to the bundled defaults, so an older
        // messages_en.yml on disk never shows raw "<key>" placeholders.
        try (java.io.InputStream in = plugin.getLoader().getResource(messagesFile("en"))) {
            if (in != null) {
                english.setDefaults(YamlConfiguration.loadConfiguration(
                        new java.io.InputStreamReader(in, java.nio.charset.StandardCharsets.UTF_8)));
            }
        } catch (java.io.IOException e) {
            // No defaults: missing keys render as their name, as before.
        }
        String language = plugin.getConfigManager() == null ? "en" : plugin.getConfigManager().getLanguage();
        if (language.equals("en")) {
            messages = english;
            return;
        }
        File translated = new File(plugin.getDataFolder(), messagesFile(language));
        if (!translated.isFile()) {
            plugin.getPluginLogger().warning("language: there is no " + translated.getName() + "; using English. "
                    + "/pm language download " + language + " fetches it when a translation exists.");
            messages = english;
            return;
        }
        YamlConfiguration chosen = YamlConfiguration.loadConfiguration(translated);
        chosen.setDefaults(english);
        messages = chosen;
    }

    /**
     * Returns a parsed {@link Component} for the given message key with no placeholders.
     *
     * @param key the message key (e.g. {@code "reload.starting"})
     * @return the parsed component, or the key itself as a visible fallback if missing
     */
    public Component getMessage(String key) {
        String template = messages.getString(key);
        if (template == null) {
            return miniMessage.deserialize("<" + key + ">");
        }
        return miniMessage.deserialize(template);
    }

    /**
     * Returns a parsed {@link Component} for the given message key with placeholder substitution.
     *
     * <p>Replacements are provided as alternating key-value pairs. Values are escaped via
     * {@link MiniMessage#escapeTags(String)} to prevent injection.</p>
     *
     * @param key          the message key (e.g. {@code "validate.complete"})
     * @param replacements alternating placeholder name and value pairs
     *                     (e.g. {@code "warnings", "3", "errors", "1"})
     * @return the parsed component with placeholders resolved
     */
    public Component getMessage(String key, String... replacements) {
        String template = messages.getString(key);
        if (template == null) {
            return miniMessage.deserialize("<" + key + ">");
        }

        for (int i = 0; i < replacements.length - 1; i += 2) {
            String placeholder = replacements[i];
            String value = MiniMessage.miniMessage().escapeTags(replacements[i + 1]);
            template = template.replace("{" + placeholder + "}", value);
        }

        return miniMessage.deserialize(template);
    }
}
