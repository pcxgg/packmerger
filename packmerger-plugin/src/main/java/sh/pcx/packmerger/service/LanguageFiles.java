package sh.pcx.packmerger.service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import sh.pcx.packmerger.config.MessageManager;
import sh.pcx.packmerger.pcxapi.ServiceClient;

/**
 * Writes a translation downloaded from the PCX service as {@code messages_<code>.yml} in the data
 * folder, where the language setting finds it. The file starts with a header holding the SHA-256
 * of the downloaded text, so a later download can tell whether the admin edited it: an unedited
 * file is replaced, an edited one is first copied to {@code messages_<code>.yml.backup-<time>}.
 * The text is only ever parsed as YAML. Blocking file work: off the main thread.
 */
public final class LanguageFiles {

    /** The first line of a downloaded file; the SHA-256 of everything after it follows. */
    static final String HEADER = "# Downloaded with /pm language download. Edit freely: a later download keeps "
            + "your edited copy as a backup. sha256 of the downloaded text: ";
    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");

    /**
     * What was done.
     *
     * @param file      the messages file's name
     * @param backup    the backup's name, null when none was needed
     * @param unchanged the file already held this text
     */
    public record Saved(String file, String backup, boolean unchanged) {
    }

    private LanguageFiles() {
    }

    /**
     * Saves {@code text} for {@code code}.
     *
     * @throws IOException when the text is not valid YAML or the file cannot be written
     */
    public static Saved save(Path dataFolder, String code, String text) throws IOException {
        YamlConfiguration yaml = new YamlConfiguration();
        try {
            yaml.loadFromString(text);
        } catch (InvalidConfigurationException e) {
            throw new IOException("the downloaded file is not valid YAML", e);
        }
        String name = MessageManager.messagesFile(code);
        Path target = dataFolder.resolve(name);
        String hash = ServiceClient.sha256(text.getBytes(StandardCharsets.UTF_8));
        String content = HEADER + hash + "\n" + text;
        Files.createDirectories(dataFolder);
        String backup = null;
        if (Files.isRegularFile(target)) {
            String existing = Files.readString(target, StandardCharsets.UTF_8);
            if (existing.equals(content)) {
                return new Saved(name, null, true);
            }
            if (edited(existing)) {
                backup = name + ".backup-" + LocalDateTime.now().format(STAMP);
                Files.copy(target, dataFolder.resolve(backup), StandardCopyOption.REPLACE_EXISTING);
            }
        }
        Path temporary = dataFolder.resolve(name + ".download");
        Files.writeString(temporary, content, StandardCharsets.UTF_8);
        Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
        return new Saved(name, backup, false);
    }

    /**
     * Whether a messages file differs from what was downloaded: no header (the bundled copy or
     * one the admin wrote), or a text that no longer matches the header's hash.
     */
    static boolean edited(String existing) {
        if (!existing.startsWith(HEADER)) {
            return true;
        }
        int newline = existing.indexOf('\n');
        if (newline < 0) {
            return true;
        }
        String recorded = existing.substring(HEADER.length(), newline).strip();
        String body = existing.substring(newline + 1);
        return !recorded.equals(ServiceClient.sha256(body.getBytes(StandardCharsets.UTF_8)));
    }
}
