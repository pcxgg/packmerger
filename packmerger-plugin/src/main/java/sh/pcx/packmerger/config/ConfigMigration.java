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
 * Rewrites a {@code config.yml} whose keys moved, before it is read. Each step goes from one
 * {@code config-version} to the next; the file as it was is kept as
 * {@code config.v<version>-backup.yml} (never overwritten: a later one of the same version gets
 * {@code -backup-1}, {@code -backup-2}, ...), and the new file is written to a temporary file and
 * moved into place. The steps edit the text line by line, so every comment and value the admin
 * wrote elsewhere stays exactly as it was; a section that is added is copied, with its comments,
 * from the bundled config.yml. A file that does not parse is left alone (the plugin reports it as
 * before).
 *
 * <p>Steps:</p>
 * <ul>
 *   <li>11 to 12: {@code update-check} (a file on GitHub) is replaced by the {@code service}
 *   section (the PCX service at api.pcx.sh). {@code update-check.enabled: false} becomes
 *   {@code service.enabled: false}, so a server that did not want the call still makes none;
 *   {@code update-check.url} has no successor. A config older than 11 that still has
 *   {@code update-check} gets the same change but keeps its version number, so the
 *   older-config notice still names it.</li>
 * </ul>
 *
 * <p>Blocking file work.</p>
 */
public final class ConfigMigration {

    /** The version this class migrates to. */
    public static final int CURRENT = 12;

    /** What was done: nothing when {@code backup} is null. */
    public record Result(String backup, List<String> notes) {

        public boolean migrated() {
            return backup != null;
        }
    }

    /** The {@code update-check.url} values bundled configs had (organisation and branch changed over time). */
    static final Pattern OLD_DEFAULT_URL = Pattern.compile(
            "https://raw\\.githubusercontent\\.com/(?i:pcxgg|PCX-Network)/(?i:packmerger)/[^/]+/versions\\.json");

    private static final Result NOTHING = new Result(null, List.of());
    private static final Pattern VERSION_LINE = Pattern.compile("^config-version:\\s*\\d+");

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
        YamlConfiguration yaml = parse(original);
        if (yaml == null) {
            return NOTHING;
        }
        int version = yaml.getInt("config-version", 0);
        if (version >= CURRENT || !yaml.contains("update-check")) {
            return NOTHING;
        }

        List<String> notes = new ArrayList<>();
        List<String> lines = new ArrayList<>(List.of(original.split("\r?\n", -1)));
        replaceUpdateCheck(lines, yaml, bundledText, notes);
        if (version == CURRENT - 1) {
            for (int i = 0; i < lines.size(); i++) {
                if (VERSION_LINE.matcher(lines.get(i)).find()) {
                    lines.set(i, VERSION_LINE.matcher(lines.get(i)).replaceFirst("config-version: " + CURRENT));
                    break;
                }
            }
        }
        String migrated = String.join("\n", lines);
        YamlConfiguration check = parse(migrated);
        if (check == null || check.contains("update-check") || !check.isConfigurationSection("service")) {
            throw new IOException("the rewritten file would not be valid; it was not changed");
        }

        Path folder = configFile.toAbsolutePath().getParent();
        String backup = backupName(folder, version);
        Files.writeString(folder.resolve(backup), original, StandardCharsets.UTF_8);
        Path temporary = folder.resolve(configFile.getFileName() + ".migrating");
        Files.writeString(temporary, migrated, StandardCharsets.UTF_8);
        try {
            Files.move(temporary, configFile, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(temporary, configFile, StandardCopyOption.REPLACE_EXISTING);
        }
        return new Result(backup, notes);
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

    private static String backupName(Path folder, int version) {
        String base = "config.v" + version + "-backup";
        String name = base + ".yml";
        for (int i = 1; Files.exists(folder.resolve(name)); i++) {
            name = base + "-" + i + ".yml";
        }
        return name;
    }
}
