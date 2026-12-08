package sh.pcx.packmerger.pcxapi;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** The PCX service client against a local HTTP server standing in for api.pcx.sh. */
class ServiceClientTest {

    private HttpServer server;
    private final AtomicInteger status = new AtomicInteger(200);
    private final AtomicReference<String> body = new AtomicReference<>(PluginInfoTest.EXAMPLE);
    private final AtomicReference<Map<String, String>> headers = new AtomicReference<>(Map.of());
    private final List<String> requests = new CopyOnWriteArrayList<>();
    private final List<String> requestBodies = new CopyOnWriteArrayList<>();
    private final List<String> ifNoneMatch = new CopyOnWriteArrayList<>();
    private ServiceClient client;

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this::answer);
        server.start();
        client = new ServiceClient(PluginLog.NONE, base(), "1.1.1");
    }

    @AfterEach
    void stop() {
        client.close();
        server.stop(0);
    }

    private String base() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    private void answer(HttpExchange exchange) throws IOException {
        requests.add(exchange.getRequestMethod() + " " + exchange.getRequestURI() + " "
                + exchange.getRequestHeaders().getFirst("User-Agent"));
        requestBodies.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
        String etag = exchange.getRequestHeaders().getFirst("If-None-Match");
        if (etag != null) {
            ifNoneMatch.add(etag);
        }
        headers.get().forEach((name, value) -> exchange.getResponseHeaders().add(name, value));
        if ("\"v1\"".equals(etag)) {
            exchange.sendResponseHeaders(304, -1);
            exchange.close();
            return;
        }
        byte[] bytes = body.get().getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(status.get(), bytes.length == 0 ? -1 : bytes.length);
        if (bytes.length > 0) {
            exchange.getResponseBody().write(bytes);
        }
        exchange.close();
    }

    private static <T> T await(CompletableFuture<T> future) throws Exception {
        return future.get(10, TimeUnit.SECONDS);
    }

    private static ServiceException failure(CompletableFuture<?> future) throws Exception {
        try {
            future.get(10, TimeUnit.SECONDS);
        } catch (ExecutionException e) {
            return assertInstanceOf(ServiceException.class, e.getCause());
        }
        throw new AssertionError("expected a failure");
    }

    @Test
    void theRecordIsOneAnonymousGetAndIsRemembered() throws Exception {
        PluginInfo info = await(client.fetch()).orElseThrow();
        assertEquals("1.2.0", info.latest());
        assertEquals(Optional.of(info), client.info());
        assertEquals(List.of("GET /v1/plugins/packmerger PackMerger/1.1.1"), requests);
        assertEquals("", requestBodies.get(0), "a GET sends nothing about the server");
    }

    @Test
    void anUnchangedRecordIsAskedForWithItsEtagAndKept() throws Exception {
        headers.set(Map.of("ETag", "\"v1\""));
        PluginInfo first = await(client.fetch()).orElseThrow();
        PluginInfo second = await(client.fetch()).orElseThrow();
        assertEquals(first, second);
        assertEquals(List.of("\"v1\""), ifNoneMatch);
    }

    @Test
    void everyFailureIsAnEmptyResultAndKeepsTheLastAnswer() throws Exception {
        await(client.fetch()).orElseThrow();
        for (int code : new int[] {404, 503, 500, 400}) {
            status.set(code);
            body.set("{\"error\":{\"code\":\"x\",\"message\":\"y\",\"requestId\":\"req_1\"}}");
            assertTrue(await(client.fetch()).isEmpty(), "HTTP " + code);
        }
        status.set(200);
        body.set("<html>not json</html>");
        assertTrue(await(client.fetch()).isEmpty());
        body.set("{\"name\": \"X\"}");
        assertTrue(await(client.fetch()).isEmpty(), "no latest");
        assertEquals("1.2.0", client.info().orElseThrow().latest(), "the last good answer stays");
    }

    @Test
    void anUnreachableServiceIsAnEmptyResultNotAnError() throws Exception {
        try (ServiceClient offline = new ServiceClient(PluginLog.NONE, "http://127.0.0.1:1", "1.0.0")) {
            assertTrue(await(offline.fetch()).isEmpty());
            assertTrue(offline.info().isEmpty());
        }
    }

    @Test
    void anUnreachableServiceIsOneDebugLineThatDoesNotLookLikeAFault() throws Exception {
        List<String> lines = new CopyOnWriteArrayList<>();
        PluginLog log = new PluginLog() {
            @Override
            public void info(String message) {
                lines.add("INFO " + message);
            }

            @Override
            public void warn(String message) {
                lines.add("WARN " + message);
            }

            @Override
            public void debug(String message) {
                lines.add("DEBUG " + message);
            }
        };
        try (ServiceClient offline = new ServiceClient(log, "http://127.0.0.1:1", "1.0.0")) {
            assertTrue(await(offline.fetch()).isEmpty());
        }
        assertEquals(1, lines.size(), lines.toString());
        assertTrue(lines.get(0).startsWith("DEBUG PCX service unreachable"), lines.toString());
        assertTrue(!lines.get(0).contains("Exception"), "the e2e console checks look for Exception: " + lines);
    }

    @Test
    void aTranslationIsCheckedAgainstItsSha256() throws Exception {
        String yaml = "no-permission: \"<red>Keine Berechtigung.\"\n";
        body.set(yaml);
        headers.set(Map.of("X-Pcx-Sha256", ServiceClient.sha256(yaml.getBytes(StandardCharsets.UTF_8)),
                "X-Pcx-Plugin-Version", "1.1.0"));
        ServiceClient.Translation translation = await(client.translation("DE"));
        assertEquals("de", translation.code());
        assertEquals(yaml, translation.text());
        assertEquals("1.1.0", translation.pluginVersion());
        assertTrue(requests.get(0).startsWith("GET /v1/plugins/packmerger/translations/de "));
    }

    @Test
    void aTranslationThatDoesNotMatchItsChecksumIsRefused() throws Exception {
        body.set("no-permission: \"tampered\"\n");
        headers.set(Map.of("X-Pcx-Sha256", "0".repeat(64)));
        assertEquals(ServiceException.Kind.BAD_ANSWER, failure(client.translation("de")).kind());
        headers.set(Map.of());
        assertEquals(ServiceException.Kind.BAD_ANSWER, failure(client.translation("de")).kind(), "no checksum");
    }

    @Test
    void aMissingOrOversizedTranslationOrABadCodeIsSaid() throws Exception {
        status.set(404);
        body.set("{}");
        assertEquals(ServiceException.Kind.NOT_FOUND, failure(client.translation("xx")).kind());

        status.set(200);
        String big = "a: \"" + "x".repeat(ServiceClient.MAX_TRANSLATION_BYTES) + "\"\n";
        body.set(big);
        headers.set(Map.of("X-Pcx-Sha256", ServiceClient.sha256(big.getBytes(StandardCharsets.UTF_8))));
        assertEquals(ServiceException.Kind.BAD_ANSWER, failure(client.translation("de")).kind());

        int asked = requests.size();
        assertEquals(ServiceException.Kind.INVALID, failure(client.translation("../config")).kind());
        assertEquals(asked, requests.size(), "a malformed code is never sent");
    }

    @Test
    void aConfirmedReportIsPostedAndAnswersItsLink() throws Exception {
        status.set(201);
        body.set("{\"id\":\"abc\",\"url\":\"https://paste.pcx.sh/abc\",\"expires\":\"2027-01-06T12:00:00.000Z\"}");
        ErrorReport report = new ErrorReport("packmerger", "1.1.1", "Paper", "26.3", "21", "boom", "", "");

        ServiceClient.Submitted submitted = await(client.report(report));

        assertEquals("https://paste.pcx.sh/abc", submitted.url());
        assertTrue(requests.get(0).startsWith("POST /v1/reports "));
        assertEquals(report.toJson(), requestBodies.get(0));
    }

    @Test
    void aRateLimitedReportSaysHowLongToWaitAndIsNotRetried() throws Exception {
        status.set(429);
        headers.set(Map.of("Retry-After", "42"));
        body.set("{\"error\":{\"code\":\"rate_limited\"}}");
        ErrorReport report = new ErrorReport("packmerger", "1.1.1", "Paper", "26.3", "21", "boom", "", "");

        ServiceException failure = failure(client.report(report));

        assertEquals(ServiceException.Kind.RATE_LIMITED, failure.kind());
        assertEquals(42, failure.retryAfterSeconds());
        assertEquals(1, requests.size());
    }

    @Test
    void aReportToAnUnreachableServiceFailsPlainly() throws Exception {
        try (ServiceClient offline = new ServiceClient(PluginLog.NONE, "http://127.0.0.1:1", "1.0.0")) {
            ServiceException failure = failure(offline.report(new ErrorReport("packmerger", "1", "p", "m", "j", "e", "", "")));
            assertEquals(ServiceException.Kind.UNREACHABLE, failure.kind());
        }
        status.set(500);
        body.set("{}");
        assertEquals(ServiceException.Kind.UNREACHABLE,
                failure(client.report(new ErrorReport("packmerger", "1", "p", "m", "j", "e", "", ""))).kind());
    }

    @Test
    void closingStopsTheClientAndLaterCallsEndQuietly() throws Exception {
        client.close();
        assertTrue(client.client().awaitTermination(Duration.ofSeconds(5)));
        assertTrue(await(client.fetch()).isEmpty());
        assertNull(client.info().orElse(null));
    }
}
