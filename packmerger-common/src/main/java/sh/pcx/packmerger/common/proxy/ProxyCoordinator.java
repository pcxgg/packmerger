package sh.pcx.packmerger.common.proxy;

import sh.pcx.packmerger.common.PackInfo;
import sh.pcx.packmerger.common.PackMessage;
import sh.pcx.packmerger.common.PackMessaging;
import sh.pcx.packmerger.common.PackVariant;

import java.io.IOException;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Platform-independent core of the proxy plugins (Velocity and BungeeCord).
 *
 * <p>It decides which backend messages to accept (signature, replay, {@code accept-from}),
 * remembers the accepted packs in {@link ProxyState} (persisted), and decides which pack a
 * player should be offered and when, so each player is offered a given pack once per
 * session and gets updates in place under the single {@link #PACK_ID}.</p>
 *
 * <p>The platform adapters only translate events: login, server connect, quit, plugin
 * messages, and "offer this pack to that player".</p>
 */
public final class ProxyCoordinator {

    /**
     * The resource-pack UUID the proxy offers its pack under (stable, so updates replace it).
     * Backends in the network send their own pack under the same id.
     */
    public static final UUID PACK_ID = PackMessaging.NETWORK_PACK_ID;

    /** Source name recorded for the pack from config.properties. */
    public static final String CONFIG_SOURCE = "config.properties";

    /** Logging sink, so this class stays free of slf4j/java.util.logging choices. */
    public interface Log {
        void info(String message);

        void warn(String message);
    }

    /**
     * Outcome of a backend message.
     *
     * @param accepted whether the message was stored
     * @param changed  whether a pack someone is offered changed (re-offer to online players)
     * @param detail   what happened, for the log
     */
    public record Result(boolean accepted, boolean changed, String detail) {}

    private volatile ProxySettings settings;
    private final Path stateFile;
    private final Log log;
    private ProxyState state = new ProxyState();

    /** Player -> {@link #offerKey} of the pack last offered in this session. */
    private final Map<UUID, String> offered = new ConcurrentHashMap<>();
    /** Pairs of servers already warned about publishing competing network packs. */
    private final Set<String> conflictWarned = new HashSet<>();
    private final Set<String> rejectWarned = new HashSet<>();

    public ProxyCoordinator(ProxySettings settings, Path dataDir, Log log) {
        this.settings = settings;
        this.stateFile = dataDir.resolve(ProxyState.FILE_NAME);
        this.log = log;
    }

    public ProxySettings settings() {
        return settings;
    }

    /**
     * Loads the persisted state and applies config.properties: an edited {@code url}/{@code sha1}
     * takes over, an unchanged one does not override a pack a backend pushed later.
     */
    public synchronized void start() {
        try {
            state = ProxyState.load(stateFile);
        } catch (IOException | RuntimeException e) {
            log.warn("could not read " + stateFile + " (" + e.getMessage() + "); starting without a remembered pack");
            state = new ProxyState();
        }
        applyConfiguredPack();
        if (!settings.hasSecret()) {
            log.warn("no 'secret' set in " + ProxySettings.FILE_NAME + ": pack messages are not "
                    + "authenticated, so any backend (or anyone who can run a backend behind this proxy) "
                    + "can replace the pack. Set the same secret here and as distribution.proxy-secret "
                    + "on the backends.");
        }
    }

    /**
     * Applies re-read settings (the {@code reload} command) without a restart: the remembered
     * packs and which player was offered what are kept, an edited {@code url}/{@code sha1}
     * takes over as on a start.
     *
     * @return {@code true} if the pack someone is offered may have changed (re-offer to
     *         online players when {@code resend-on-update} is on)
     */
    public synchronized boolean reload(ProxySettings newSettings) {
        PackInfo before = networkPack();
        ProxySettings.Mode modeBefore = settings.mode();
        settings = newSettings;
        applyConfiguredPack();
        conflictWarned.clear();
        rejectWarned.clear();
        PackInfo after = networkPack();
        boolean networkChanged = before == null ? after != null
                : after == null || !offerKey(before).equals(offerKey(after));
        return networkChanged || modeBefore != newSettings.mode();
    }

    /** Takes the {@code url}/{@code sha1} of config.properties over when they were edited. */
    private void applyConfiguredPack() {
        PackInfo configured = settings.staticPack();
        String fingerprint = key(configured);
        boolean configEdited = !Objects.equals(fingerprint, state.configFingerprint);
        if (configured.hasUrl() && (configEdited || state.network == null)) {
            state.network = new ProxyState.Entry(configured, 0L, CONFIG_SOURCE);
        }
        state.configFingerprint = fingerprint;
        save();
    }

    /** @return the network pack (NETWORK mode, or the fallback in PER_SERVER mode), or {@code null} */
    public synchronized PackInfo networkPack() {
        if (settings.mode() == ProxySettings.Mode.PER_SERVER) {
            return settings.staticPack().hasUrl() ? settings.staticPack() : null;
        }
        return state.network == null ? null : state.network.pack();
    }

    /** @return where the network pack came from, for the startup log */
    public synchronized String networkSource() {
        return state.network == null ? null : state.network.source();
    }

    /** @return the pack a player on {@code server} should have, or {@code null} for none */
    public PackInfo packFor(String server) {
        return packFor(server, -1);
    }

    /**
     * @param protocol the client's protocol number, or negative when unknown
     * @return the pack (or the per-client-version variant of it a backend published) a
     *         player of {@code protocol} on {@code server} should have, or {@code null} for none
     */
    public synchronized PackInfo packFor(String server, int protocol) {
        ProxyState.Entry e = entryFor(server);
        return e == null ? null : e.packFor(protocol);
    }

    private ProxyState.Entry entryFor(String server) {
        if (settings.mode() == ProxySettings.Mode.PER_SERVER) {
            if (server == null) return null;
            ProxyState.Entry e = state.servers.get(server);
            if (e != null) return e;
            PackInfo fallback = networkPack();
            return fallback == null ? null : new ProxyState.Entry(fallback, 0L, CONFIG_SOURCE);
        }
        return state.network;
    }

    /**
     * Handles a {@link PackMessaging#CHANNEL} message a backend sent.
     *
     * @param server the proxy's name for the backend it came through (trusted, unlike the
     *               name inside the message)
     */
    public synchronized Result onBackendMessage(String server, byte[] data) {
        PackMessaging.Decoded decoded;
        try {
            decoded = PackMessaging.decode(data, settings.secret());
        } catch (PackMessaging.ProtocolMismatchException e) {
            return reject(server, e.getMessage());
        } catch (IllegalArgumentException e) {
            return reject(server, "malformed message (" + e.getMessage() + ")");
        }
        PackMessage msg = decoded.message();
        if (msg.kind() != PackMessage.Kind.PUBLISH) {
            return reject(server, "unexpected " + msg.kind() + " message");
        }
        if (!decoded.auth().acceptable(settings.hasSecret())) {
            return reject(server, decoded.auth().rejectionReason());
        }
        if (decoded.auth() == PackMessaging.Auth.NOT_CHECKED) {
            warnOnce("unchecked:" + server, "pack messages from " + server + " are signed, but this proxy has "
                    + "no secret to check them; set secret in " + ProxySettings.FILE_NAME);
        }
        if (!msg.pack().hasUrl()) {
            return reject(server, "the message has no pack URL");
        }
        if (settings.mode() == ProxySettings.Mode.NETWORK && !settings.acceptFrom().isEmpty()
                && !settings.acceptFrom().contains(server)) {
            return reject(server, "'" + server + "' is not listed in accept-from");
        }
        ProxyState.Entry previousForServer = state.servers.get(server);
        boolean legacy = decoded.auth() == PackMessaging.Auth.LEGACY;
        if (!legacy && previousForServer != null && msg.timestamp() < previousForServer.timestamp()) {
            return reject(server, "older than the pack it already published (replayed or out-of-order message)");
        }

        ProxyState.Entry entry = new ProxyState.Entry(msg.pack(), msg.timestamp(), server, msg.variants());
        boolean changed;
        if (settings.mode() == ProxySettings.Mode.NETWORK) {
            ProxyState.Entry previous = state.network;
            changed = previous == null || !entryKey(previous).equals(entryKey(entry));
            if (changed && previous != null && settings.acceptFrom().isEmpty()
                    && !previous.source().equals(server) && !CONFIG_SOURCE.equals(previous.source())) {
                String pair = previous.source() + "|" + server;
                if (conflictWarned.add(pair)) {
                    log.warn("backends '" + previous.source() + "' and '" + server + "' both publish a pack, but "
                            + "network mode offers only one (the latest). Set accept-from=<server> in "
                            + ProxySettings.FILE_NAME + ", or mode=per-server.");
                }
            }
            state.network = entry;
        } else {
            changed = previousForServer == null || !entryKey(previousForServer).equals(entryKey(entry));
        }
        state.servers.put(server, entry);
        save();
        String detail = (changed ? "pack updated from " : "same pack from ") + server + " -> " + msg.pack().url();
        return new Result(true, changed, detail);
    }

    /**
     * The pack to offer {@code player} now, or {@code null} if they already have it (or
     * there is none). Marks it as offered, so call it only when you will send it.
     *
     * @param server the backend the player is on, or {@code null} right after login
     */
    public PackInfo nextOffer(UUID player, String server) {
        return nextOffer(player, server, -1);
    }

    /**
     * {@link #nextOffer(UUID, String)} for a client of {@code protocol}: the per-client-version
     * variant a backend published for it, if any.
     */
    public PackInfo nextOffer(UUID player, String server, int protocol) {
        PackInfo pack = packFor(server, protocol);
        if (pack == null || !pack.hasUrl()) return null;
        String key = offerKey(pack);
        String previous = offered.put(player, key);
        return key.equals(previous) ? null : pack;
    }

    /** Forgets a player's session (the client drops server packs on disconnect). */
    public void forget(UUID player) {
        offered.remove(player);
    }

    /**
     * Builds a signed OFFER for a backend to send on the proxy's behalf (BungeeCord), or
     * {@code null} if no secret is set (backends refuse unsigned offers).
     */
    public byte[] offerPayload(UUID player, String server, PackInfo pack) {
        if (!settings.hasSecret()) return null;
        return PackMessaging.encode(PackMessage.offer(server, System.currentTimeMillis(), pack, player,
                PACK_ID, settings.required(), settings.prompt()), settings.secret());
    }

    /**
     * Builds a signed ACK telling the backend {@code server} that the proxy delivers
     * {@code pack} to {@code player} ({@code distribution.proxy-handshake} on the backend
     * then skips its own send of that pack), or {@code null} if no secret is set (backends
     * ignore unsigned acknowledgements).
     */
    public byte[] ackPayload(UUID player, String server, PackInfo pack) {
        ProxySettings s = settings;
        if (!s.hasSecret() || pack == null || !pack.hasUrl()) return null;
        return PackMessaging.encode(PackMessage.ack(server, System.currentTimeMillis(), pack, player, PACK_ID),
                s.secret());
    }

    /** @return how many players were offered a pack in their current session */
    public int playersOffered() {
        return offered.size();
    }

    /**
     * The {@code status} command's lines.
     *
     * @param version the proxy plugin's version
     */
    public synchronized java.util.List<String> statusLines(String version) {
        ProxySettings s = settings;
        java.util.List<String> lines = new java.util.ArrayList<>();
        lines.add("PackMerger proxy " + version + " (message protocol v" + PackMessaging.VERSION + ")");
        lines.add("Mode: " + s.mode().key() + (s.mode() == ProxySettings.Mode.NETWORK && !s.acceptFrom().isEmpty()
                ? " (accept-from " + String.join(", ", new java.util.TreeSet<>(s.acceptFrom())) + ")" : ""));
        lines.add("Secret: " + (s.hasSecret() ? "set (messages signed, handshake acknowledgements sent)"
                : "NOT SET (messages unauthenticated, no handshake acknowledgements)"));
        lines.add("Required: " + s.required() + ", resend-on-update: " + s.resendOnUpdate());
        if (s.mode() == ProxySettings.Mode.NETWORK) {
            lines.add("Network pack: " + describe(state.network));
        } else {
            PackInfo fallback = networkPack();
            lines.add("Fallback pack (url=): " + (fallback == null ? "none" : fallback.url()));
        }
        if (state.servers.isEmpty()) {
            lines.add("Backends: none has published a pack yet");
        } else {
            state.servers.forEach((name, e) -> lines.add("Backend " + name + ": " + describe(e)));
        }
        lines.add("Players offered a pack this session: " + offered.size());
        return lines;
    }

    private static String describe(ProxyState.Entry e) {
        if (e == null || !e.pack().hasUrl()) return "none";
        String sha = e.pack().hasHash() ? e.pack().sha1Hex() : "no SHA-1";
        String when = e.timestamp() > 0 ? ", published " + java.time.Instant.ofEpochMilli(e.timestamp()) : "";
        String variants = e.variants().isEmpty() ? "" : ", " + e.variants().size() + " client-version variant(s)";
        return e.pack().url() + " (" + sha + ", from " + e.source() + when + variants + ")";
    }

    private Result reject(String server, String reason) {
        warnOnce("reject:" + server + ":" + reason, "ignored a pack message from " + server + ": " + reason);
        return new Result(false, false, reason);
    }

    private void warnOnce(String key, String message) {
        if (rejectWarned.add(key)) log.warn(message);
    }

    private void save() {
        try {
            state.save(stateFile);
        } catch (IOException e) {
            log.warn("could not save " + stateFile + " (" + e.getMessage() + "); the pack is not remembered "
                    + "across a proxy restart");
        }
    }

    /**
     * What decides whether a player needs a pack (again): its SHA-1, or its URL when it has
     * none. A new URL for the same bytes (a re-signed presigned URL, another host) is stored
     * and used for later offers, but players who already have that pack are not offered it
     * again.
     */
    static String offerKey(PackInfo pack) {
        String sha = pack.sha1Hex();
        return sha != null && !sha.isEmpty() ? "sha1:" + sha.toLowerCase(java.util.Locale.ROOT)
                : "url:" + (pack.url() == null ? "" : pack.url());
    }

    /** {@link #offerKey} of the main pack and of every variant: whether anyone's pack changed. */
    static String entryKey(ProxyState.Entry e) {
        StringBuilder sb = new StringBuilder(offerKey(e.pack()));
        for (PackVariant v : e.variants()) {
            sb.append('|').append(v.minProtocol()).append('-').append(v.maxProtocol()).append('=')
                    .append(offerKey(v.pack()));
        }
        return sb.toString();
    }

    /** {@code url|sha1}, the identity of the configured pack (config.properties edits). */
    static String key(PackInfo pack) {
        return (pack.url() == null ? "" : pack.url()) + "|" + (pack.sha1Hex() == null ? "" : pack.sha1Hex());
    }
}
