package sh.pcx.packmerger.pcxapi;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Takes secrets out of a YAML config before it leaves the server in an error report. The PCX
 * service redacts again on arrival, but the plugin is the first line of defence, and the admin
 * sees the stripped text before anything is sent. Line-based and deliberately greedy: a value is
 * replaced by {@value #STRIPPED} when its key names a secret, an address, an account or a link
 * ({@code password}, {@code token}, {@code url}, {@code host}, {@code username}, ...), or when the
 * value itself holds a link or an IP address. Comment and blank lines are dropped. Stateless; any
 * thread.
 */
public final class Secrets {

    /** What a stripped value becomes. */
    public static final String STRIPPED = "'[stripped]'";

    /** Words in a key that mark its value as private. */
    private static final Set<String> PRIVATE_WORDS = Set.of("password", "passwd", "pass", "pwd", "secret",
            "token", "key", "apikey", "webhook", "url", "uri", "username", "user", "login", "host", "hostname",
            "address", "ip", "credential", "credentials", "auth", "dsn", "jdbc", "email", "mail");
    /** Fragments that mark a key as private wherever they appear in it. */
    private static final List<String> PRIVATE_FRAGMENTS = List.of("password", "secret", "token", "credential",
            "apikey");
    private static final Pattern KEY_LINE = Pattern.compile("^(\\s*(?:-\\s+)?)([^\\s:#'\"][^:#]*?|'[^']*'|\"[^\"]*\")"
            + "\\s*:(?:\\s+(.*)|\\s*)$");
    private static final Pattern LIST_ITEM = Pattern.compile("^(\\s*-\\s+)(.+)$");
    private static final Pattern IPV4 = Pattern.compile("\\b\\d{1,3}(\\.\\d{1,3}){3}\\b");
    private static final Pattern IPV6 = Pattern.compile("\\b[0-9a-fA-F]{1,4}(:[0-9a-fA-F]{0,4}){2,7}\\b");

    private Secrets() {
    }

    /** {@code yaml} with every private value replaced, comments and blank lines removed. */
    public static String strip(String yaml) {
        if (yaml == null || yaml.isEmpty()) {
            return "";
        }
        List<String> out = new ArrayList<>();
        // Inside a private key's block scalar or list: lines indented deeper than this are dropped.
        int skipDeeperThan = -1;
        for (String line : yaml.split("\r?\n", -1)) {
            String trimmed = line.strip();
            if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                continue;
            }
            int indent = line.length() - line.stripLeading().length();
            if (skipDeeperThan >= 0) {
                if (indent > skipDeeperThan || (indent == skipDeeperThan && trimmed.startsWith("- "))) {
                    continue;
                }
                skipDeeperThan = -1;
            }
            Matcher key = KEY_LINE.matcher(line);
            if (key.matches()) {
                String name = key.group(2);
                String value = key.group(3) == null ? "" : key.group(3).strip();
                boolean privateKey = isPrivateKey(name);
                if (value.isEmpty() || value.startsWith("#")) {
                    // A section, or a list or block on the following lines.
                    out.add(line.stripTrailing());
                    if (privateKey) {
                        out.set(out.size() - 1, key.group(1) + name + ": " + STRIPPED);
                        skipDeeperThan = indent;
                    }
                    continue;
                }
                if (value.startsWith("|") || value.startsWith(">")) {
                    // Block text is never needed to understand an error, and may hold anything.
                    out.add(key.group(1) + name + ": " + STRIPPED);
                    skipDeeperThan = indent;
                    continue;
                }
                if (privateKey || isPrivateValue(value)) {
                    out.add(key.group(1) + name + ": " + STRIPPED);
                } else {
                    out.add(line.stripTrailing());
                }
                continue;
            }
            Matcher item = LIST_ITEM.matcher(line);
            if (item.matches() && isPrivateValue(item.group(2))) {
                out.add(item.group(1) + STRIPPED);
                continue;
            }
            out.add(line.stripTrailing());
        }
        return String.join("\n", out) + "\n";
    }

    /** Whether a key's name says its value is private. */
    static boolean isPrivateKey(String key) {
        // camelCase keys split into words too: sslKey is "ssl key".
        String lower = key.replace("'", "").replace("\"", "").replaceAll("([a-z0-9])([A-Z])", "$1-$2")
                .toLowerCase(Locale.ROOT);
        for (String fragment : PRIVATE_FRAGMENTS) {
            if (lower.contains(fragment)) {
                return true;
            }
        }
        for (String word : lower.split("[-_.\\s]+")) {
            if (PRIVATE_WORDS.contains(word)) {
                return true;
            }
        }
        return false;
    }

    /** Whether a value holds a link or an address, whatever its key. */
    static boolean isPrivateValue(String value) {
        if (value.contains("://") || value.contains("@")) {
            return true;
        }
        Matcher v4 = IPV4.matcher(value);
        while (v4.find()) {
            if (!v4.group().startsWith("127.")) {
                return true;
            }
        }
        Matcher v6 = IPV6.matcher(value);
        while (v6.find()) {
            if (v6.group().chars().filter(c -> c == ':').count() >= 2 && !v6.group().equals("::1")) {
                return true;
            }
        }
        return false;
    }
}
