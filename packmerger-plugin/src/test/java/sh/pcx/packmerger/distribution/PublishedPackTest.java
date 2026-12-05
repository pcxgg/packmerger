package sh.pcx.packmerger.distribution;

import org.junit.jupiter.api.Test;
import sh.pcx.packmerger.common.PackInfo;
import sh.pcx.packmerger.common.PackVariant;

import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class PublishedPackTest {

    private static final UUID ID = UUID.randomUUID();
    private static final Instant AT = Instant.parse("2026-12-01T00:00:00Z");

    private static byte[] sha(int fill) {
        byte[] b = new byte[20];
        Arrays.fill(b, (byte) fill);
        return b;
    }

    private static PackVariant legacy(String sha) {
        return new PackVariant("legacy", 763, 765, new PackInfo("https://cdn/legacy.zip", sha));
    }

    @Test
    void clientsGetTheirVariantOrTheMainPack() {
        PublishedPack p = new PublishedPack("https://cdn/main.zip", sha(1), ID, AT, 1, List.of(legacy("aa")));
        assertEquals(new PackInfo("https://cdn/legacy.zip", "aa"), p.forProtocol(764));
        assertEquals(new PackInfo("https://cdn/main.zip", p.sha1Hex()), p.forProtocol(769));
        assertEquals(new PackInfo("https://cdn/main.zip", p.sha1Hex()), p.forProtocol(-1));
        assertEquals(List.of("https://cdn/main.zip", "https://cdn/legacy.zip"), p.allUrls());
    }

    @Test
    void aChangedVariantIsNewContent() {
        PublishedPack a = new PublishedPack("u", sha(1), ID, AT, 1, List.of(legacy("aa")));
        assertTrue(a.sameContentAs(new PublishedPack("other-url", sha(1), ID, AT.plusSeconds(5), 2,
                List.of(legacy("aa")))), "a new URL for the same bytes is not new content");
        assertFalse(a.sameContentAs(new PublishedPack("u", sha(1), ID, AT, 1, List.of(legacy("bb")))));
        assertFalse(a.sameContentAs(new PublishedPack("u", sha(1), ID, AT, 1)));
        assertFalse(a.sameContentAs(new PublishedPack("u", sha(2), ID, AT, 1, List.of(legacy("aa")))));
        assertFalse(a.sameContentAs(null));
    }

    @Test
    void recordWithoutVariantsBehavesAsBefore() {
        PublishedPack p = new PublishedPack("u", sha(1), ID, AT, 1);
        assertTrue(p.variants().isEmpty());
        assertEquals(new PackInfo("u", p.sha1Hex()), p.forProtocol(764));
        assertEquals(p, new PublishedPack("u", sha(1), ID, AT, 1, null));
    }
}
