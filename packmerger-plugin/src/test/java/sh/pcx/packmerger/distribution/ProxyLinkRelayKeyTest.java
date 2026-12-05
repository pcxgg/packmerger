package sh.pcx.packmerger.distribution;

import org.junit.jupiter.api.Test;
import sh.pcx.packmerger.common.PackInfo;
import sh.pcx.packmerger.common.PackVariant;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class ProxyLinkRelayKeyTest {

    private static final byte[] SHA = new byte[20];
    private static final UUID ID = UUID.randomUUID();

    @Test
    void aChangedVariantIsRelayedAgain() {
        PublishedPack plain = new PublishedPack("https://cdn/p.zip", SHA, ID, Instant.EPOCH, 1);
        PublishedPack v1 = new PublishedPack("https://cdn/p.zip", SHA, ID, Instant.EPOCH, 1,
                List.of(new PackVariant("legacy", 763, 763, new PackInfo("https://cdn/l1.zip", "aa"))));
        PublishedPack v2 = new PublishedPack("https://cdn/p.zip", SHA, ID, Instant.EPOCH, 1,
                List.of(new PackVariant("legacy", 763, 763, new PackInfo("https://cdn/l2.zip", "aa"))));
        assertEquals("https://cdn/p.zip|" + plain.sha1Hex(), ProxyLink.relayKey(plain), "unchanged without variants");
        assertNotEquals(ProxyLink.relayKey(plain), ProxyLink.relayKey(v1));
        assertNotEquals(ProxyLink.relayKey(v1), ProxyLink.relayKey(v2), "a re-signed variant URL is relayed");
        assertEquals(ProxyLink.relayKey(v1), ProxyLink.relayKey(new PublishedPack("https://cdn/p.zip", SHA, ID,
                Instant.now(), 2, v1.variants())));
    }
}
