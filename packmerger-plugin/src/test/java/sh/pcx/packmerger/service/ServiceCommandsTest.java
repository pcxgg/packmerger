package sh.pcx.packmerger.service;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import sh.pcx.packmerger.config.ServiceSettings;
import sh.pcx.packmerger.pcxapi.PluginLog;
import sh.pcx.packmerger.pcxapi.ServiceClient;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@code /pm changelog}, {@code language download} and {@code report} against a local HTTP server
 * standing in for api.pcx.sh: every answer an admin can get, each checked against messages_en.yml.
 */
class ServiceCommandsTest {

    @TempDir
    Path folder;

    private static final String RECORD = """
            {"name": "PackMerger", "latest": "1.5.0", "latest_url": "https://example.org/get",
             "announcements": [], "compatibility": {"minecraft": {}}, "unsafe_versions": [],
             "changelog": [{"version": "1.5.0", "date": "2026-12-05", "notes": ["Folia support.", "Faster."]},
                           {"version": "1.4.0", "date": "2026-11-01", "notes": ["First."]}]}
            """;
    private static final String GERMAN = "reload.starting: \"<yellow>PackMerger wird neu geladen...\"\n";

    private HttpServer http;
    private ServiceClient client;
    private final AtomicInteger recordStatus = new AtomicInteger(200);
    private final AtomicInteger reportStatus = new AtomicInteger(201);
    private final AtomicReference<String> germanHash = new AtomicReference<>();
    private final List<String> requests = new CopyOnWriteArrayList<>();
    private final List<String> reportBodies = new CopyOnWriteArrayList<>();
    private final AtomicReference<ServiceSettings> settings = new AtomicReference<>(ServiceSettings.DEFAULTS);
    private final AtomicReference<String> language = new AtomicReference<>("en");
    private ErrorReports reports;
    private ServiceCommands commands;
    private YamlConfiguration messages;

    @BeforeEach
    void start() throws Exception {
        http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        http.createContext("/", this::answer);
        http.start();
        germanHash.set(ServiceClient.sha256(GERMAN.getBytes(StandardCharsets.UTF_8)));
        client = new ServiceClient(PluginLog.NONE, "http://127.0.0.1:" + http.getAddress().getPort(), "1.4.0");
        reports = new ErrorReports(folder, System::currentTimeMillis);
        commands = commandsFor(client);
        messages = ServiceMessagesTest.messages();
        Files.writeString(folder.resolve("config.yml"), """
                config-version: 12
                upload:
                  provider: "s3"
                  s3:
                    endpoint: "https://s3.example.org"
                    secret-key: "hunter2"
                    bucket: "packs"
                """);
    }

    private ServiceCommands commandsFor(ServiceClient service) {
        return new ServiceCommands(() -> service, settings::get, language::get, folder, reports,
                () -> new ErrorReports.Environment("packmerger", "1.4.0", "Paper test", "26.3", "21.0.5"),
                Runnable::run);
    }

    @AfterEach
    void stop() {
        client.close();
        http.stop(0);
    }

    private void answer(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();
        requests.add(exchange.getRequestMethod() + " " + path);
        byte[] body;
        int status;
        if (path.equals("/v1/plugins/packmerger")) {
            body = RECORD.getBytes(StandardCharsets.UTF_8);
            status = recordStatus.get();
        } else if (path.equals("/v1/plugins/packmerger/translations/de")) {
            body = GERMAN.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("X-Pcx-Sha256", germanHash.get());
            status = 200;
        } else if (path.equals("/v1/reports") && exchange.getRequestMethod().equals("POST")) {
            reportBodies.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            status = reportStatus.get();
            if (status == 429) {
                exchange.getResponseHeaders().add("Retry-After", "42");
            }
            body = (status == 201 ? "{\"id\":\"abc\",\"url\":\"https://paste.pcx.sh/abc\",\"expires\":\"x\"}"
                    : "{\"error\":{\"code\":\"x\"}}").getBytes(StandardCharsets.UTF_8);
        } else {
            body = "{\"error\":{\"code\":\"not_found\"}}".getBytes(StandardCharsets.UTF_8);
            status = 404;
        }
        exchange.sendResponseHeaders(status, body.length);
        exchange.getResponseBody().write(body);
        exchange.close();
    }

