package sh.pcx.packmerger.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import sh.pcx.packmerger.pcxapi.ErrorReport;

/** Preparing an error report: the last error, the preview the admin reads, and the confirm window. */
class ErrorReportsTest {

    @TempDir
    Path folder;

    private final AtomicLong now = new AtomicLong(1_000_000);
    private static final ErrorReports.Environment SERVER = new ErrorReports.Environment("packmerger", "1.0.0",
            "Paper 26.3", "26.3", "21.0.5");

    @Test
    void theLastErrorOrWarningWithAnExceptionIsRemembered() {
        ErrorReports reports = new ErrorReports(folder, now::get);

        reports.remember(false, "just a warning", null);
        assertEquals("", reports.lastError());
        reports.remember(false, "a warning with a cause", new IllegalStateException("boom"));
        assertTrue(reports.lastError().contains("WARNING: a warning with a cause"));
        assertTrue(reports.lastError().contains("java.lang.IllegalStateException: boom"));
        reports.remember(true, "upload failed", null);
        assertTrue(reports.lastError().contains("SEVERE: upload failed"));
        reports.remember(false, "only a warning again", null);
        assertTrue(reports.lastError().contains("upload failed"));
    }

    @Test
    void thePreviewFileHoldsExactlyWhatWillBeSentWithSecretsStripped() throws Exception {
        ErrorReports reports = new ErrorReports(folder, now::get);
        ErrorReport report = reports.prepare("console", SERVER,
                "storage:\n  mysql:\n    password: \"hunter2\"\n    port: 3306\n", "after reload");

        String preview = Files.readString(folder.resolve(ErrorReports.PREVIEW_FILE));
        assertEquals(report.preview(), preview);
        assertFalse(preview.contains("hunter2"));
        assertFalse(report.toJson().contains("hunter2"));
        assertTrue(preview.contains("port: 3306"));
        assertTrue(preview.contains("after reload"));
    }

    @Test
    void aReportIsOnlyForWhoPreparedItAndOnlyForFiveMinutes() throws Exception {
        ErrorReports reports = new ErrorReports(folder, now::get);
        reports.prepare("console", SERVER, "", "");
        assertTrue(reports.take("someone-else").isEmpty());
        assertTrue(reports.take("console").isPresent());
        assertTrue(reports.take("console").isEmpty(), "taken once");

        reports.prepare("console", SERVER, "", "");
        now.addAndGet(ErrorReports.CONFIRM_MS + 1);
        assertTrue(reports.take("console").isEmpty(), "expired");
    }
}
