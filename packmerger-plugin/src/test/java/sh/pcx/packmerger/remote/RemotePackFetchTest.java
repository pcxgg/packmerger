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
        // Sends the headers and 10 of 1000 bytes, then nothing until the test ends.
        server.createContext("/stall.zip", ex -> {
            ex.sendResponseHeaders(200, 1000);
            OutputStream out = ex.getResponseBody();
            out.write(bytes(10));
            out.flush();
            try {
                release.await(30, java.util.concurrent.TimeUnit.SECONDS);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
            ex.close();
        });
        // Sends a byte every 50 ms, forever: never idle, never done.
        server.createContext("/trickle.zip", ex -> {
            ex.sendResponseHeaders(200, 0);
            OutputStream out = ex.getResponseBody();
            try {
                while (release.getCount() > 0) {
                    out.write(7);
                    out.flush();
                    Thread.sleep(50);
                }
            } catch (IOException | InterruptedException ignored) {
                // client gave up
            }
            ex.close();
        });
        server.setExecutor(java.util.concurrent.Executors.newCachedThreadPool());
        server.start();
    }

    private final java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);

    @AfterEach
    void stop() {
        release.countDown();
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

    private RemoteSpec pinned(String url, byte[] expected) throws Exception {
        String hex = java.util.HexFormat.of().formatHex(
                java.security.MessageDigest.getInstance("SHA-256").digest(expected));
        return new RemoteSpec("pack", url, "on-startup", RemoteSpec.AuthSpec.NONE, true, hex.toUpperCase());
    }

    @Test
    void pinnedDownloadWithTheRightHashIsCached() throws Exception {
        body.set(bytes(500));
        FetchResult r = manager(0).fetchInto(pinned(url(), bytes(500)), dir.toFile());
        assertEquals(FetchResult.Status.FETCHED, r.status());
        assertEquals(500, Files.size(dir.resolve("pack.zip")));
    }

    @Test
    void pinnedDownloadWithAnotherHashIsDiscarded() throws Exception {
        body.set(bytes(501));
        FetchResult r = manager(0).fetchInto(pinned(url(), bytes(500)), dir.toFile());
        assertEquals(FetchResult.Status.ERROR_NO_CACHE, r.status());
        assertTrue(r.detail().contains("SHA-256 mismatch"), r.detail());
        assertFalse(Files.exists(dir.resolve("pack.zip")));
        assertFalse(Files.exists(dir.resolve("pack.zip.part")));
    }

    @Test
    void pinnedCacheThatMatchesSkipsTheNetwork() throws Exception {
        Files.write(dir.resolve("pack.zip"), bytes(500));
        status.set(500); // would fail if a request were made
        FetchResult r = manager(0).fetchInto(pinned(url(), bytes(500)), dir.toFile());
        assertEquals(FetchResult.Status.NOT_MODIFIED, r.status());
        assertNull(ifNoneMatch.get());
        assertEquals(500, Files.size(dir.resolve("pack.zip")));
    }

    @Test
    void pinnedCacheThatDoesNotMatchIsSetAsideAndRefetchedUnconditionally() throws Exception {
        body.set(bytes(500));
        RemotePackManager m = manager(0);
        assertEquals(FetchResult.Status.FETCHED, m.fetchInto(spec(url()), dir.toFile()).status());
        // The pin now names other content; the origin still serves the old bytes.
        FetchResult r = m.fetchInto(pinned(url(), bytes(400)), dir.toFile());
        assertNull(ifNoneMatch.get(), "no conditional request: the cached copy is not the pinned pack");
        assertEquals(FetchResult.Status.ERROR_NO_CACHE, r.status());
        assertFalse(Files.exists(dir.resolve("pack.zip")), "the unpinned copy is never merged");
        assertEquals(500, Files.size(dir.resolve("pack.zip.unpinned")), "but it is kept, not deleted");
        assertTrue(r.detail().contains("left out of the merge"), r.detail());
    }

    @Test
    void aChangedPinKeepsTheCachedCopyWhenTheDownloadFailsAndRestoresItWhenThePinIsCorrected() throws Exception {
        body.set(bytes(500));
        RemotePackManager m = manager(0);
        assertEquals(FetchResult.Status.FETCHED, m.fetchInto(spec(url()), dir.toFile()).status());

        status.set(503); // origin down while the pin is changed (here: mistyped)
        FetchResult r = m.fetchInto(pinned(url(), bytes(499)), dir.toFile());
        assertEquals(FetchResult.Status.ERROR_NO_CACHE, r.status());
        assertTrue(r.detail().contains("HTTP 503"), r.detail());
        assertTrue(r.detail().contains("does not match the pinned SHA-256"), r.detail());
        assertFalse(Files.exists(dir.resolve("pack.zip")));
        assertTrue(Files.exists(dir.resolve("pack.zip.unpinned")));

        // The pin is corrected to the cached content: used again without a download.
        FetchResult fixed = m.fetchInto(pinned(url(), bytes(500)), dir.toFile());
        assertEquals(FetchResult.Status.NOT_MODIFIED, fixed.status());
        assertEquals(500, Files.size(dir.resolve("pack.zip")));
        assertFalse(Files.exists(dir.resolve("pack.zip.unpinned")));
    }

    @Test
    void aChangedPinReplacesTheCachedCopyOnlyOnceADownloadMatchesIt() throws Exception {
        body.set(bytes(500));
        RemotePackManager m = manager(0);
        m.fetchInto(spec(url()), dir.toFile());
        body.set(bytes(400)); // the origin now serves the newly pinned content
        FetchResult r = m.fetchInto(pinned(url(), bytes(400)), dir.toFile());
        assertEquals(FetchResult.Status.FETCHED, r.status());
        assertEquals(400, Files.size(dir.resolve("pack.zip")));
        assertFalse(Files.exists(dir.resolve("pack.zip.unpinned")), "the set-aside copy goes once replaced");
    }

    @Test
    void removingThePinUsesTheSetAsideCopyAgain() throws Exception {
        body.set(bytes(500));
        RemotePackManager m = manager(0);
        m.fetchInto(spec(url()), dir.toFile());
        status.set(503);
        m.fetchInto(pinned(url(), bytes(499)), dir.toFile());
        FetchResult r = m.fetchInto(spec(url()), dir.toFile());
        assertEquals(FetchResult.Status.ERROR_USING_CACHE, r.status(), "origin still down: the old copy is merged");
        assertEquals(500, Files.size(dir.resolve("pack.zip")));
    }

    @Test
    void sha256PinIsNormalisedAndValidated() {
        String hex = "ab".repeat(32);
        assertEquals(hex, RemoteSpec.normalizeSha256("  sha256:" + hex.toUpperCase() + " "));
        assertNull(RemoteSpec.normalizeSha256(" "));
        assertThrows(IllegalArgumentException.class, () -> RemoteSpec.normalizeSha256("abc"));
        assertThrows(IllegalArgumentException.class, () -> RemoteSpec.normalizeSha256("zz".repeat(32)));
        assertFalse(spec(url()).isPinned());
    }

    @Test
    void sameBytesFromAnOriginWithoutValidatorsIsNotAChange() throws Exception {
        body.set(bytes(300));
        RemotePackManager m = manager(0);
        FetchResult first = m.fetchInto(spec(url()), dir.toFile());
        assertTrue(first.changed());
        assertTrue(RemotePackManager.parseMeta(dir.resolve("pack.meta.json")).get("sha256").matches("[0-9a-f]{64}"));

        FetchResult again = m.fetchInto(spec(url()), dir.toFile());
        assertEquals(FetchResult.Status.FETCHED, again.status());
        assertFalse(again.changed(), "200 with identical bytes");
        assertTrue(again.detail().contains("unchanged"), again.detail());

        body.set(bytes(301));
        assertTrue(m.fetchInto(spec(url()), dir.toFile()).changed());

        status.set(304);
        assertFalse(m.fetchInto(spec(url()), dir.toFile()).changed());
    }

    @Test
    void scheduledTriggerIgnoresTheRefreshPolicy() {
        body.set(bytes(10));
        RemoteSpec manual = new RemoteSpec("pack", url(), "manual", RemoteSpec.AuthSpec.NONE, true);
        RemotePackManager m = manager(0);
        assertEquals(FetchResult.Status.SKIPPED_BY_POLICY,
                m.fetchAll(List.of(manual), RemotePackManager.Trigger.STARTUP).get(0).status());
        // fetchAll writes to the manager's cache dir (dir), same as fetchInto above.
        assertEquals(FetchResult.Status.FETCHED,
                m.fetchAll(List.of(manual), RemotePackManager.Trigger.SCHEDULED).get(0).status());
    }

    @Test
    void onReloadPacksAreFetchedOnStartupAndOnReloadOnStartupPacksOnlyOnStartup() {
        body.set(bytes(10));
        RemoteSpec startup = new RemoteSpec("startup", url(), "on-startup", RemoteSpec.AuthSpec.NONE, true);
        RemoteSpec reload = new RemoteSpec("reload", url(), "on-reload", RemoteSpec.AuthSpec.NONE, true);
        RemotePackManager m = manager(0);

        List<FetchResult> onStartup = m.fetchAll(List.of(startup, reload), RemotePackManager.Trigger.STARTUP);
        assertNotEquals(FetchResult.Status.SKIPPED_BY_POLICY, onStartup.get(0).status());
        assertNotEquals(FetchResult.Status.SKIPPED_BY_POLICY, onStartup.get(1).status());

        List<FetchResult> onReload = m.fetchAll(List.of(startup, reload), RemotePackManager.Trigger.RELOAD);
        assertEquals(FetchResult.Status.SKIPPED_BY_POLICY, onReload.get(0).status());
        assertNotEquals(FetchResult.Status.SKIPPED_BY_POLICY, onReload.get(1).status());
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

    private RemotePackManager manager(RemotePackManager.Timeouts timeouts) {
        RemotePackManager.Log log = new RemotePackManager.Log() {
            @Override public void remote(String m) { logs.add(m); }
            @Override public void warning(String m) { warnings.add(m); }
            @Override public void debug(String m) { logs.add(m); }
        };
        return new RemotePackManager(log, HttpClient.newHttpClient(), dir.toFile(),
                () -> new MergeLimits(0, 0, 0, 0), timeouts);
    }

    private String url(String path) {
        return "http://127.0.0.1:" + server.getAddress().getPort() + path;
    }

    @Test
    void anOriginThatStallsMidBodyIsAbortedAfterTheIdleTimeoutAndTheCacheKept() throws IOException {
        Files.write(dir.resolve("pack.zip"), bytes(10));
        long start = System.nanoTime();
        FetchResult r = manager(new RemotePackManager.Timeouts(java.time.Duration.ofMillis(300),
                java.time.Duration.ofSeconds(20))).fetchInto(spec(url("/stall.zip")), dir.toFile());
        long tookMs = (System.nanoTime() - start) / 1_000_000;
        assertEquals(FetchResult.Status.ERROR_USING_CACHE, r.status());
        assertTrue(r.detail().contains("stalled"), r.detail());
        assertTrue(tookMs < 5_000, "returned after " + tookMs + " ms");
        assertEquals(10, Files.size(dir.resolve("pack.zip")), "cached copy untouched");
        assertFalse(Files.exists(dir.resolve("pack.zip.part")));
    }

    @Test
    void aDownloadThatNeverEndsIsAbortedAtTheOverallDeadline() {
        long start = System.nanoTime();
        FetchResult r = manager(new RemotePackManager.Timeouts(java.time.Duration.ofSeconds(5),
                java.time.Duration.ofSeconds(1))).fetchInto(spec(url("/trickle.zip")), dir.toFile());
        long tookMs = (System.nanoTime() - start) / 1_000_000;
        assertEquals(FetchResult.Status.ERROR_NO_CACHE, r.status());
        assertTrue(r.detail().contains("did not finish within 1 s"), r.detail());
        assertTrue(tookMs < 5_000, "returned after " + tookMs + " ms");
    }

    @Test
    void aStalledFetchEndsSoTheCallersGuardIsReleased() throws Exception {
        // What a reload or scheduled refresh does: hold a guard around fetchAll.
        java.util.concurrent.atomic.AtomicBoolean running = new java.util.concurrent.atomic.AtomicBoolean();
        RemotePackManager m = manager(new RemotePackManager.Timeouts(java.time.Duration.ofMillis(300),
                java.time.Duration.ofSeconds(2)));
        java.util.concurrent.CompletableFuture<Void> work = java.util.concurrent.CompletableFuture.runAsync(() -> {
            running.set(true);
            try {
                m.fetchAll(List.of(spec(url("/stall.zip"))), RemotePackManager.Trigger.MANUAL);
            } finally {
                running.set(false);
            }
        });
        work.get(10, java.util.concurrent.TimeUnit.SECONDS);
        assertFalse(running.get());
    }
}
