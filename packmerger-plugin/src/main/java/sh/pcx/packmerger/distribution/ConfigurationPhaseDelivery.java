package sh.pcx.packmerger.distribution;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Bookkeeping for packs offered in the configuration phase, before a player joins
 * ({@code distribution.configuration-phase}). Free of Bukkit types so it can be unit tested.
 *
 * <p>The configuration-phase offer is a first attempt only. What the client answered is
 * remembered until the player joins, and the join decides whether the usual join-time
 * send is still needed ({@link #atJoin}):</p>
 * <ul>
 *   <li>loaded, for the pack that is still published: skip the join send;</li>
 *   <li>declined: skip it (the player chose; with required + enforce-required they were
 *       already disconnected);</li>
 *   <li>anything else (failed, timed out, no answer, or a newer pack was published
 *       meanwhile): send at join as before, with the usual self-heal retries.</li>
 * </ul>
 *
 * <p>Entries for connections that never reached the join (the login failed, the client
 * quit while configuring) expire after {@link #EXPIRY}.</p>
 */
public final class ConfigurationPhaseDelivery {

    /** How long an answer waits for its player's join before it is dropped. */
    static final Duration EXPIRY = Duration.ofMinutes(5);

    /** How a configuration-phase offer ended. */
    public enum Outcome {
        /** The client applied the pack. */
        LOADED,
        /** The player declined it. */
        DECLINED,
        /** The download or the apply failed (or the URL was rejected). */
        FAILED,
        /** No final answer within {@code timeout-seconds}. */
        TIMED_OUT
    }

    /** What the join does after a configuration-phase offer. */
    public enum JoinAction {
        /** Send the pack at join, as without configuration-phase delivery. */
        SEND,
        /** The player already has the published pack. */
        SKIP_LOADED,
        /** The player declined the pack while configuring. */
        SKIP_DECLINED
    }

    private record Answer(String sha1Hex, UUID packId, Outcome outcome, Instant at) {}

    private final Map<UUID, Answer> answers = new ConcurrentHashMap<>();

    /**
     * Maps a client status to the outcome of the offer.
     *
     * @return the outcome, or {@code null} for an intermediate status (accepted,
     *         downloaded) that is not the final answer
     */
    public static Outcome outcomeOf(DeliveryTracker.Status status) {
        if (status == null) return Outcome.TIMED_OUT;
        return switch (status) {
            case SUCCESSFULLY_LOADED -> Outcome.LOADED;
            case DECLINED -> Outcome.DECLINED;
            case FAILED_DOWNLOAD, INVALID_URL, FAILED_RELOAD, DISCARDED -> Outcome.FAILED;
            case ACCEPTED, DOWNLOADED, OTHER -> null;
        };
    }

    /** Remembers how the offer of {@code sha1Hex} under {@code packId} ended for {@code player}. */
    public void record(UUID player, String sha1Hex, UUID packId, Outcome outcome, Instant at) {
        answers.values().removeIf(a -> a.at().plus(EXPIRY).isBefore(at));
        answers.put(player, new Answer(sha1Hex, packId, outcome, at));
    }

    /**
     * Called when the player joins; consumes the remembered answer.
     *
     * @param sha1Hex the SHA-1 of the pack the player should have now (the published pack,
     *                or its variant for the player's client), or {@code null} if none
     * @param packId  the id it is sent under, or {@code null} if nothing is published
     */
    public JoinAction atJoin(UUID player, String sha1Hex, UUID packId, Instant now) {
        Answer answer = answers.remove(player);
        if (answer == null || answer.at().plus(EXPIRY).isBefore(now)) return JoinAction.SEND;
        return switch (answer.outcome()) {
            case DECLINED -> JoinAction.SKIP_DECLINED;
            case LOADED -> sha1Hex != null && sha1Hex.equalsIgnoreCase(String.valueOf(answer.sha1Hex()))
                    && Objects.equals(packId, answer.packId()) ? JoinAction.SKIP_LOADED : JoinAction.SEND;
            case FAILED, TIMED_OUT -> JoinAction.SEND;
        };
    }

    /** {@link #atJoin(UUID, String, UUID, Instant)} for the main pack of {@code published}. */
    public JoinAction atJoin(UUID player, PublishedPack published, Instant now) {
        return atJoin(player, published == null ? null : published.sha1Hex(),
                published == null ? null : published.packId(), now);
    }

    /** Drops what is remembered for the player (quit). */
    public void forget(UUID player) {
        answers.remove(player);
    }

    /** @return how many answers are waiting for their player's join (for tests and status) */
    public int pending() {
        return answers.size();
    }
}
