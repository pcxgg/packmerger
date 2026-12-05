package sh.pcx.packmerger.platform;

import org.junit.jupiter.api.Test;

import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class PlatformsTest {

    private static Platforms.Kind detect(String... present) {
        Set<String> classes = Set.of(present);
        return Platforms.detect(classes::contains);
    }

    @Test
    void detectsPaperFoliaAndSpigot() {
        assertEquals(Platforms.Kind.PAPER, detect(Platforms.PAPER_MARKER, Platforms.ADVENTURE_MARKER));
        assertEquals(Platforms.Kind.FOLIA,
                detect(Platforms.PAPER_MARKER, Platforms.ADVENTURE_MARKER, Platforms.FOLIA_MARKER));
        assertEquals(Platforms.Kind.SPIGOT, detect());
        // Another plugin exposing an unrelocated Adventure copy does not make Spigot a Paper server.
        assertEquals(Platforms.Kind.SPIGOT, detect(Platforms.ADVENTURE_MARKER));
    }

    @Test
    void packOfferValidatesAndDecodesTheHash() {
        UUID id = UUID.randomUUID();
        PackOffer offer = new PackOffer(id, "http://x/pack", "00ff" + "0".repeat(36), true, null);
        byte[] bytes = offer.sha1Bytes();
        assertEquals(20, bytes.length);
        assertEquals((byte) 0xff, bytes[1]);
        assertNull(new PackOffer(id, "http://x/pack", null, false, null).sha1Bytes());
        assertThrows(IllegalArgumentException.class, () -> new PackOffer(id, "http://x/pack", "abc", false, null));
        assertThrows(NullPointerException.class, () -> new PackOffer(null, "http://x/pack", null, false, null));
    }
}
