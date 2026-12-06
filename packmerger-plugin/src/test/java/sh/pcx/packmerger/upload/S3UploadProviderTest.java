package sh.pcx.packmerger.upload;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import sh.pcx.packmerger.config.ConfigManager;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Runs against an in-memory {@link S3Backend}. The test classpath has no MinIO SDK, so
 * these tests also show that the provider loads and works without it.
 */
class S3UploadProviderTest {

    @TempDir
    Path dir;

    /** In-memory bucket: key -> uploader instance id ("" for objects without one). */
    static class FakeBackend implements S3Backend {
        final Map<String, String> objects = new LinkedHashMap<>();
        final List<String> uploads = new ArrayList<>();
        final List<String> removed = new ArrayList<>();
        int signatures;

        @Override
        public synchronized void upload(File file, String key, String cacheControl, String acl, String instanceId) {
            uploads.add(key);
            objects.put(key, instanceId);
        }

        @Override
        public synchronized String presignGet(String key, int hours) {
            return "https://s3.example/bucket/" + key + "?X-Amz-Expires=" + (hours * 3600) + "&sig=" + (++signatures);
        }

        @Override
        public synchronized String uploaderOf(String key) {
            return objects.get(key);
        }

        @Override
        public synchronized void remove(String key) {
            removed.add(key);
            objects.remove(key);
        }
    }

    static ConfigManager.S3Config cfg(String acl, String strategy, int presignHours, int keep) {
        return new ConfigManager.S3Config("https://s3.example", "us-east-1", "bucket", "k", "s",
                "", "", acl, "public, max-age=60", strategy, presignHours, keep);
    }

    private final AtomicReference<String> published = new AtomicReference<>();
    private final List<String> warnings = new ArrayList<>();

    private S3UploadProvider provider(ConfigManager.S3Config cfg, S3Ledger ledger, S3UploadProvider.BackendFactory f) {
        return new S3UploadProvider(cfg, "lobby", f, ledger, this::live, m -> {}, warnings::add, m -> {});
    }

    /** What the bootstrap hands the provider: the published URL plus any variant URLs. */
    private final List<String> variantUrls = new ArrayList<>();

    private List<String> live() {
        List<String> urls = new ArrayList<>(variantUrls);
        if (published.get() != null) urls.add(published.get());
        return urls;
    }

    private File pack() throws IOException {
        Path p = dir.resolve("pack.zip");
        if (!Files.exists(p)) Files.write(p, new byte[] {1, 2, 3});
        return p.toFile();
    }

    private static String sha(int n) {
        return String.format("%040x", n);
    }

    @Test
    void rejectsMissingSettingsWithoutTouchingTheSdk() {
        AtomicInteger created = new AtomicInteger();
        ConfigManager.S3Config noBucket = new ConfigManager.S3Config("https://s3.example", "r", "", "k", "s",
                "", "", "public-read", "", "content-addressed", 24, 5);
        assertThrows(IllegalStateException.class, () -> provider(noBucket, S3Ledger.load(dir.resolve("l.json")),
                () -> { created.incrementAndGet(); return new FakeBackend(); }));
        assertEquals(0, created.get());
    }

    @Test
    void backendIsCreatedLazilyAndAFailureIsRetriedByTheNextUpload() throws Exception {
        AtomicInteger attempts = new AtomicInteger();
        FakeBackend backend = new FakeBackend();
        S3UploadProvider p = provider(cfg("public-read", "content-addressed", 24, 0),
                S3Ledger.load(dir.resolve("l.json")), () -> {
                    if (attempts.incrementAndGet() == 1) throw new IOException("could not download minio-8.jar");
                    return backend;
                });
        assertEquals(0, attempts.get(), "constructing the provider must not load the SDK");

        p.prepare(); // fails: logged, not thrown
        assertEquals(1, warnings.size());
        assertTrue(warnings.get(0).contains("could not download minio-8.jar"), warnings.get(0));

        String url = p.upload(pack(), sha(1));
        assertEquals("https://s3.example/bucket/" + sha(1) + ".zip", url);
        assertEquals(2, attempts.get());
        p.upload(pack(), sha(2));
        assertEquals(2, attempts.get(), "the backend is created once");
    }

