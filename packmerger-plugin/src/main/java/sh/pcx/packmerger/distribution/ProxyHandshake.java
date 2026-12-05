package sh.pcx.packmerger.distribution;

import sh.pcx.packmerger.common.PackInfo;
import sh.pcx.packmerger.common.PackMessage;
import sh.pcx.packmerger.common.PackMessaging;

import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The backend side of the proxy handshake ({@code distribution.proxy-handshake}). Free of
 * Bukkit types so it can be unit tested.
 *
 * <p>The PackMerger proxy plugin (1.4+) tells the backend a player is on which pack it
 * delivers to that player, with a signed {@link PackMessage.Kind#ACK ACK} (a BungeeCord
 * proxy's signed OFFER counts too: the backend sends that pack itself). When the
 * acknowledged pack is the one this server publishes, the backend skips its own send;
 * without an acknowledgement in time, or for another pack, it sends its own as before.</p>
 *
 * <p>Like offers, an ACK is honoured only with a secret configured and a valid signature,
 * only for the player whose connection carried it, and only while fresh.</p>
 */
public final class ProxyHandshake {

    /** An acknowledgement older (or further in the future) than this is ignored. */
    static final Duration MAX_AGE = Duration.ofMinutes(5);

    /** What the handshake says about one send. */
    public enum Verdict {
        /** The proxy delivers this server's published pack to the player: skip the send. */
        PROXY_DELIVERS,
        /** The proxy acknowledged a different pack: send this server's own. */
        DIFFERENT_PACK,
        /** No acknowledgement for the player: send this server's own. */
        NO_ACK
    }

    private record Ack(String sha1Hex, String url) {}

    private final Map<UUID, Ack> acks = new ConcurrentHashMap<>();

    /**
     * @return {@code null} if the ACK may be recorded for {@code carrier}, else why not
     */
    public static String rejectReason(PackMessaging.Decoded decoded, boolean secretConfigured, UUID carrier,
                                      Instant now) {
        PackMessage msg = decoded.message();
        if (msg.kind() != PackMessage.Kind.ACK) {
            return "unexpected " + msg.kind() + " message (expected the proxy's acknowledgement)";
        }
        if (!secretConfigured) {
            return "no distribution.proxy-secret is set on this server, so acknowledgements can't be authenticated";
        }
        if (decoded.auth() != PackMessaging.Auth.VALID) {
            return decoded.auth().rejectionReason();
        }
        if (msg.player() == null || !msg.player().equals(carrier)) {
            return "the acknowledgement is for another player (" + msg.player() + ")";
        }
        if (!msg.pack().hasUrl()) {
            return "the acknowledgement has no pack URL";
        }
        Instant sent = Instant.ofEpochMilli(msg.timestamp());
        if (Duration.between(sent, now).abs().compareTo(MAX_AGE) > 0) {
            return "the acknowledgement is stale (sent " + sent + "; check the clocks of the proxy and this server)";
        }
        return null;
    }

    /** Records that the proxy delivers {@code pack} to {@code player} in this session. */
    public void acknowledge(UUID player, PackInfo pack) {
        acks.put(player, new Ack(pack.hasHash() ? pack.sha1Hex().toLowerCase(Locale.ROOT) : null, pack.url()));
    }

    /**
     * @param publishedSha1Hex the SHA-1 of the pack this server publishes
     * @return whether this server still has to send its pack to {@code player}
     */
    public Verdict check(UUID player, String publishedSha1Hex) {
        Ack ack = acks.get(player);
        if (ack == null) return Verdict.NO_ACK;
        if (ack.sha1Hex() == null || publishedSha1Hex == null
                || !ack.sha1Hex().equals(publishedSha1Hex.toLowerCase(Locale.ROOT))) {
            return Verdict.DIFFERENT_PACK;
        }
        return Verdict.PROXY_DELIVERS;
    }

    /** @return the SHA-1 the proxy acknowledged for {@code player}, or {@code null} */
    public String acknowledgedSha1(UUID player) {
        Ack ack = acks.get(player);
        return ack == null ? null : ack.sha1Hex();
    }

    /** A new session starts or the player left: forget the acknowledgement. */
    public void forget(UUID player) {
        acks.remove(player);
    }
}
