package sh.pcx.packmerger.distribution;

import org.junit.jupiter.api.Test;
import sh.pcx.packmerger.common.PackInfo;
import sh.pcx.packmerger.common.PackMessage;
import sh.pcx.packmerger.common.PackMessaging;
import sh.pcx.packmerger.distribution.ProxyHandshake.Verdict;

import java.time.Instant;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ProxyHandshakeTest {

    private static final String SHA = "0123456789abcdef0123456789abcdef01234567";
    private static final PackInfo PACK = new PackInfo("https://cdn/p.zip", SHA);
    private static final UUID PLAYER = UUID.randomUUID();
    private static final Instant NOW = Instant.parse("2026-12-01T12:00:00Z");

    private static PackMessaging.Decoded ack(UUID player, PackInfo pack, Instant sent, String signWith) {
        PackMessage msg = PackMessage.ack("lobby", sent.toEpochMilli(), pack, player, PackMessaging.NETWORK_PACK_ID);
        return PackMessaging.decode(PackMessaging.encode(msg, signWith), "secret");
    }

    @Test
    void validAck_isAccepted() {
        assertNull(ProxyHandshake.rejectReason(ack(PLAYER, PACK, NOW, "secret"), true, PLAYER, NOW));
        assertNull(ProxyHandshake.rejectReason(ack(PLAYER, PACK, NOW.minusSeconds(60), "secret"), true, PLAYER, NOW),
                "a little clock skew is fine");
    }

    @Test
    void ackNeedsASecretAndAValidSignature() {
        assertTrue(ProxyHandshake.rejectReason(ack(PLAYER, PACK, NOW, "secret"), false, PLAYER, NOW)
                .contains("no distribution.proxy-secret"));
        assertTrue(ProxyHandshake.rejectReason(ack(PLAYER, PACK, NOW, "wrong"), true, PLAYER, NOW)
                .contains("bad signature"));
        assertTrue(ProxyHandshake.rejectReason(ack(PLAYER, PACK, NOW, null), true, PLAYER, NOW)
                .contains("not signed"));
    }

    @Test
    void ackOnlyForTheCarrier() {
        assertTrue(ProxyHandshake.rejectReason(ack(UUID.randomUUID(), PACK, NOW, "secret"), true, PLAYER, NOW)
                .contains("another player"));
        assertTrue(ProxyHandshake.rejectReason(ack(null, PACK, NOW, "secret"), true, PLAYER, NOW)
                .contains("another player"));
    }

    @Test
    void staleOrUrlLessAcksAreIgnored() {
        assertTrue(ProxyHandshake.rejectReason(ack(PLAYER, PACK, NOW.minus(ProxyHandshake.MAX_AGE).minusSeconds(1),
                "secret"), true, PLAYER, NOW).contains("stale"));
        assertTrue(ProxyHandshake.rejectReason(ack(PLAYER, PACK, NOW.plus(ProxyHandshake.MAX_AGE).plusSeconds(1),
                "secret"), true, PLAYER, NOW).contains("stale"));
        assertTrue(ProxyHandshake.rejectReason(ack(PLAYER, new PackInfo(null, SHA), NOW, "secret"), true, PLAYER, NOW)
                .contains("no pack URL"));
    }

    @Test
    void otherKindsAreNotAcks() {
        PackMessage offer = PackMessage.offer("lobby", NOW.toEpochMilli(), PACK, PLAYER, UUID.randomUUID(), false, "");
        PackMessaging.Decoded d = PackMessaging.decode(PackMessaging.encode(offer, "secret"), "secret");
        assertTrue(ProxyHandshake.rejectReason(d, true, PLAYER, NOW).contains("unexpected OFFER"));
    }

    @Test
    void verdicts() {
        ProxyHandshake h = new ProxyHandshake();
        assertEquals(Verdict.NO_ACK, h.check(PLAYER, SHA));

        h.acknowledge(PLAYER, new PackInfo("https://cdn/p.zip", SHA.toUpperCase()));
        assertEquals(Verdict.PROXY_DELIVERS, h.check(PLAYER, SHA), "SHA-1 compared case-insensitively");
        assertEquals(Verdict.DIFFERENT_PACK, h.check(PLAYER, "ff" + SHA.substring(2)));
        assertEquals(SHA, h.acknowledgedSha1(PLAYER));

        h.acknowledge(PLAYER, new PackInfo("https://cdn/p.zip", null));
        assertEquals(Verdict.DIFFERENT_PACK, h.check(PLAYER, SHA), "a pack without SHA-1 can't be matched");

        h.forget(PLAYER);
        assertEquals(Verdict.NO_ACK, h.check(PLAYER, SHA));
        assertNull(h.acknowledgedSha1(PLAYER));
    }
}
