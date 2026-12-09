package sh.pcx.packmerger.distribution;

import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.junit.jupiter.api.Assertions.*;

class ProxyRelayStateTest {

    private static final byte[] P1 = {1};
    private static final byte[] P2 = {2};

    @Test
    void newPack_isPendingUntilRelayed_thenNotRelayedAgain() {
        ProxyRelayState s = new ProxyRelayState();
        assertTrue(s.publish("u|a", "u", P1));
        ProxyRelayState.Pending p = s.pending();
        assertArrayEquals(P1, p.payload());
        assertTrue(s.markRelayed(p, "Alice", Instant.EPOCH));
        assertNull(s.pending());
        assertEquals("Alice", s.lastRelayedVia());
        assertEquals(Instant.EPOCH, s.lastRelayedAt());

        assertFalse(s.publish("u|a", "u", P1), "the same pack is not relayed twice");
        assertNull(s.pending());
    }

    @Test
    void newerPack_replacesPending_andAStaleCarrierDoesNotMarkIt() {
        ProxyRelayState s = new ProxyRelayState();
        s.publish("u|a", "u", P1);
        ProxyRelayState.Pending old = s.pending();
        s.publish("u|b", "u", P2);
        assertFalse(s.markRelayed(old, "Bob", Instant.EPOCH), "superseded relay");
        assertArrayEquals(P2, s.pending().payload(), "the newer pack is still pending");
    }

    @Test
    void republishingTheRelayedPack_dropsAPendingOlderOne() {
        ProxyRelayState s = new ProxyRelayState();
        s.publish("u|a", "u", P1);
        s.markRelayed(s.pending(), "A", Instant.EPOCH);
        s.publish("u|b", "u", P2);
        // Back to the pack the proxy already has (e.g. a rollback): nothing to relay.
        assertFalse(s.publish("u|a", "u", P1));
        assertNull(s.pending());
    }

    @Test
    void reset_forcesTheNextPublishToBeRelayed() {
        ProxyRelayState s = new ProxyRelayState();
        s.publish("u|a", "u", P1);
        s.markRelayed(s.pending(), "A", Instant.EPOCH);
        s.reset();
        assertTrue(s.publish("u|a", "u", P1), "after /pm reload (secret or proxy-notify changed)");
    }

    @Test
    void republishingTheWaitingPack_refreshesThePayloadWithoutANewAttempt() {
        ProxyRelayState s = new ProxyRelayState();
        assertTrue(s.publish("u|a", "u", P1));
        assertFalse(s.publish("u|a", "u", P2), "still waiting for a carrier");
        assertArrayEquals(P2, s.pending().payload());
    }

    @Test
    void carrierLeavingRightAfterTheRelay_makesItPendingAgain() {
        // Behind BungeeCord with 1.21.4 backends the relay went out through a player whose
        // connection the proxy was closing; the proxy never got it and nothing sent it again.
        ProxyRelayState s = new ProxyRelayState();
        s.publish("u|a", "u", P1);
        ProxyRelayState.Pending p = s.pending();
        Instant at = Instant.parse("2026-12-09T00:16:09Z");
        s.markRelayed(p, "Carrier", at);

        assertFalse(s.carrierLeft("Someone", at.plusMillis(200)), "another player leaving changes nothing");
        assertTrue(s.carrierLeft("Carrier", at.plusMillis(200)));
        assertSame(p, s.pending(), "the same relay waits for another carrier");
        assertFalse(s.carrierLeft("Carrier", at.plusMillis(300)), "only once");

        assertTrue(s.markRelayed(s.pending(), "Next", at.plusSeconds(1)));
        assertNull(s.pending());
        assertFalse(s.publish("u|a", "u", P1), "relayed again, then remembered as relayed");
    }

    @Test
    void carrierLeavingLater_orAfterANewerPack_doesNotRelayAgain() {
        ProxyRelayState s = new ProxyRelayState();
        s.publish("u|a", "u", P1);
        Instant at = Instant.parse("2026-12-09T00:16:09Z");
        s.markRelayed(s.pending(), "Carrier", at);
        assertFalse(s.carrierLeft("Carrier", at.plus(ProxyRelayState.CARRIER_GRACE).plusMillis(1)),
                "a carrier leaving long after the relay delivered it");

        ProxyRelayState t = new ProxyRelayState();
        t.publish("u|a", "u", P1);
        t.markRelayed(t.pending(), "Carrier", at);
        t.publish("u|b", "u", P2);
        assertFalse(t.carrierLeft("Carrier", at.plusMillis(100)), "a newer pack is already waiting");
        assertArrayEquals(P2, t.pending().payload());

        ProxyRelayState r = new ProxyRelayState();
        r.publish("u|a", "u", P1);
        r.markRelayed(r.pending(), "Carrier", at);
        r.reset();
        assertFalse(r.carrierLeft("Carrier", at.plusMillis(100)), "nothing to restore after /pm reload");
    }
}
