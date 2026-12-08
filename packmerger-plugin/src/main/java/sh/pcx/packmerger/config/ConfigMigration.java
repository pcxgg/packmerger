package sh.pcx.packmerger.config;

import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Brings a {@code config.yml} of an older {@code config-version} to the current one, before it is
 * read: keys that moved are rewritten and the version number is set. Options added since the
 * file's version are not written into it; they use their defaults. The file as it was is kept as
 * {@code config.v<version>-backup.yml} (never overwritten: a later one of the same version gets
 * {@code -backup-1}, {@code -backup-2}, ...), and the new file is written to a temporary file and
 * moved into place. The steps edit the text line by line, so every comment and value the admin
 * wrote elsewhere stays exactly as it was; a section that is added is copied, with its comments,
 * from the bundled config.yml. A file that does not parse is left alone; {@link Result#unreadable}
 * then says why, so the console can name the problem.
 *
 * <p>Steps:</p>
 * <ul>
 *   <li>11 to 12: {@code update-check} (a file on GitHub) is replaced by the {@code service}
 *   section (the PCX service at api.pcx.sh). {@code update-check.enabled: false} becomes
 *   {@code service.enabled: false}, so a server that did not want the call still makes none;
 *   {@code update-check.url} has no successor. Any older config with {@code update-check}
 *   gets the same change.</li>
 *   <li>Before 11: no key moved; options added since then use their defaults.</li>
 * </ul>
 *
 * <p>A file without {@code config-version} (written before it existed) counts as version 0
 * and gets the line.</p>
 *
 * <p>Blocking file work.</p>
 */
public final class ConfigMigration {

    /** The version this class migrates to. */
    public static final int CURRENT = 12;

    /**
     * What was done: nothing when {@code backup} is null.
     *
     * @param unreadable why the file could not be parsed (with the line and column when known), so
     *                   it was not checked; null when it parsed or does not exist
     */
    public record Result(String backup, List<String> notes, String unreadable) {

        public Result(String backup, List<String> notes) {
            this(backup, notes, null);
        }

        public boolean migrated() {
            return backup != null;
        }
    }

    /** The {@code update-check.url} values bundled configs had (organisation and branch changed over time). */
    static final Pattern OLD_DEFAULT_URL = Pattern.compile(
            "https://raw\\.githubusercontent\\.com/(?i:pcxgg|PCX-Network)/(?i:packmerger)/[^/]+/versions\\.json");

    private static final Result NOTHING = new Result(null, List.of());
    /** The {@code config-version} line; group 1 is a comment after the value. */
    private static final Pattern VERSION_LINE = Pattern.compile("^config-version\\s*:[^#]*?(\\s+#.*)?$");

    private ConfigMigration() {
    }

    /**
     * Migrates {@code configFile} when it needs it.
     *
     * @param bundledText the config.yml inside the jar, where new sections are copied from
     * @throws IOException when the file cannot be read or the new one cannot be written; the
     *                     old file is then unchanged
     */
    public static Result migrate(Path configFile, String bundledText) throws IOException {
        if (!Files.isRegularFile(configFile)) {
            return NOTHING;
        }
        String original = Files.readString(configFile, StandardCharsets.UTF_8);
        YamlConfiguration yaml = new YamlConfiguration();
        try {
            yaml.loadFromString(original);
        } catch (InvalidConfigurationException e) {
            return new Result(null, List.of(), describe(e));
        }
        int version = yaml.getInt("config-version", 0);
        if (version >= CURRENT) {
            return NOTHING;
        }

        List<String> notes = new ArrayList<>();
        List<String> lines = new ArrayList<>(List.of(original.split("\r?\n", -1)));
        boolean hadUpdateCheck = yaml.contains("update-check");
        if (hadUpdateCheck) {
            replaceUpdateCheck(lines, yaml, bundledText, notes);
        }
        setVersion(lines);
        notes.add("config-version " + version + " is now " + CURRENT + "; options added since then are not in "
                + "the file and use their defaults (the config.yml of this release lists every option)");
        String migrated = String.join("\n", lines);
        YamlConfiguration check = parse(migrated);
        if (check == null || check.getInt("config-version", 0) != CURRENT || check.contains("update-check")
                || (hadUpdateCheck && !check.isConfigurationSection("service"))) {
            throw new IOException("the rewritten file would not be valid; it was not changed");
        }

        Path folder = configFile.toAbsolutePath().getParent();
        Path temporary = folder.resolve(configFile.getFileName() + ".migrating");
        Files.writeString(temporary, migrated, StandardCharsets.UTF_8);
        String backup;
        try {
            backup = backupName(folder, version);
            Files.writeString(folder.resolve(backup), original, StandardCharsets.UTF_8);
            try {
                Files.move(temporary, configFile, StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temporary, configFile, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException | RuntimeException e) {
            Files.deleteIfExists(temporary);
            throw e;
        }
        return new Result(backup, notes);
    }

    /**
     * Sets the {@code config-version} line to {@link #CURRENT}, keeping a comment after it; a file
     * without one gets it above its first key.
     */
    private static void setVersion(List<String> lines) {
        for (int i = 0; i < lines.size(); i++) {
            java.util.regex.Matcher line = VERSION_LINE.matcher(lines.get(i));
            if (line.matches()) {
                lines.set(i, "config-version: " + CURRENT + (line.group(1) == null ? "" : line.group(1)));
                return;
            }
        }
        int first = 0;
        while (first < lines.size() && (lines.get(first).isBlank() || lines.get(first).startsWith("#"))) {
            first++;
        }
        if (first == lines.size()) {
            first = 0;
        }
        lines.add(first, "config-version: " + CURRENT);
        if (first + 1 < lines.size() && !lines.get(first + 1).isBlank()) {
            lines.add(first + 1, "");
        }
    }

    /** Step 11 to 12, on the lines of the file. */
    private static void replaceUpdateCheck(List<String> lines, YamlConfiguration yaml, String bundledText,
                                           List<String> notes) {
        boolean wanted = yaml.getBoolean("update-check.enabled", true);
        String url = yaml.getString("update-check.url", "");
        boolean hasService = yaml.contains("service");

        int[] old = block(lines, "update-check", true);
        List<String> replacement = new ArrayList<>();
        if (!hasService) {
            List<String> bundled = List.of(bundledText.split("\r?\n", -1));
            int[] section = block(bundled, "service", false);
            if (section != null) {
                replacement.addAll(bundled.subList(section[0], section[1]));
            } else {
                replacement.add("service:");
                replacement.add("  enabled: true");
            }
            if (!wanted) {
                for (int i = 0; i < replacement.size(); i++) {
                    if (replacement.get(i).matches("\\s+enabled:\\s*true\\s*(#.*)?")) {
                        replacement.set(i, replacement.get(i).replaceFirst("true", "false"));
                        break;
                    }
                }
            }
        }
        if (old != null) {
            lines.subList(old[0], old[1]).clear();
            lines.addAll(old[0], replacement);
        } else {
            lines.addAll(replacement);
        }

        notes.add("update-check is replaced by the service section: update notices now come from the PCX "
                + "service (api.pcx.sh)");
        if (!wanted) {
            notes.add("update-check.enabled: false is now service.enabled: false; PackMerger does not contact "
                    + "the PCX service");
        }
        if (url != null && !url.isBlank() && !OLD_DEFAULT_URL.matcher(url.strip()).matches()) {
            notes.add("update-check.url (" + url + ") is no longer used");
        }
    }

    /**
     * The lines of a top-level section: its key line, the indented lines under it, and the
     * comment paragraph and {@code # ====} banner right above it. With {@code ownCommentsOnly}
     * the paragraph and banner are only included when they talk about the section (the old
     * bundled text did), so a comment the admin wrote above it stays.
     *
     * @return {@code [first, end)}, or null when there is no such key
     */
    static int[] block(List<String> lines, String key, boolean ownCommentsOnly) {
        Pattern keyLine = Pattern.compile("^" + Pattern.quote(key) + ":\\s*(#.*)?$");
        int at = -1;
        for (int i = 0; i < lines.size(); i++) {
            if (keyLine.matcher(lines.get(i)).matches()) {
                at = i;
                break;
            }
        }
        if (at < 0) {
            return null;
        }
        int end = at + 1;
        int lastContent = at;
        while (end < lines.size()) {
            String line = lines.get(end);
            if (!line.isBlank() && !Character.isWhitespace(line.charAt(0))) {
                break;
            }
            if (!line.isBlank()) {
                lastContent = end;
            }
            end++;
        }
        end = lastContent + 1;

        int start = at;
        int paragraph = at;
        while (paragraph > 0 && lines.get(paragraph - 1).startsWith("#")) {
            paragraph--;
        }
        String word = key.replace('-', ' ').toLowerCase(Locale.ROOT);
        if (paragraph < at && (!ownCommentsOnly || mentions(lines.subList(paragraph, at), key, word))) {
            start = paragraph;
            int blank = start;
            while (blank > 0 && lines.get(blank - 1).isBlank()) {
                blank--;
            }
            if (blank >= 3 && blank < start && isBanner(lines, blank - 3)) {
                start = blank - 3;
            }
        } else if (paragraph == at) {
            // No paragraph: a banner straight above the key still belongs to it.
            if (at >= 3 && isBanner(lines, at - 3)) {
                start = at - 3;
            }
        }
        return new int[] {start, end};
    }

    private static boolean mentions(List<String> comments, String key, String word) {
        for (String line : comments) {
            String lower = line.toLowerCase(Locale.ROOT);
            if (lower.contains(key) || lower.contains(word) || lower.contains("versions.json")
                    || lower.contains("api.pcx.sh")) {
                return true;
            }
        }
        return false;
    }

    /** {@code # ====}, {@code # Title}, {@code # ====} starting at {@code i}. */
    private static boolean isBanner(List<String> lines, int i) {
        return i >= 0 && i + 2 < lines.size()
                && lines.get(i).startsWith("# ===") && lines.get(i + 1).startsWith("# ")
                && !lines.get(i + 1).startsWith("# ===") && lines.get(i + 2).startsWith("# ===");
    }

    private static YamlConfiguration parse(String text) {
        YamlConfiguration yaml = new YamlConfiguration();
        try {
            yaml.loadFromString(text);
            return yaml;
        } catch (InvalidConfigurationException e) {
            return null;
        }
    }

    /**
     * One line for a YAML problem: SnakeYAML's description with the line and column it points at,
     * else the first line of the message.
     */
    static String describe(InvalidConfigurationException e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof org.yaml.snakeyaml.error.MarkedYAMLException marked && marked.getProblem() != null) {
                org.yaml.snakeyaml.error.Mark mark = marked.getProblemMark();
                return marked.getProblem() + (mark == null ? ""
                        : " at line " + (mark.getLine() + 1) + ", column " + (mark.getColumn() + 1));
            }
        }
        String message = e.getMessage() == null ? e.toString() : e.getMessage();
        return message.lines().map(String::strip).filter(line -> !line.isEmpty()).findFirst().orElse(message);
    }

    private static String backupName(Path folder, int version) {
        String base = "config.v" + version + "-backup";
        String name = base + ".yml";
        for (int i = 1; Files.exists(folder.resolve(name)); i++) {
            name = base + "-" + i + ".yml";
        }
        return name;
    }
}
