package sh.pcx.packmerger.remote;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import sh.pcx.packmerger.merge.MergeLimits;

import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/** Drives {@link RemotePackManager#fetchInto} against a local HTTP server. */
class RemotePackFetchTest {

    @TempDir Path dir;

    private HttpServer server;
    private final AtomicReference<byte[]> body = new AtomicReference<>(new byte[0]);
    private final AtomicInteger status = new AtomicInteger(200);
    private final AtomicReference<Boolean> chunked = new AtomicReference<>(false);
    private final AtomicReference<String> ifNoneMatch = new AtomicReference<>();
    private final List<String> warnings = new ArrayList<>();
    private final List<String> logs = new ArrayList<>();

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/pack.zip", ex -> {
            ifNoneMatch.set(ex.getRequestHeaders().getFirst("If-None-Match"));
            int code = status.get();
            if (code == 304 || code >= 400) {
                ex.sendResponseHeaders(code, -1);
                ex.close();
                return;
            }
            byte[] b = body.get();
            ex.getResponseHeaders().add("ETag", "\"v1\"");
            ex.sendResponseHeaders(code, chunked.get() ? 0 : b.length);
            try (OutputStream out = ex.getResponseBody()) {
                out.write(b);
            }
        });
        server.start();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    private RemotePackManager manager(long capBytes) {
        RemotePackManager.Log log = new RemotePackManager.Log() {
            @Override public void remote(String m) { logs.add(m); }
            @Override public void warning(String m) { warnings.add(m); }
            @Override public void debug(String m) { logs.add(m); }
        };
        MergeLimits limits = new MergeLimits(0, 0, 0, capBytes);
        return new RemotePackManager(log, HttpClient.newHttpClient(), dir.toFile(), () -> limits);
    }

    private RemoteSpec spec(String url) {
        return new RemoteSpec("pack", url, "on-startup", RemoteSpec.AuthSpec.NONE, true);
    }

    private String url() {
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/pack.zip";
    }

    private static byte[] bytes(int n) {
        byte[] b = new byte[n];
        Arrays.fill(b, (byte) 7);
        return b;
    }

    @Test
    void downloadsToCacheFile() throws IOException {
        body.set(bytes(1000));
        FetchResult r = manager(0).fetchInto(spec(url()), dir.toFile());
        assertEquals(FetchResult.Status.FETCHED, r.status());
        assertEquals(1000, Files.size(dir.resolve("pack.zip")));
        assertFalse(Files.exists(dir.resolve("pack.zip.part")));
    }

    @Test
    void declaredSizeOverCapIsRejectedAndCacheKept() throws IOException {
        Files.write(dir.resolve("pack.zip"), bytes(10));
        body.set(bytes(2000));
        FetchResult r = manager(1000).fetchInto(spec(url()), dir.toFile());
        assertEquals(FetchResult.Status.ERROR_USING_CACHE, r.status());
        assertTrue(r.detail().contains("max-remote-download-mb"), r.detail());
        assertEquals(10, Files.size(dir.resolve("pack.zip")), "cached copy untouched");
    }

    @Test
    void streamedSizeOverCapIsAbortedWithoutContentLength() {
        chunked.set(true);
        body.set(bytes(300_000));
        FetchResult r = manager(100_000).fetchInto(spec(url()), dir.toFile());
        assertEquals(FetchResult.Status.ERROR_NO_CACHE, r.status());
        assertFalse(Files.exists(dir.resolve("pack.zip")));
        assertFalse(Files.exists(dir.resolve("pack.zip.part")), "partial download removed");
    }

    @Test
    void notModifiedUsesCache() throws IOException {
        body.set(bytes(100));
        RemotePackManager m = manager(0);
        assertEquals(FetchResult.Status.FETCHED, m.fetchInto(spec(url()), dir.toFile()).status());
        status.set(304);
        assertEquals(FetchResult.Status.NOT_MODIFIED, m.fetchInto(spec(url()), dir.toFile()).status());
        assertEquals("\"v1\"", ifNoneMatch.get());
    }

    @Test
    void deletedCacheFileIsFetchedAgainInsteadOfReportingNotModified() throws IOException {
        body.set(bytes(100));
        RemotePackManager m = manager(0);
        m.fetchInto(spec(url()), dir.toFile());
        Files.delete(dir.resolve("pack.zip"));

        FetchResult r = m.fetchInto(spec(url()), dir.toFile());
        assertNull(ifNoneMatch.get(), "no conditional request without a cached copy");
        assertEquals(FetchResult.Status.FETCHED, r.status());
        assertTrue(Files.isRegularFile(dir.resolve("pack.zip")));
    }

    @Test
    void notModifiedWithoutCacheIsAFailure() {
        status.set(304);
        FetchResult r = manager(0).fetchInto(spec(url()), dir.toFile());
        assertEquals(FetchResult.Status.ERROR_NO_CACHE, r.status());
    }

    @Test
    void errorMessagesDoNotLeakQueryTokens() {
        status.set(403);
        FetchResult r = manager(0).fetchInto(spec(url() + "?token=s3cr3t"), dir.toFile());
        assertEquals(FetchResult.Status.ERROR_NO_CACHE, r.status());
        assertFalse(r.detail().contains("s3cr3t"), r.detail());
        for (String w : warnings) assertFalse(w.contains("s3cr3t"), w);
    }

    @Test
    void redactUrl() {
        assertEquals("https://example.com/p.zip", RemotePackManager.redactUrl("https://example.com/p.zip"));
        assertEquals("https://example.com/p.zip?…", RemotePackManager.redactUrl("https://example.com/p.zip?sig=abc"));
        assertEquals("https://example.com/p.zip", RemotePackManager.redactUrl("https://user:pw@example.com/p.zip"));
        assertEquals("https://example.com/a@b.zip", RemotePackManager.redactUrl("https://example.com/a@b.zip"));
        assertEquals("https://example.com/${PACK}.zip",
                RemotePackManager.redactUrl("https://example.com/${PACK}.zip"));
        assertEquals("https://h", RemotePackManager.redactUrl("https://u@h"));
        assertNull(RemotePackManager.redactUrl(null));
    }

    @Test
    void copyCappedStopsPastTheCap() throws IOException {
        File f = dir.resolve("x").toFile();
        assertEquals(-1, RemotePackManager.copyCapped(new java.io.ByteArrayInputStream(bytes(11)), f.toPath(), 10));
        assertEquals(10, RemotePackManager.copyCapped(new java.io.ByteArrayInputStream(bytes(10)), f.toPath(), 10));
        assertEquals(11, RemotePackManager.copyCapped(new java.io.ByteArrayInputStream(bytes(11)), f.toPath(), 0));
    }
}
