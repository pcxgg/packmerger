package sh.pcx.packmerger.testkit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

/**
 * Test kit: the message files and the code that sends them. Extend it once.
 *
 * <p>The contract: every message is one flat text; every translation ({@code messages_<code>.yml})
 * has every English key and keeps every tag ({@code <time>}) of it; every key the code sends is in
 * messages.yml; every key in messages.yml is sent somewhere (a key written as {@code "help-" + name}
 * counts every {@code help-...} key as sent); and the classes that talk to players (by default
 * those in the {@code command}, {@code listener} and {@code menu} packages) write no text of their
 * own into a message, an item or an inventory title: all of it comes from the message files, so
 * every word can be translated and changed by admins.
 */
public abstract class MessagesContract {

    private static final Pattern TAG = Pattern.compile("<([a-z_-]+)>");

    /** The first string literal given to a call that sends or looks up a message by key. */
    protected Pattern sendingCall() {
        return Pattern.compile("(?:\\bsend|\\bmessage|messages(?:\\(\\))?\\.get|\\bNotice|\\bnotice)\\("
                + "(?:[^()\"]|\\([^()]*\\))*?\"([a-z][a-z0-9-]*)\"(\\s*\\+)?");
    }

    /** A call that puts text in front of a player, with a literal containing a word. */
    protected Pattern literalText() {
        return Pattern.compile("\\b(?:sendMessage|sendRichMessage|sendPlainMessage|kickPlayer|kick|disallow"
                + "|setDisplayName|setLore|setItemName|createInventory|sendActionBar|sendTitle|broadcastMessage"
                + "|broadcast|text|miniMessage|deserialize)\\((?:[^()\"]|\\([^()]*\\))*\"[^\"]*[A-Za-z]{2,}[^\"]*\"");
    }

    /** Packages (folder names) whose classes talk to players. */
    protected Set<String> playerFacingPackages() {
        return Set.of("command", "listener", "menu");
    }

    /** Keys in messages.yml that no code sends by name on purpose (read by another plugin, say). */
    protected Set<String> sentElsewhere() {
        return Set.of();
    }

    /** A trailing comment that lets a line through the literal-text check, with the reason after it. */
    public static final String ALLOW_LITERAL = "test-kit: not player text";

    protected Path resources() {
        return Path.of("src/main/resources");
    }

    /** The English messages file in {@link #resources()}. */
    protected String messagesFile() {
        return "messages.yml";
    }

    /** A message key as a string literal in code; group 1 is the key. */
    protected Pattern keyLiteral() {
        return Pattern.compile("\"([a-z][a-z0-9-]*)\"");
    }

    /** Parses a messages file; a plugin whose keys contain dots parses with another path separator. */
    protected YamlConfiguration parse(String text) throws Exception {
        return BukkitYaml.parse(text);
    }

    protected YamlConfiguration english() throws Exception {
        return parse(Files.readString(resources().resolve(messagesFile()), StandardCharsets.UTF_8));
    }

    /** Every bundled translation by language code. */
    protected Map<String, YamlConfiguration> translations() throws Exception {
        Map<String, YamlConfiguration> out = new TreeMap<>();
        try (Stream<Path> files = Files.list(resources())) {
            for (Path file : files.toList()) {
                String name = file.getFileName().toString();
                if (name.startsWith("messages_") && name.endsWith(".yml")) {
                    out.put(name.substring("messages_".length(), name.length() - ".yml".length()),
                            parse(Files.readString(file, StandardCharsets.UTF_8)));
                }
            }
        }
        return out;
    }

    static Set<String> tags(String template) {
        Set<String> out = new TreeSet<>();
        Matcher matcher = TAG.matcher(template == null ? "" : template);
        while (matcher.find()) {
            out.add(matcher.group(1));
        }
        return out;
    }

    /** The keys the shipped code sends, and the prefixes it builds keys from. */
    protected record Sent(Set<String> keys, Set<String> prefixes, List<SourceScan.Line> where) {
    }