    @Test
    void factoryFailureFailsOnlyTheUploadWithTheReason() throws Exception {
        S3UploadProvider p = provider(cfg("public-read", "content-addressed", 24, 0),
                S3Ledger.load(dir.resolve("l.json")), () -> { throw new IOException("no route to Maven Central"); });
        Exception e = assertThrows(IllegalStateException.class, () -> p.upload(pack(), sha(1)));
        assertTrue(e.getMessage().contains("no route to Maven Central"), e.getMessage());
    }

    @Test
    void retentionDeletesOnlyThisInstancesOlderUploads() throws Exception {
        FakeBackend bucket = new FakeBackend();
        bucket.objects.put("other-server.zip", "another-instance");
        bucket.objects.put("unrelated.zip", "");
        S3Ledger ledger = S3Ledger.load(dir.resolve("l.json"));
        S3UploadProvider p = provider(cfg("public-read", "content-addressed", 24, 2), ledger, () -> bucket);

        for (int i = 1; i <= 4; i++) {
            p.upload(pack(), sha(i));
            Thread.sleep(2); // distinct upload times
        }
        assertEquals(List.of(sha(1) + ".zip", sha(2) + ".zip"), bucket.removed);
        assertTrue(bucket.objects.containsKey("other-server.zip"));
        assertTrue(bucket.objects.containsKey("unrelated.zip"));
        assertTrue(bucket.objects.containsKey(sha(3) + ".zip"));
        assertTrue(bucket.objects.containsKey(sha(4) + ".zip"));
        assertEquals(2, ledger.entries("https://s3.example|bucket").size());
        assertTrue(Files.isRegularFile(dir.resolve("l.json")), "the ledger is saved");
    }

    @Test
    void retentionNeverDeletesThePublishedObject() throws Exception {
        FakeBackend bucket = new FakeBackend();
        S3UploadProvider p = provider(cfg("private", "content-addressed", 24, 1),
                S3Ledger.load(dir.resolve("l.json")), () -> bucket);
        published.set(p.upload(pack(), sha(1)));   // live, presigned
        Thread.sleep(2);
        p.upload(pack(), sha(2));                  // not published (e.g. failed validation later)
        Thread.sleep(2);
        p.upload(pack(), sha(3));
        assertFalse(bucket.removed.contains(sha(1) + ".zip"), "the published object survives");
        assertTrue(bucket.removed.contains(sha(2) + ".zip"));
    }

    @Test
    void retentionNeverDeletesAPublishedVariant() throws Exception {
        FakeBackend bucket = new FakeBackend();
        S3UploadProvider p = provider(cfg("private", "content-addressed", 24, 1),
                S3Ledger.load(dir.resolve("l.json")), () -> bucket);
        published.set(p.upload(pack(), sha(1)));
        Thread.sleep(2);
        variantUrls.add(p.uploadVariant(pack(), sha(2), "legacy"));
        Thread.sleep(2);
        p.upload(pack(), sha(3));
        Thread.sleep(2);
        p.upload(pack(), sha(4));
        assertFalse(bucket.removed.contains(sha(1) + ".zip"), "the published pack survives");
        assertFalse(bucket.removed.contains(sha(2) + ".zip"), "the published variant survives");
        assertTrue(bucket.removed.contains(sha(3) + ".zip"));
    }

