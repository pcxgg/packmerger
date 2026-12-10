package sh.pcx.packmerger.bungee;

import net.md_5.bungee.api.connection.ProxiedPlayer;
import net.md_5.bungee.api.connection.Server;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiConsumer;

/**
 * When the BungeeCord plugin talks to a player's backend (the OFFER and the handshake ACK):
 * only once the backend has the player in play.
 *
 * <p>BungeeCord fires {@code ServerSwitchEvent} as soon as the backend accepts the login. For
 * 1.20.2+ clients that is the start of the backend's configuration phase, not its end: the
 * backend sends its Login (play) packet when configuration is over, and that is when BungeeCord
 * fires {@code ServerConnectedEvent}. A plugin message that reaches a Paper backend during
 * configuration goes to the listener's {@code PlayerConnection} overload and never to the
 * {@code Player} one PackMerger listens on, so it is lost: without the OFFER the player gets no
 * pack from the proxy, and without the ACK a backend with {@code distribution.proxy-handshake}
 * sends its own pack as well. Timing the message from the switch with a fixed delay lost it
 * whenever configuration took longer than the delay.</p>
 *
 * <p>So the delivery is scheduled from {@code ServerConnectedEvent} (for older clients it fires
 * just before the switch, with the backend already in play), and sends to every online player
 * (a pack update, {@code /pmproxy reload}) skip a player whose current backend has not reached
 * that point: the scheduled delivery covers them once it has.</p>
 */
final class BackendDelivery {

    /** Delay after the backend's Login before talking to it, so the player has finished joining it. */
    static final long DELAY_MILLIS = 1000L;

    /** Runs a task once, after a delay. */
    interface Scheduler {
        void schedule(Runnable task, long delayMillis);
    }

    private final Scheduler scheduler;
    private final BiConsumer<ProxiedPlayer, Server> deliver;
    /** The backend each player is known to be in play on (its ServerConnectedEvent has fired). */
    private final Map<UUID, String> inPlay = new ConcurrentHashMap<>();

    BackendDelivery(Scheduler scheduler, BiConsumer<ProxiedPlayer, Server> deliver) {
        this.scheduler = scheduler;
        this.deliver = deliver;
    }

    /** {@code ServerConnectedEvent}: {@code server} has the player in play. */
    void onServerConnected(ProxiedPlayer player, Server server) {
        String name = server.getInfo().getName();
        inPlay.put(player.getUniqueId(), name);
        scheduler.schedule(() -> {
            Server current = player.getServer();
            if (!player.isConnected() || current == null || !current.getInfo().getName().equals(name)) return;
            deliver.accept(player, current);
        }, DELAY_MILLIS);
    }

    /**
     * Delivers to {@code player}'s current backend now, if it has the player in play; otherwise
     * the delivery scheduled by {@link #onServerConnected} does it.
     */
    void deliverNow(ProxiedPlayer player) {
        Server current = player.getServer();
        if (current == null || !current.getInfo().getName().equals(inPlay.get(player.getUniqueId()))) return;
        deliver.accept(player, current);
    }

    /** The player left the proxy. */
    void forget(UUID player) {
        inPlay.remove(player);
    }
}
