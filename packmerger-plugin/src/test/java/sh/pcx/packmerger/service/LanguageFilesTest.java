package sh.pcx.packmerger.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Saving a downloaded translation without losing an admin's edits. */
class LanguageFilesTest {

    @TempDir
    Path folder;

    private static final String V1 = "no-permission: \"<red>Keine Berechtigung.\"\n";
    private static final String V2 = "no-permission: \"<red>Das darfst du nicht.\"\n";

    private String file() throws IOException {
        return Files.readString(folder.resolve("messages_de.yml"), StandardCharsets.UTF_8);
    }

    @Test
    void aNewFileIsWrittenWithItsHeader() throws IOException {
        LanguageFiles.Saved saved = LanguageFiles.save(folder, "de", V1);
        assertEquals("messages_de.yml", saved.file());
        assertNull(saved.backup());
        assertTrue(file().startsWith(LanguageFiles.HEADER));
        assertTrue(file().endsWith(V1));
        assertFalse(LanguageFiles.edited(file()));
    }

    @Test
    void anUneditedDownloadIsReplacedWithoutABackup() throws IOException {
        LanguageFiles.save(folder, "de", V1);
        LanguageFiles.Saved saved = LanguageFiles.save(folder, "de", V2);
        assertNull(saved.backup());
        assertTrue(file().endsWith(V2));
        try (var files = Files.list(folder)) {
            assertEquals(1, files.count(), "no backup and no temporary file left");
        }
    }

    @Test
    void anEditedFileIsKeptAsABackupFirst() throws IOException {
        LanguageFiles.save(folder, "de", V1);
        Files.writeString(folder.resolve("messages_de.yml"), file() + "help-info: \"Mein Text\"\n");

        LanguageFiles.Saved saved = LanguageFiles.save(folder, "de", V2);

        assertTrue(saved.backup().startsWith("messages_de.yml.backup-"), saved.backup());
        assertTrue(Files.readString(folder.resolve(saved.backup())).contains("Mein Text"));
        assertTrue(file().endsWith(V2));
    }

    @Test
    void aFileTheAdminWroteThemselvesIsKeptAsABackup() throws IOException {
        Files.writeString(folder.resolve("messages_de.yml"), "no-permission: \"selbst geschrieben\"\n");
        assertTrue(LanguageFiles.save(folder, "de", V1).backup() != null);
    }

    @Test
    void theSameDownloadTwiceChangesNothing() throws IOException {
        LanguageFiles.save(folder, "de", V1);
        assertTrue(LanguageFiles.save(folder, "de", V1).unchanged());
    }

    @Test
    void textThatIsNotYamlIsNeverWritten() {
        assertThrows(IOException.class, () -> LanguageFiles.save(folder, "de", "a: [unclosed\n"));
        assertFalse(Files.exists(folder.resolve("messages_de.yml")));
    }
}