    @Test
    void stableStrategyGivesEachVariantAKeyOfItsOwn() throws Exception {
        FakeBackend bucket = new FakeBackend();
        S3UploadProvider p = provider(cfg("public-read", "stable", 24, 1), S3Ledger.load(dir.resolve("l.json")),
                () -> bucket);
        assertEquals("https://s3.example/bucket/lobby-merged-pack.zip", p.upload(pack(), sha(1)));
        assertEquals("https://s3.example/bucket/lobby-merged-pack-legacy.zip",
                p.uploadVariant(pack(), sha(2), "legacy"));
        assertEquals("https://s3.example/bucket/" + sha(3) + ".zip",
                provider(cfg("public-read", "content-addressed", 24, 0), S3Ledger.load(dir.resolve("m.json")),
                        () -> bucket).uploadVariant(pack(), sha(3), "legacy"), "content-addressed as usual");
    }

    @Test
    void reSignsEachPublishedUrlOfAPackAndItsVariants() throws Exception {
        FakeBackend bucket = new FakeBackend();
        S3UploadProvider p = provider(cfg("private", "content-addressed", 24, 0),
                S3Ledger.load(dir.resolve("l.json")), () -> bucket);
        String main = p.upload(pack(), sha(1));
        String variant = p.uploadVariant(pack(), sha(2), "legacy");
        Instant later = Instant.now().plus(Duration.ofHours(13));
        String mainRefreshed = p.refreshIfDue(main, later);
        String variantRefreshed = p.refreshIfDue(variant, later);
        assertTrue(S3UploadProvider.urlPointsAt(mainRefreshed, sha(1) + ".zip"),
                "the pack is re-signed although a variant was uploaded after it");
        assertTrue(S3UploadProvider.urlPointsAt(variantRefreshed, sha(2) + ".zip"));
        assertEquals(2, bucket.uploads.size());
    }

    @Test
    void retentionLeavesAKeyAnotherInstanceUploadedAgain() throws Exception {
        FakeBackend bucket = new FakeBackend();
        S3Ledger ledger = S3Ledger.load(dir.resolve("l.json"));
        S3UploadProvider p = provider(cfg("public-read", "content-addressed", 24, 1), ledger, () -> bucket);
        p.upload(pack(), sha(1));
        bucket.objects.put(sha(1) + ".zip", "another-instance"); // same content, re-uploaded elsewhere
        Thread.sleep(2);
        p.upload(pack(), sha(2));
        assertTrue(bucket.removed.isEmpty());
        assertTrue(bucket.objects.containsKey(sha(1) + ".zip"));
        assertEquals(List.of(sha(2) + ".zip"),
                ledger.entries("https://s3.example|bucket").stream().map(S3Ledger.Entry::key).toList(),
                "the key is no longer this instance's to delete");
    }

    @Test
    void sameContentOwnedByAnotherServerGetsAKeyOfItsOwn() throws Exception {
        FakeBackend bucket = new FakeBackend();
        bucket.objects.put(sha(1) + ".zip", "another-instance");
        S3Ledger ledger = S3Ledger.load(dir.resolve("l.json"));
        S3UploadProvider p = provider(cfg("public-read", "content-addressed", 24, 1), ledger, () -> bucket);

        String url = p.upload(pack(), sha(1));
        String own = p.instanceKey(sha(1));
        assertNotEquals(sha(1) + ".zip", own);
        assertTrue(own.startsWith(sha(1) + "-") && own.endsWith(".zip"), own);
        assertEquals("https://s3.example/bucket/" + own, url);
        assertEquals("another-instance", bucket.objects.get(sha(1) + ".zip"), "the other server's object is untouched");
        assertEquals(List.of(own), bucket.uploads);
    }

    @Test
    void sharedKeyWithoutOwnerMetadataIsReused() throws Exception {
        FakeBackend bucket = new FakeBackend();
        bucket.objects.put(sha(1) + ".zip", ""); // uploaded by 1.3.0 or another tool
        S3UploadProvider p = provider(cfg("public-read", "content-addressed", 24, 1),
                S3Ledger.load(dir.resolve("l.json")), () -> bucket);
        assertEquals("https://s3.example/bucket/" + sha(1) + ".zip", p.upload(pack(), sha(1)));
    }

