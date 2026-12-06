package sh.pcx.packmerger.upload;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;

import static org.junit.jupiter.api.Assertions.*;

/** A real JDK HttpServer with one pool thread, so a stuck request would block everyone else. */
class HeaderTimeoutExecutorTest {

    private HttpServer server;
    private ExecutorService pool;
    private ScheduledExecutorService watchdog;
    private HeaderTimeoutExecutor limit;

    @BeforeEach
    void start() throws IOException {
        pool = Executors.newFixedThreadPool(1);
        watchdog = Executors.newSingleThreadScheduledExecutor();
        limit = new HeaderTimeoutExecutor(pool, Duration.ofMillis(300), watchdog);
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", ex -> {
            if (ex.getRequestURI().getPath().equals("/slow")) {
                try {
                    Thread.sleep(800); // a handler may take longer than the header limit
                } catch (InterruptedException e) {
                    ex.sendResponseHeaders(500, -1);
                    ex.close();
                    return;
                }
            }
            byte[] ok = "ok".getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(200, ok.length);
            try (OutputStream out = ex.getResponseBody()) {
                out.write(ok);
            }
        }).getFilters().add(limit.filter());
        server.setExecutor(limit);
        server.start();
    }

    @AfterEach
    void stop() {
        server.stop(0);
        pool.shutdownNow();
        watchdog.shutdownNow();
    }

    private String get(String path) throws Exception {
        HttpResponse<String> r = HttpClient.newHttpClient().send(HttpRequest.newBuilder(
                URI.create("http://127.0.0.1:" + server.getAddress().getPort() + path))
                .timeout(Duration.ofSeconds(5)).build(), HttpResponse.BodyHandlers.ofString());
        return r.statusCode() + " " + r.body();
    }

    @Test
    void aClientStallingInItsHeadersIsDisconnectedAndThePoolThreadFreed() throws Exception {
        try (Socket slow = new Socket("127.0.0.1", server.getAddress().getPort())) {
            slow.setSoTimeout(5000);
            OutputStream out = slow.getOutputStream();
            out.write("GET / HTTP/1.1\r\nHost: x\r\n".getBytes(StandardCharsets.US_ASCII)); // headers never end
            out.flush();
            long start = System.nanoTime();
            InputStream in = slow.getInputStream();
            int read;
            try {
                read = in.read();
            } catch (SocketException reset) {
                read = -1;
            }
            long tookMs = (System.nanoTime() - start) / 1_000_000;
            assertEquals(-1, read, "the server closes the connection");
            assertTrue(tookMs < 4000, "closed after " + tookMs + " ms");
        }
        // The only pool thread is free again.
        assertEquals("200 ok", get("/"));
    }

    @Test
    void aSlowHandlerIsNotCutOffByTheHeaderLimit() throws Exception {
        assertEquals("200 ok", get("/slow"));
        assertEquals("200 ok", get("/"));
    }
}
