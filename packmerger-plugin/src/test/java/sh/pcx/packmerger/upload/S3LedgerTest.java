package sh.pcx.packmerger.upload;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class S3LedgerTest {

    @TempDir
    Path dir;

    @Test
    void savesAndLoadsKeysAndInstanceId() throws Exception {
        Path file = dir.resolve("cache/s3-uploads.json");
        S3Ledger ledger = S3Ledger.load(file);
        ledger.record("ep|bucket", "a.zip", 1);
        ledger.record("ep|bucket", "b.zip", 2);
        ledger.record("ep|other", "c.zip", 3);
        ledger.save();

        S3Ledger again = S3Ledger.load(file);
        assertEquals(ledger.instanceId(), again.instanceId());
        assertEquals(List.of(new S3Ledger.Entry("a.zip", 1), new S3Ledger.Entry("b.zip", 2)),
                again.entries("ep|bucket"));
        assertEquals(List.of(new S3Ledger.Entry("c.zip", 3)), again.entries("ep|other"));
        assertEquals(List.of(), again.entries("unknown"));
    }

    @Test
    void forgetRemovesAKey() {
        S3Ledger ledger = S3Ledger.load(dir.resolve("l.json"));
        ledger.record("s", "a.zip", 1);
        ledger.forget("s", "a.zip");
        ledger.forget("missing-scope", "a.zip");
        assertTrue(ledger.entries("s").isEmpty());
    }

    @Test
    void unreadableFileStartsEmptyWithANewId() throws Exception {
        Path file = dir.resolve("l.json");
        Files.writeString(file, "{ not json");
        S3Ledger ledger = S3Ledger.load(file);
        assertNotNull(ledger.instanceId());
        assertFalse(ledger.instanceId().isBlank());
        assertTrue(ledger.entries("s").isEmpty());
    }

    @Test
    void instancesGetDistinctIds() {
        assertNotEquals(S3Ledger.load(dir.resolve("a.json")).instanceId(),
                S3Ledger.load(dir.resolve("b.json")).instanceId());
    }

    @Test
    void selectsOnlyUploadsBeyondTheNewestN() {
        List<S3Ledger.Entry> uploaded = List.of(
                new S3Ledger.Entry("k1", 1), new S3Ledger.Entry("k4", 4),
                new S3Ledger.Entry("k2", 2), new S3Ledger.Entry("k3", 3));
        assertEquals(List.of("k1", "k2"), S3Ledger.selectForDeletion(uploaded, 2, Set.of()));
        assertEquals(List.of(), S3Ledger.selectForDeletion(uploaded, 4, Set.of()));
        assertEquals(List.of(), S3Ledger.selectForDeletion(uploaded, 0, Set.of()), "0 keeps everything");
    }

    @Test
    void neverSelectsAProtectedKey() {
        List<S3Ledger.Entry> uploaded = List.of(
                new S3Ledger.Entry("old-live", 1), new S3Ledger.Entry("k2", 2), new S3Ledger.Entry("k3", 3));
        assertEquals(List.of("k2"), S3Ledger.selectForDeletion(uploaded, 1, Set.of("old-live")));
    }
}