    @Test
    void losingASimultaneousUploadOfTheSameContentSwitchesToAKeyOfItsOwn() throws Exception {
        FakeBackend bucket = new FakeBackend() {
            @Override
            public synchronized void upload(File file, String key, String cc, String acl, String instanceId) {
                super.upload(file, key, cc, acl, instanceId);
                if (key.equals(sha(1) + ".zip")) objects.put(key, "another-instance"); // overwritten right after
            }
        };
        S3UploadProvider p = provider(cfg("public-read", "content-addressed", 24, 1),
                S3Ledger.load(dir.resolve("l.json")), () -> bucket);
        String url = p.upload(pack(), sha(1));
        assertEquals("https://s3.example/bucket/" + p.instanceKey(sha(1)), url);
        assertEquals(List.of(sha(1) + ".zip", p.instanceKey(sha(1))), bucket.uploads);
    }

    @Test
    void stableKeysAreNeverDeleted() throws Exception {
        FakeBackend bucket = new FakeBackend();
        S3UploadProvider p = provider(cfg("public-read", "stable", 24, 1), S3Ledger.load(dir.resolve("l.json")),
                () -> bucket);
        assertEquals("https://s3.example/bucket/lobby-merged-pack.zip", p.upload(pack(), sha(1)));
        p.upload(pack(), sha(2));
        assertTrue(bucket.removed.isEmpty());
    }

    @Test
    void presignLifetimeIsCappedAtSevenDays() throws Exception {
        FakeBackend bucket = new FakeBackend();
        S3UploadProvider p = provider(cfg("private", "content-addressed", 24 * 30, 0),
                S3Ledger.load(dir.resolve("l.json")), () -> bucket);
        assertTrue(p.upload(pack(), sha(1)).contains("X-Amz-Expires=" + (7 * 24 * 3600)));
        assertEquals(1, warnings.size());
    }

    @Test
    void refreshIntervalIsHalfThePresignedLifetime() {
        assertEquals(Duration.ofHours(12), S3UploadProvider.refreshInterval(24));
        assertEquals(Duration.ofMinutes(30), S3UploadProvider.refreshInterval(1));
        assertEquals(Duration.ofMinutes(30), S3UploadProvider.refreshInterval(0), "at least one hour is signed");
        assertNull(provider(cfg("public-read", "content-addressed", 24, 0), S3Ledger.load(dir.resolve("l.json")),
                FakeBackend::new).refreshInterval(), "public URLs never expire");
    }

    @Test
    void reSignsThePublishedUrlAfterHalfItsLifetimeWithoutUploading() throws Exception {
        FakeBackend bucket = new FakeBackend();
        S3UploadProvider p = provider(cfg("private", "content-addressed", 24, 0),
                S3Ledger.load(dir.resolve("l.json")), () -> bucket);
        String url = p.upload(pack(), sha(1));
        Instant now = Instant.now();

        assertNull(p.refreshIfDue(url, now.plus(Duration.ofHours(11))), "still fresh");
        String refreshed = p.refreshIfDue(url, now.plus(Duration.ofHours(12).plusSeconds(1)));
        assertNotNull(refreshed);
        assertNotEquals(url, refreshed);
        assertTrue(S3UploadProvider.urlPointsAt(refreshed, sha(1) + ".zip"));
        assertEquals(1, bucket.uploads.size(), "nothing is uploaded again");

        assertNull(p.refreshIfDue(url, now.plus(Duration.ofHours(30))), "the old URL is no longer the latest");
        assertNull(p.refreshIfDue(refreshed, now.plus(Duration.ofHours(13))), "the new URL is fresh");
        assertNotNull(p.refreshIfDue(refreshed, now.plus(Duration.ofHours(25))));
    }

