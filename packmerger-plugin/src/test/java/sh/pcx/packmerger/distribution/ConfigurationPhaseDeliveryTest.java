package sh.pcx.packmerger.distribution;

import org.junit.jupiter.api.Test;
import sh.pcx.packmerger.distribution.ConfigurationPhaseDelivery.JoinAction;
import sh.pcx.packmerger.distribution.ConfigurationPhaseDelivery.Outcome;

import java.time.Instant;
import java.util.Arrays;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class ConfigurationPhaseDeliveryTest {

    private static final UUID PLAYER = UUID.randomUUID();
    private static final UUID PACK_ID = UUID.randomUUID();
    private static final Instant T0 = Instant.parse("2026-12-01T10:00:00Z");

    private static PublishedPack pack(int fill) {
        byte[] sha = new byte[20];
        Arrays.fill(sha, (byte) fill);
        return new PublishedPack("https://example.org/p.zip", sha, PACK_ID, T0, 1);
    }

    @Test
    void finalStatusesMapToOutcomes() {
        assertEquals(Outcome.LOADED, ConfigurationPhaseDelivery.outcomeOf(DeliveryTracker.Status.SUCCESSFULLY_LOADED));
        assertEquals(Outcome.DECLINED, ConfigurationPhaseDelivery.outcomeOf(DeliveryTracker.Status.DECLINED));
        for (DeliveryTracker.Status failed : new DeliveryTracker.Status[]{DeliveryTracker.Status.FAILED_DOWNLOAD,
                DeliveryTracker.Status.INVALID_URL, DeliveryTracker.Status.FAILED_RELOAD,
                DeliveryTracker.Status.DISCARDED}) {
            assertEquals(Outcome.FAILED, ConfigurationPhaseDelivery.outcomeOf(failed), failed.name());
        }
        assertEquals(Outcome.TIMED_OUT, ConfigurationPhaseDelivery.outcomeOf(null));
    }

    @Test
    void intermediateStatusesAreNotAnAnswer() {
        assertNull(ConfigurationPhaseDelivery.outcomeOf(DeliveryTracker.Status.ACCEPTED));
        assertNull(ConfigurationPhaseDelivery.outcomeOf(DeliveryTracker.Status.DOWNLOADED));
        assertNull(ConfigurationPhaseDelivery.outcomeOf(DeliveryTracker.Status.OTHER));
    }

    @Test
    void loadedPublishedPackSkipsTheJoinSend() {
        ConfigurationPhaseDelivery d = new ConfigurationPhaseDelivery();
        PublishedPack live = pack(1);
        d.record(PLAYER, live.sha1Hex(), PACK_ID, Outcome.LOADED, T0);
        assertEquals(JoinAction.SKIP_LOADED, d.atJoin(PLAYER, live, T0.plusSeconds(2)));
    }

    @Test
    void answerIsConsumedByTheJoin() {
        ConfigurationPhaseDelivery d = new ConfigurationPhaseDelivery();
        PublishedPack live = pack(1);
        d.record(PLAYER, live.sha1Hex(), PACK_ID, Outcome.LOADED, T0);
        d.atJoin(PLAYER, live, T0);
        assertEquals(JoinAction.SEND, d.atJoin(PLAYER, live, T0), "a rejoin without a new offer sends at join");
        assertEquals(0, d.pending());
    }

    @Test
    void newerPackPublishedWhileConfiguringIsSentAtJoin() {
        ConfigurationPhaseDelivery d = new ConfigurationPhaseDelivery();
        d.record(PLAYER, pack(1).sha1Hex(), PACK_ID, Outcome.LOADED, T0);
        assertEquals(JoinAction.SEND, d.atJoin(PLAYER, pack(2), T0.plusSeconds(1)));
    }

    @Test
    void otherPackIdIsSentAtJoin() {
        ConfigurationPhaseDelivery d = new ConfigurationPhaseDelivery();
        PublishedPack live = pack(1);
        d.record(PLAYER, live.sha1Hex(), UUID.randomUUID(), Outcome.LOADED, T0);
        assertEquals(JoinAction.SEND, d.atJoin(PLAYER, live, T0));
    }

    @Test
    void declineIsRespectedAtJoin() {
        ConfigurationPhaseDelivery d = new ConfigurationPhaseDelivery();
        d.record(PLAYER, pack(1).sha1Hex(), PACK_ID, Outcome.DECLINED, T0);
        assertEquals(JoinAction.SKIP_DECLINED, d.atJoin(PLAYER, pack(1), T0));
    }

    @Test
    void failuresAndTimeoutsFallBackToTheJoinSend() {
        ConfigurationPhaseDelivery d = new ConfigurationPhaseDelivery();
        d.record(PLAYER, pack(1).sha1Hex(), PACK_ID, Outcome.FAILED, T0);
        assertEquals(JoinAction.SEND, d.atJoin(PLAYER, pack(1), T0));
        d.record(PLAYER, pack(1).sha1Hex(), PACK_ID, Outcome.TIMED_OUT, T0);
        assertEquals(JoinAction.SEND, d.atJoin(PLAYER, pack(1), T0));
    }

    @Test
    void noOfferMeansJoinSend() {
        assertEquals(JoinAction.SEND, new ConfigurationPhaseDelivery().atJoin(PLAYER, pack(1), T0));
        assertEquals(JoinAction.SEND, new ConfigurationPhaseDelivery().atJoin(PLAYER, null, T0));
    }

    @Test
    void loadedButNothingPublishedAnyMoreSendsAtJoin() {
        ConfigurationPhaseDelivery d = new ConfigurationPhaseDelivery();
        d.record(PLAYER, pack(1).sha1Hex(), PACK_ID, Outcome.LOADED, T0);
        assertEquals(JoinAction.SEND, d.atJoin(PLAYER, null, T0));
    }

    @Test
    void staleAnswersExpire() {
        ConfigurationPhaseDelivery d = new ConfigurationPhaseDelivery();
        d.record(PLAYER, pack(1).sha1Hex(), PACK_ID, Outcome.LOADED, T0);
        Instant late = T0.plus(ConfigurationPhaseDelivery.EXPIRY).plusSeconds(1);
        assertEquals(JoinAction.SEND, d.atJoin(PLAYER, pack(1), late));

        UUID other = UUID.randomUUID();
        d.record(PLAYER, pack(1).sha1Hex(), PACK_ID, Outcome.LOADED, T0);
        d.record(other, pack(1).sha1Hex(), PACK_ID, Outcome.LOADED, late);
        assertEquals(1, d.pending(), "recording sweeps answers whose player never joined");
    }

    @Test
    void quitForgetsTheAnswer() {
        ConfigurationPhaseDelivery d = new ConfigurationPhaseDelivery();
        d.record(PLAYER, pack(1).sha1Hex(), PACK_ID, Outcome.LOADED, T0);
        d.forget(PLAYER);
        assertEquals(JoinAction.SEND, d.atJoin(PLAYER, pack(1), T0));
    }

    @Test
    void aVariantLoadedWhileConfiguringIsComparedWithThePlayersOwnVariant() {
        ConfigurationPhaseDelivery d = new ConfigurationPhaseDelivery();
        d.record(PLAYER, "beef", PACK_ID, Outcome.LOADED, T0);
        assertEquals(JoinAction.SKIP_LOADED, d.atJoin(PLAYER, "BEEF", PACK_ID, T0));
        d.record(PLAYER, "beef", PACK_ID, Outcome.LOADED, T0);
        assertEquals(JoinAction.SEND, d.atJoin(PLAYER, pack(1).sha1Hex(), PACK_ID, T0),
                "the player's client now maps to another pack");
    }
}
