package sh.pcx.packmerger.merge;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class PackDiffTest {

    private static File pack(File dir, String name, Map<String, String> files) throws IOException {
        Map<String, byte[]> bytes = new LinkedHashMap<>();
        files.forEach((k, v) -> bytes.put(k, v.getBytes(StandardCharsets.UTF_8)));
        File f = new File(dir, name);
        DeterministicZip.write(f, bytes, 6);
        return f;
    }

    private static PackManifest manifest(File zip) throws IOException {
        return PackManifest.of(zip, PackFiles.sha1Hex(zip), Instant.parse("2026-12-01T10:00:00Z"));
    }

    @Test
    void addedRemovedChangedAndSizes(@TempDir File tmp) throws IOException {
        PackManifest old = manifest(pack(tmp, "a.zip", Map.of(
                "pack.mcmeta", "{}", "assets/x/a.png", "aaaa", "assets/x/gone.png", "gone", "assets/x/same.json", "{}")));
        PackManifest now = manifest(pack(tmp, "b.zip", Map.of(
                "pack.mcmeta", "{}", "assets/x/a.png", "aaaaaaaa", "assets/x/new.png", "n", "assets/x/same.json", "{}")));
        PackDiff diff = PackDiff.of(old, now);
        assertEquals(List.of(new PackDiff.Change("assets/x/new.png", -1, 1)), diff.added());
        assertEquals(List.of(new PackDiff.Change("assets/x/gone.png", 4, -1)), diff.removed());
        assertEquals(List.of(new PackDiff.Change("assets/x/a.png", 4, 8)), diff.changed());
        assertEquals(4 + 1 - 4, diff.contentDelta());
        assertEquals(now.zipSize() - old.zipSize(), diff.zipDelta());
        assertFalse(diff.identical());
        assertEquals(List.of("+ assets/x/new.png (1 B)", "- assets/x/gone.png (4 B)",
                "~ assets/x/a.png (4 B -> 8 B, +4 B)"), diff.lines());
        assertTrue(diff.summary().startsWith("1 added, 1 removed, 1 changed; zip "), diff.summary());
    }

    @Test
    void sameContentIsIdentical(@TempDir File tmp) throws IOException {
        Map<String, String> files = Map.of("pack.mcmeta", "{}", "assets/x/a.png", "aaaa");
        PackDiff diff = PackDiff.of(manifest(pack(tmp, "a.zip", files)), manifest(pack(tmp, "b.zip", files)));
        assertTrue(diff.identical());
        assertEquals(0, diff.zipDelta());
    }

    @Test
    void manifestJsonRoundTrips(@TempDir File tmp) throws IOException {
        PackManifest m = manifest(pack(tmp, "a.zip", Map.of("pack.mcmeta", "{}", "assets/x/a b.png", "x")));
        PackManifest back = PackManifest.fromJson(m.toJson());
        assertEquals(m, back);
        assertThrows(IllegalArgumentException.class, () -> PackManifest.fromJson("[]"));
    }

    @Test
    void historyKeepsTheNewestAndSkipsTheCurrentContent(@TempDir File tmp) throws IOException {
        PublishedManifests history = new PublishedManifests(new File(tmp, "manifests"));
        assertNull(history.latestOtherThan("0".repeat(40)));
        PackManifest first = manifest(pack(tmp, "1.zip", Map.of("pack.mcmeta", "1")));
        PackManifest second = manifest(pack(tmp, "2.zip", Map.of("pack.mcmeta", "2")));
        history.record(first);
        history.record(second);
        assertEquals(List.of(second.sha1Hex(), first.sha1Hex()), history.history());
        assertEquals(first, history.latestOtherThan(second.sha1Hex()));
        assertEquals(second, history.latestOtherThan("f".repeat(40)));
        // Republishing the first pack moves it to the front.
        history.record(first);
        assertEquals(second, history.latestOtherThan(first.sha1Hex()));

        for (int i = 0; i < PublishedManifests.KEEP + 3; i++) {
            history.record(manifest(pack(tmp, "n" + i + ".zip", Map.of("pack.mcmeta", "n" + i))));
        }
        assertEquals(PublishedManifests.KEEP, history.history().size());
        assertEquals(PublishedManifests.KEEP + 1, new File(tmp, "manifests").list().length, "manifests + history.txt");
    }
}