    @Test
    void doesNotReSignAUrlFromAnotherProviderOrAPublicBucket() throws Exception {
        FakeBackend bucket = new FakeBackend();
        S3UploadProvider priv = provider(cfg("private", "content-addressed", 24, 0),
                S3Ledger.load(dir.resolve("l.json")), () -> bucket);
        assertNull(priv.refreshIfDue("https://self-host.example/pack", Instant.now().plus(Duration.ofDays(2))),
                "nothing uploaded yet");
        priv.upload(pack(), sha(1));
        assertNull(priv.refreshIfDue("https://self-host.example/pack", Instant.now().plus(Duration.ofDays(2))));

        S3UploadProvider pub = provider(cfg("public-read", "content-addressed", 24, 0),
                S3Ledger.load(dir.resolve("l2.json")), () -> bucket);
        String url = pub.upload(pack(), sha(2));
        assertNull(pub.refreshIfDue(url, Instant.now().plus(Duration.ofDays(30))));
    }

    @Test
    void urlPointsAtMatchesPlainAndPresignedUrls() {
        assertTrue(S3UploadProvider.urlPointsAt("https://cdn.example/packs/abc.zip", "packs/abc.zip"));
        assertTrue(S3UploadProvider.urlPointsAt("https://s3.example/b/abc.zip?X-Amz-Signature=1", "abc.zip"));
        assertFalse(S3UploadProvider.urlPointsAt("https://s3.example/b/xabc.zip", "abc.zip"));
        assertFalse(S3UploadProvider.urlPointsAt("https://s3.example/b/abc.zip.bak", "abc.zip"));
    }

    /**
     * Runs publishes the way the bootstrap does: the pack is uploaded first, then each variant
     * (every upload runs retention), and only then does the record go live. Each publish's
     * pack and variants must still exist when it is published.
     */
    private void publishesKeepEveryObjectOfThePublishInProgress(int keep, int variants) throws Exception {
        FakeBackend bucket = new FakeBackend();
        InFlightUploads inFlight = new InFlightUploads();
        AtomicReference<List<String>> live = new AtomicReference<>(List.of());
        S3UploadProvider p = new S3UploadProvider(cfg("public-read", "content-addressed", 24, keep), "lobby",
                () -> bucket, S3Ledger.load(dir.resolve("l.json")), () -> inFlight.protectedUrls(live.get()),
                m -> {}, warnings::add, m -> {});
        int content = 0;
        for (int publish = 0; publish < 4; publish++) {
            List<String> record = new ArrayList<>();
            record.add(inFlight.track(p.upload(pack(), sha(++content))));
            for (int v = 0; v < variants; v++) {
                Thread.sleep(2);
                record.add(inFlight.track(p.uploadVariant(pack(), sha(++content), "v" + v)));
            }
            for (String url : record) {
                String key = url.substring("https://s3.example/bucket/".length());
                assertTrue(bucket.objects.containsKey(key), "publish " + publish + " (keep-latest " + keep + ", "
                        + variants + " variants): " + key + " was deleted before it went live");
            }
            live.set(record);
            inFlight.clear();
            Thread.sleep(2);
        }
        assertFalse(bucket.removed.isEmpty(), "older publishes are still trimmed");
    }

    @Test
    void retentionKeepsTheNewPackWhileItsVariantUploadKeepLatestOne() throws Exception {
        publishesKeepEveryObjectOfThePublishInProgress(1, 1);
    }

    @Test
    void retentionKeepsTheNewPackWhileItsVariantsUploadKeepLatestFive() throws Exception {
        publishesKeepEveryObjectOfThePublishInProgress(5, 5);
    }

    @Test
    void withoutTrackingThePackTheVariantUploadsWouldDeleteIt() throws Exception {
        // The defect this guards against: only variant URLs were protected during a publish.
        FakeBackend bucket = new FakeBackend();
        S3UploadProvider p = new S3UploadProvider(cfg("public-read", "content-addressed", 24, 1), "lobby",
                () -> bucket, S3Ledger.load(dir.resolve("l.json")), List::of, m -> {}, warnings::add, m -> {});
        p.upload(pack(), sha(1));
        Thread.sleep(2);
        p.uploadVariant(pack(), sha(2), "v0");
        assertFalse(bucket.objects.containsKey(sha(1) + ".zip"));
    }
}
