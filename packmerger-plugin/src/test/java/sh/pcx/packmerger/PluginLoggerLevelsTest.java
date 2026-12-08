package sh.pcx.packmerger;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * PackMerger's warnings and errors are warnings and errors in the server log. They used to be
 * written to the console sender as INFO lines with a coloured "[ERROR]" tag, so the server log,
 * log filters and the e2e error watcher never saw an error from PackMerger.
 */
class PluginLoggerLevelsTest extends PluginTestSupport {

    private final List<LogRecord> records = new ArrayList<>();
    private final Handler handler = new Handler() {
        @Override
        public void publish(LogRecord record) {
            records.add(record);
        }

        @Override
        public void flush() {
        }

        @Override
        public void close() {
        }
    };

    @BeforeEach
    void listen() {
        plugin.getLogger().addHandler(handler);
    }

    @AfterEach
    void stopListening() {
        plugin.getLogger().removeHandler(handler);
    }

    private PluginLogger logger() {
        return plugin.bootstrap().getPluginLogger();
    }

    @Test
    void warningsAreLoggedAtWarning() {
        logger().warning("a test warning");
        RuntimeException cause = new RuntimeException("cause");
        logger().warning("a test warning with a cause", cause);

        assertEquals(2, records.size(), "records: " + records);
        assertEquals(Level.WARNING, records.get(0).getLevel());
        assertEquals("a test warning", records.get(0).getMessage());
        assertEquals(Level.WARNING, records.get(1).getLevel());
        assertEquals("a test warning with a cause", records.get(1).getMessage());
        assertSame(cause, records.get(1).getThrown());
    }

    @Test
    void errorsAreLoggedAtSevereWithTheirStackTraceInOneRecord() {
        logger().error("a test error");
        IllegalStateException cause = new IllegalStateException("cause");
        logger().error("a test error with a cause", cause);

        assertEquals(2, records.size(), "records: " + records);
        assertEquals(Level.SEVERE, records.get(0).getLevel());
        assertEquals("a test error", records.get(0).getMessage());
        assertEquals(Level.SEVERE, records.get(1).getLevel());
        assertEquals("a test error with a cause", records.get(1).getMessage());
        assertSame(cause, records.get(1).getThrown());
    }

    @Test
    void infoStaysOnTheColouredConsoleAndLogLevelErrorKeepsOnlyErrors() {
        consoleLines();
        logger().info("a test info line");
        assertTrue(records.isEmpty(), "records: " + records);
        assertTrue(consoleLines().stream().anyMatch(line -> line.contains("[INFO] a test info line")));

        logger().setLevel("error");
        logger().warning("a hidden warning");
        logger().error("a shown error");
        assertEquals(1, records.size(), "records: " + records);
        assertEquals("a shown error", records.get(0).getMessage());
    }
}
