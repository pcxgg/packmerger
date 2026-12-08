package sh.pcx.packmerger.pcxapi;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import org.junit.jupiter.api.Test;

class ErrorReportTest {

    @Test
    void theBodyHasTheDocumentedFieldsAndReadsBack() {
        ErrorReport report = new ErrorReport("packmerger", "1.2.0", "Paper 26.3-41", "26.3", "21.0.5",
                "java.lang.IllegalStateException: closed\n\tat x.y(Z.java:1)", "storage:\n  type: sqlite\n", "after reload");
        Map<?, ?> body = (Map<?, ?>) Json.parse(report.toJson());
        assertEquals("packmerger", body.get("plugin"));
        assertEquals("1.2.0", body.get("plugin_version"));
        assertEquals("Paper 26.3-41", body.get("platform"));
        assertEquals("26.3", body.get("minecraft_version"));
        assertEquals("21.0.5", body.get("java_version"));
        assertEquals("java.lang.IllegalStateException: closed\n\tat x.y(Z.java:1)", body.get("error"));
        assertEquals("storage:\n  type: sqlite\n", body.get("config"));
        assertEquals("after reload", body.get("notes"));
    }

    @Test
    void optionalFieldsAreLeftOutAndAMissingErrorIsSaidPlainly() {
        ErrorReport report = new ErrorReport("packmerger", "1.0.0", "", "26.3", "21", "", "", "");
        Map<?, ?> body = (Map<?, ?>) Json.parse(report.toJson());
        assertFalse(body.containsKey("config"));
        assertFalse(body.containsKey("notes"));
        assertEquals("unknown", body.get("platform"));
        assertEquals("No error was recorded since the server started.", body.get("error"));
    }

    @Test
    void fieldsAreCutToTheServicesLimitsBeforeThePreview() {
        ErrorReport report = new ErrorReport("packmerger", "1.0.0", "p".repeat(100), "26.3", "21",
                "e".repeat(200_000), "c".repeat(100_000), "n".repeat(5_000));
        assertEquals(ErrorReport.SHORT_LIMIT, report.platform().length());
        assertEquals(ErrorReport.ERROR_LIMIT, report.error().length());
        assertEquals(ErrorReport.CONFIG_LIMIT, report.config().length());
        assertEquals(ErrorReport.NOTES_LIMIT, report.notes().length());
        assertTrue(report.toJson().length() < 256 * 1024, "under the service's body limit");
        assertTrue(report.preview().contains(report.error()));
    }
}