    protected Sent sent() {
        Set<String> keys = new TreeSet<>();
        Set<String> prefixes = new TreeSet<>();
        List<SourceScan.Line> where = new ArrayList<>();
        Pattern call = sendingCall();
        for (SourceScan.Line line : SourceScan.shippedCode()) {
            Matcher matcher = call.matcher(line.text());
            while (matcher.find()) {
                if (matcher.group(2) != null) {
                    prefixes.add(matcher.group(1));
                } else {
                    keys.add(matcher.group(1));
                    where.add(line);
                }
            }
        }
        return new Sent(keys, prefixes, where);
    }

    @Test
    public void everyMessageIsASingleText() throws Exception {
        YamlConfiguration english = english();
        for (String key : english.getKeys(false)) {
            assertTrue(english.isString(key), key + " is not a single text");
        }
    }

    @Test
    public void everyTranslationHasEveryEnglishKeyAndKeepsItsTags() throws Exception {
        YamlConfiguration english = english();
        for (Map.Entry<String, YamlConfiguration> translation : translations().entrySet()) {
            String language = translation.getKey();
            assertEquals(english.getKeys(false), translation.getValue().getKeys(false), language + ": the keys");
            for (String key : english.getKeys(false)) {
                assertEquals(tags(english.getString(key)), tags(translation.getValue().getString(key)),
                        language + ": the tags of " + key);
            }
        }
    }

    @Test
    public void everyKeyTheCodeSendsIsInTheMessagesFile() throws Exception {
        Set<String> known = english().getKeys(false);
        Sent sent = sent();
        List<String> unknown = new ArrayList<>();
        for (SourceScan.Line line : sent.where()) {
            Matcher matcher = sendingCall().matcher(line.text());
            while (matcher.find()) {
                if (matcher.group(2) == null && !known.contains(matcher.group(1))) {
                    unknown.add(matcher.group(1) + " at " + line);
                }
            }
        }
        assertEquals(List.of(), unknown, "keys sent that " + messagesFile() + " does not have");
        for (String prefix : sent.prefixes()) {
            assertTrue(known.stream().anyMatch(key -> key.startsWith(prefix)),
                    "keys are built from \"" + prefix + "\" + ..., but " + messagesFile() + " has none that start with it");
        }
    }

    @Test
    public void everyKeyInTheMessagesFileIsSent() throws Exception {
        Sent sent = sent();
        Set<String> literals = new LinkedHashSet<>();
        Pattern literal = keyLiteral();
        for (SourceScan.Line line : SourceScan.shippedCode()) {
            Matcher matcher = literal.matcher(line.text());
            while (matcher.find()) {
                literals.add(matcher.group(1));
            }
        }
        Set<String> unsent = new TreeSet<>();
        for (String key : english().getKeys(false)) {
            boolean used = sent.keys().contains(key) || literals.contains(key) || sentElsewhere().contains(key)
                    || sent.prefixes().stream().anyMatch(key::startsWith);
            if (!used) {
                unsent.add(key);
            }
        }
        assertEquals(Set.of(), unsent, "keys in " + messagesFile() + " that no code sends");
    }

    @Test
    public void classesThatTalkToPlayersWriteNoTextOfTheirOwn() throws IOException {
        Pattern text = literalText();
        List<String> found = new ArrayList<>();
        for (SourceScan.Line line : SourceScan.shippedCode()) {
            String path = line.file().toString().replace('\\', '/');
            boolean facing = playerFacingPackages().stream().anyMatch(pkg -> path.contains("/" + pkg + "/"));
            if (facing && text.matcher(line.text()).find() && !line.text().contains(ALLOW_LITERAL)) {
                found.add(line.toString());
            }
        }
        assertEquals(List.of(), found, "player-facing text written into code; put it in messages.yml");
    }

    @Test
    public void theLiteralTextCheckFindsWhatItShould() {
        Pattern text = literalText();
        assertTrue(text.matcher("player.sendMessage(\"Welcome back!\");").find());
        assertTrue(text.matcher("meta.setDisplayName(ChatColor.RED + \"Close\");").find());
        assertTrue(text.matcher("Bukkit.createInventory(holder, 54, \"Seen players\");").find());
        assertFalse(text.matcher("send(sender, \"no-permission\");").find(), "a key is no text");
        assertFalse(text.matcher("plugin.text().send(sender, template, Map.of(\"name\", name));").find());
    }
}