    /** What an admin was sent, as "key k=v k=v"; each line checked against messages_en.yml. */
    private final class Replies implements ServiceCommands.Reply {

        final List<String> lines = new CopyOnWriteArrayList<>();

        @Override
        public void send(String key, String... placeholders) {
            String template = messages.getString(key);
            assertNotNull(template, "messages_en.yml has no " + key);
            List<String> given = new ArrayList<>();
            StringBuilder line = new StringBuilder(key);
            for (int i = 0; i + 1 < placeholders.length; i += 2) {
                given.add(placeholders[i]);
                line.append(' ').append(placeholders[i]).append('=').append(placeholders[i + 1]);
            }
            assertTrue(given.containsAll(ServiceMessagesTest.placeholders(template)),
                    key + " uses a placeholder it is not given: " + Arrays.toString(placeholders));
            lines.add(line.toString());
        }

        /** Waits for the reply that starts with {@code prefix}. */
        String await(String prefix) throws InterruptedException {
            for (int i = 0; i < 200; i++) {
                for (String line : lines) {
                    if (line.startsWith(prefix)) {
                        return line;
                    }
                }
                Thread.sleep(25);
            }
            throw new AssertionError("no '" + prefix + "' in " + lines);
        }
    }

    @Test
    void theChangelogIsAskedForWhenThereIsNoAnswerYetAndThenReadFromIt() throws Exception {
        Replies first = new Replies();
        commands.changelog(first, "1.4.0");
        first.await("changelog-note note=First.");
        assertEquals(List.of("changelog-header version=1.4.0", "changelog-release version=1.5.0 date=2026-12-05",
                "changelog-note note=Folia support.", "changelog-note note=Faster.",
                "changelog-release version=1.4.0 date=2026-11-01", "changelog-note note=First."), first.lines);

        Replies second = new Replies();
        commands.changelog(second, "1.4.0");
        assertEquals(first.lines, second.lines, "answered from the last record at once");
        assertEquals(1, requests.size());
    }

    @Test
    void anUnreachableServiceIsSaidPlainly() throws Exception {
        recordStatus.set(503);
        Replies replies = new Replies();
        commands.changelog(replies, "1.4.0");
        assertEquals("service-unreachable error=no answer", replies.await("service-unreachable"));

        try (ServiceClient offline = new ServiceClient(PluginLog.NONE, "http://127.0.0.1:1", "1.4.0")) {
            Replies offlineReplies = new Replies();
            commandsFor(offline).languageDownload(offlineReplies, "de");
            assertTrue(offlineReplies.await("language-failed").contains("cannot be reached"), offlineReplies.lines.toString());
        }
    }

    @Test
    void aTranslationIsSavedAndTheAdminToldHowToUseIt() throws Exception {
        Replies replies = new Replies();
        commands.languageDownload(replies, "DE");
        assertEquals("language-saved file=messages_de.yml code=de", replies.await("language-saved"));
        assertTrue(Files.readString(folder.resolve("messages_de.yml")).endsWith(GERMAN));

        language.set("de");
        Replies again = new Replies();
        commands.languageDownload(again, "de");
        assertEquals("language-unchanged file=messages_de.yml", again.await("language-unchanged"));

        Files.writeString(folder.resolve("messages_de.yml"), "reload.starting: \"mein Text\"\n");
        Replies edited = new Replies();
        commands.languageDownload(edited, "de");
        edited.await("language-backup");
        assertTrue(edited.lines.contains("language-saved-current file=messages_de.yml code=de"), edited.lines.toString());
    }

