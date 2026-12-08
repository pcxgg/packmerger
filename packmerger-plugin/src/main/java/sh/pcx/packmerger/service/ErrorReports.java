package sh.pcx.packmerger.service;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;
import sh.pcx.packmerger.pcxapi.ErrorReport;
import sh.pcx.packmerger.pcxapi.Secrets;

/**
 * The two halves of {@code /pm report}: remembering the plugin's last error, and holding a
 * prepared report until the admin who asked for it confirms. Nothing is sent from here and
 * nothing is sent automatically; the report is written to {@value #PREVIEW_FILE} so the admin can
 * read every byte that will go out, and only {@link #take} hands it to the command that sends it.
 * Any thread.
 */
public final class ErrorReports {

    /** The prepared report as plain text, in the data folder. */
    public static final String PREVIEW_FILE = "report-preview.txt";
    /** How long a prepared report waits for its confirm. */
    public static final long CONFIRM_MS = 5 * 60 * 1000L;

    /** Facts about the server that go into a report. */
    public record Environment(String plugin, String pluginVersion, String platform, String minecraftVersion,
                              String javaVersion) {
    }

    private record Pending(ErrorReport report, long expires) {
    }

    private final Path dataFolder;
    private final LongSupplier clock;
    private final Map<String, Pending> pending = new ConcurrentHashMap<>();
    private volatile String lastError = "";

    public ErrorReports(Path dataFolder, LongSupplier clock) {
        this.dataFolder = dataFolder;
        this.clock = clock;
    }

    /**
     * Remembers an error the plugin logged, when it is worth a report: any error, or a warning
     * that comes with an exception. {@link sh.pcx.packmerger.PluginLogger} calls this. Any thread.
     *
     * @param severe   an error rather than a warning
     * @param message  the logged line
     * @param thrown   its exception, may be null
     */
    public void remember(boolean severe, String message, Throwable thrown) {
        if (!severe && thrown == null) {
            return;
        }
        StringWriter out = new StringWriter();
        out.append(Instant.ofEpochMilli(clock.getAsLong()).toString()).append(' ')
                .append(severe ? "SEVERE" : "WARNING").append(": ")
                .append(message == null ? "" : message).append('\n');
        if (thrown != null) {
            thrown.printStackTrace(new PrintWriter(out));
        }
        lastError = out.toString();
    }

    /** The last error the plugin logged, with its stack trace; empty when there was none. */
    public String lastError() {
        return lastError;
    }

    /**
     * Builds a report for {@code requester} (a player's UUID or "console"), writes it to
     * {@value #PREVIEW_FILE} and keeps it for {@link #CONFIRM_MS}. Blocking file work.
     *
     * @param configText the config.yml as it is on disk; it is stripped here
     */
    public ErrorReport prepare(String requester, Environment environment, String configText, String notes)
            throws IOException {
        ErrorReport report = new ErrorReport(environment.plugin(), environment.pluginVersion(),
                environment.platform(), environment.minecraftVersion(), environment.javaVersion(), lastError(),
                Secrets.strip(configText), notes == null ? "" : notes.strip());
        Files.createDirectories(dataFolder);
        Files.writeString(dataFolder.resolve(PREVIEW_FILE), report.preview(), StandardCharsets.UTF_8);
        pending.put(requester, new Pending(report, clock.getAsLong() + CONFIRM_MS));
        return report;
    }

    /** The report {@code requester} prepared, if it has not expired; it is removed either way. */
    public Optional<ErrorReport> take(String requester) {
        Pending waiting = pending.remove(requester);
        if (waiting == null || clock.getAsLong() > waiting.expires()) {
            return Optional.empty();
        }
        return Optional.of(waiting.report());
    }
}
