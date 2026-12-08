package sh.pcx.packmerger.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import sh.pcx.packmerger.service.ErrorReports;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A config.yml that cannot be updated is logged with its exception, so /pm report has it. */
class ConfigMigrationLogTest {

    @TempDir
    Path folder;

    @Test
    void aFailedMigrationReachesTheErrorReport() throws Exception {
        Path file = folder.resolve("config.yml");
        String old = "config-version: 11\nupdate-check:\n  enabled: true\n";
        Files.writeString(file, old, StandardCharsets.UTF_8);
        // The temporary file the new config is written to cannot be created.
        Files.createDirectories(folder.resolve("config.yml.migrating").resolve("in-the-way"));

        ErrorReports reports = new ErrorReports(folder, () -> 0L);
        List<String> info = new ArrayList<>();
        List<Throwable> thrown = new ArrayList<>();
        ConfigManager.migrate(file, ConfigMigrationTest.bundled(), info::add, (message, error) -> {
            thrown.add(error);
            reports.remember(false, message, error);
        });

        assertEquals(1, thrown.size());
        assertNotNull(thrown.get(0), "the failure is logged with its exception");
        assertTrue(reports.lastError().contains("config.yml could not be updated"), reports.lastError());
        assertTrue(info.isEmpty(), info.toString());
        assertEquals(old, Files.readString(file, StandardCharsets.UTF_8));
    }
}
