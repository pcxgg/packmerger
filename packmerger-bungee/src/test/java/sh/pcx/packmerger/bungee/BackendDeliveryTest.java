package sh.pcx.packmerger.bungee;

import net.md_5.bungee.api.config.ServerInfo;
import net.md_5.bungee.api.connection.ProxiedPlayer;
import net.md_5.bungee.api.connection.Server;
import net.md_5.bungee.api.event.ServerConnectedEvent;
import net.md_5.bungee.api.event.ServerSwitchEvent;
import net.md_5.bungee.event.EventHandler;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.PriorityQueue;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The BungeeCord plugin's OFFER and ACK reach the backend only once the backend has the player in
 * play. The fakes replay BungeeCord's order of events (build 2111, {@code ServerConnector}): for a
 * 1.20.2+ client the switch (and {@code ServerSwitchEvent}) happens at the backend's login success,
 * before its configuration phase, and {@code ServerConnectedEvent} when the backend's Login packet
 * arrives after configuration; for older clients {@code ServerConnectedEvent} fires just before the
 * switch. A backend drops channel messages while configuring, as Paper does for a plugin listening
 * per {@code Player}.
 */
class BackendDeliveryTest {

    private static final String CHANNEL = "packmerger:pack";

    /** A manual clock: tasks run when the test advances time past them. */
    private static final class Clock implements BackendDelivery.Scheduler {
        private record Task(long at, long seq, Runnable run) {}
        private final PriorityQueue<Task> tasks = new PriorityQueue<>(
                (a, b) -> a.at != b.at ? Long.compare(a.at, b.at) : Long.compare(a.seq, b.seq));
        private long now;
        private long seq;

        @Override
        public void schedule(Runnable task, long delayMillis) {
            tasks.add(new Task(now + delayMillis, seq++, task));
        }

        void advanceTo(long millis) {
            while (!tasks.isEmpty() && tasks.peek().at <= millis) {
                Task t = tasks.poll();
                now = t.at;
                t.run.run();
            }
            now = millis;
        }
    }

    /** A backend connection of one player: drops channel messages until it is in play. */
    private static final class Backend {
        final String name;
        boolean inPlay;
        final List<byte[]> received = new ArrayList<>();
        final List<byte[]> dropped = new ArrayList<>();
        final Server server;

        Backend(String name) {
            this.name = name;
            ServerInfo info = fake(ServerInfo.class, (m, args) -> switch (m.getName()) {
                case "getName" -> name;
                default -> throw new UnsupportedOperationException(m.getName());
            });
            this.server = fake(Server.class, (m, args) -> switch (m.getName()) {
                case "getInfo" -> info;
                case "sendData" -> {
                    assertEquals(CHANNEL, args[0]);
                    (inPlay ? received : dropped).add((byte[]) args[1]);
                    yield null;
                }
                default -> throw new UnsupportedOperationException(m.getName());
            });
        }
    }

    /** A player on the proxy; {@code server} is what {@code ProxiedPlayer#getServer} returns. */
    private static final class Player {
        final UUID id = UUID.randomUUID();
        Backend server;
        boolean connected = true;
        final ProxiedPlayer proxied = fake(ProxiedPlayer.class, (m, args) -> switch (m.getName()) {
            case "getUniqueId" -> id;
            case "getServer" -> server == null ? null : server.server;
            case "isConnected" -> connected;
            case "getName" -> "pm_test";
            default -> throw new UnsupportedOperationException(m.getName());
        });
    }

    private interface Handler {
        Object handle(Method m, Object[] args);
    }