    @Test
    void aBadMissingOrTamperedTranslationIsRefusedAndNothingIsWritten() throws Exception {
        Replies english = new Replies();
        commands.languageDownload(english, "en");
        assertEquals(List.of("language-english"), english.lines);

        Replies bad = new Replies();
        commands.languageDownload(bad, "../config");
        assertTrue(bad.lines.get(0).startsWith("language-failed code=../config"), bad.lines.toString());

        Replies missing = new Replies();
        commands.languageDownload(missing, "xx");
        assertTrue(missing.await("language-failed").contains("no 'xx' translation"), missing.lines.toString());

        germanHash.set("0".repeat(64));
        Replies tampered = new Replies();
        commands.languageDownload(tampered, "de");
        assertTrue(tampered.await("language-failed").contains("checksum"), tampered.lines.toString());
        assertFalse(Files.exists(folder.resolve("messages_de.yml")));
        assertTrue(requests.stream().noneMatch(r -> r.contains("..")), "a malformed code is never sent");
    }

    @Test
    void aReportIsShownFirstAndOnlySentOnConfirmWithSecretsStripped() throws Exception {
        reports.remember(true, "Upload failed", new IllegalStateException("bucket gone"));
        Replies prepared = new Replies();
        commands.report(prepared, "console", "after /pm reload");
        prepared.await("report-confirm");
        assertTrue(prepared.lines.contains("report-error error=" + reports.lastError().lines().findFirst().orElseThrow()
                + " lines=" + reports.lastError().lines().count()), prepared.lines.toString());
        assertTrue(prepared.lines.contains("report-notes notes=after /pm reload"));
        assertTrue(requests.isEmpty(), "nothing is sent before the confirm");
        String preview = Files.readString(folder.resolve(ErrorReports.PREVIEW_FILE));
        assertFalse(preview.contains("hunter2") || preview.contains("s3.example.org"), preview);

        Replies confirmed = new Replies();
        commands.confirm(confirmed, "console");
        assertEquals("report-sent url=https://paste.pcx.sh/abc", confirmed.await("report-sent"));
        assertEquals(1, reportBodies.size());
        assertFalse(reportBodies.get(0).contains("hunter2"));
        assertTrue(reportBodies.get(0).contains("bucket gone"));

        Replies twice = new Replies();
        commands.confirm(twice, "console");
        assertEquals(List.of("report-nothing-pending"), twice.lines);
    }

    @Test
    void aReportFromSomeoneElseOrRefusedByTheServiceIsSaid() throws Exception {
        commands.report(new Replies(), "console", "");
        Replies other = new Replies();
        commands.confirm(other, "a-player");
        assertEquals(List.of("report-nothing-pending"), other.lines);

        reportStatus.set(429);
        Replies limited = new Replies();
        commands.report(new Replies(), "console", "");
        commands.confirm(limited, "console");
        assertEquals("report-rate-limited seconds=42", limited.await("report-rate-limited"));

        reportStatus.set(500);
        Replies failed = new Replies();
        commands.report(new Replies(), "console", "");
        commands.confirm(failed, "console");
        assertTrue(failed.await("report-failed").contains("HTTP 500"), failed.lines.toString());
        assertEquals(2, reportBodies.size(), "never retried");
    }

    @Test
    void eachCommandSaysWhichSwitchIsOffAndAsksNothing() throws Exception {
        settings.set(new ServiceSettings(true, true, true, true, false, false, false));
        Replies replies = new Replies();
        commands.changelog(replies, "1.4.0");
        commands.languageDownload(replies, "de");
        commands.report(replies, "console", "");
        commands.confirm(replies, "console");
        assertEquals(List.of("service-off setting=service.changelog", "service-off setting=service.languages",
                "service-off setting=service.reports", "service-off setting=service.reports"), replies.lines);

        settings.set(new ServiceSettings(false, true, true, true, true, true, true));
        Replies master = new Replies();
        commands.changelog(master, "1.4.0");
        assertEquals(List.of("service-off setting=service.enabled"), master.lines);
        assertTrue(requests.isEmpty());
    }
}