    @SuppressWarnings("unchecked")
    private static <T> T fake(Class<T> type, Handler handler) {
        return (T) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (p, m, args) -> {
            if (m.getDeclaringClass() == Object.class) {
                return switch (m.getName()) {
                    case "hashCode" -> System.identityHashCode(p);
                    case "equals" -> p == args[0];
                    default -> type.getSimpleName();
                };
            }
            return handler.handle(m, args);
        });
    }

    private final Clock clock = new Clock();
    /** What the plugin's deliver does: the OFFER and the ACK, each a channel message. */
    private final BackendDelivery delivery = new BackendDelivery(clock, (player, server) -> {
        server.sendData(CHANNEL, new byte[]{'O'});
        server.sendData(CHANNEL, new byte[]{'A'});
    });

    /** BungeeCord, 1.20.2+ client: the switch at login success, configuration, then Login. */
    private void connectModern(Player player, Backend to, long configurationMillis, Runnable atSwitch) {
        player.server = to;          // ServerConnector.cutThrough: user.setServer(...)
        atSwitch.run();              // ... then ServerSwitchEvent
        clock.advanceTo(clock.now + configurationMillis);
        to.inPlay = true;            // the backend sends Login once configuration is over
        delivery.onServerConnected(player.proxied, to.server); // DownstreamBridge.handle(Login)
    }

    @Test
    void a_slow_configuration_on_a_switch_still_gets_the_offer_and_the_acknowledgement() {
        Player player = new Player();
        Backend lobby = new Backend("lobby");
        Backend survival = new Backend("survival");
        connectModern(player, lobby, 200, () -> {});
        clock.advanceTo(5_000);
        assertEquals(2, lobby.received.size());

        // The switch's configuration outlasts the old fixed delay after ServerSwitchEvent (1 s).
        connectModern(player, survival, 1_500, () -> {});
        clock.advanceTo(20_000);
        assertEquals(2, survival.received.size(), "the OFFER and the ACK reach survival in play");
        assertEquals(0, survival.dropped.size(), "nothing was sent while survival was configuring");
    }

    @Test
    void timed_from_the_switch_the_messages_are_lost_when_configuration_outlasts_the_delay() {
        // The 1.4.0-dev wiring, kept as the reproduction: deliver one delay after ServerSwitchEvent.
        Player player = new Player();
        Backend survival = new Backend("survival");
        BackendDelivery fromSwitch = new BackendDelivery(clock, (p, s) -> s.sendData(CHANNEL, new byte[]{'A'}));
        player.server = survival;
        fromSwitch.onServerConnected(player.proxied, survival.server); // scheduled at the switch
        clock.advanceTo(1_500);
        survival.inPlay = true;
        clock.advanceTo(20_000);
        assertEquals(0, survival.received.size());
        assertEquals(1, survival.dropped.size(), "the ACK reached survival while it was configuring");
    }

    @Test
    void an_older_client_gets_it_on_the_new_backend_although_the_event_precedes_the_switch() {
        Player player = new Player();
        Backend lobby = new Backend("lobby");
        Backend survival = new Backend("survival");
        lobby.inPlay = true;
        player.server = lobby;
        survival.inPlay = true;      // no configuration phase before 1.20.2
        delivery.onServerConnected(player.proxied, survival.server); // ServerConnector.handle(Login)
        player.server = survival;    // then cutThrough
        clock.advanceTo(5_000);
        assertEquals(2, survival.received.size());
        assertEquals(0, lobby.received.size());
    }

    @Test
    void a_player_who_moved_on_or_left_before_the_delay_gets_nothing_from_it() {
        Player player = new Player();
        Backend lobby = new Backend("lobby");
        Backend survival = new Backend("survival");
        lobby.inPlay = true;
        survival.inPlay = true;
        player.server = lobby;
        delivery.onServerConnected(player.proxied, lobby.server);
        player.server = survival;    // moved on within the delay: survival's own event delivers
        clock.advanceTo(5_000);
        assertEquals(0, lobby.received.size());

        delivery.onServerConnected(player.proxied, survival.server);
        player.connected = false;
        clock.advanceTo(10_000);
        assertEquals(0, survival.received.size());
    }

    @Test
    void an_update_while_the_player_configures_on_a_new_backend_waits_for_it() {
        Player player = new Player();
        Backend lobby = new Backend("lobby");
        Backend survival = new Backend("survival");
        connectModern(player, lobby, 200, () -> {});
        clock.advanceTo(5_000);
        lobby.received.clear();

        connectModern(player, survival, 1_500, () -> delivery.deliverNow(player.proxied));
        assertEquals(0, survival.dropped.size(), "no resend into the configuration phase");
        assertEquals(0, lobby.received.size(), "nor to the backend the player left");
        clock.advanceTo(20_000);
        assertEquals(2, survival.received.size(), "the delivery after Login carries it");

        delivery.deliverNow(player.proxied); // in play: sent right away
        assertEquals(4, survival.received.size());
        delivery.forget(player.id);
        delivery.deliverNow(player.proxied);
        assertEquals(4, survival.received.size());
    }

    @Test
    void the_plugin_listens_for_server_connected_not_server_switch() {
        List<Class<?>> events = Arrays.stream(PackMergerBungee.class.getDeclaredMethods())
                .filter(m -> m.isAnnotationPresent(EventHandler.class))
                .map(m -> m.getParameterTypes()[0])
                .toList();
        assertTrue(events.contains(ServerConnectedEvent.class), events.toString());
        assertFalse(events.contains(ServerSwitchEvent.class), events.toString());
    }
}
