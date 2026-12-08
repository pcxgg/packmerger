package sh.pcx.packmerger.testkit;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.entity.PlayerMock;
import sh.pcx.packmerger.platform.Scheduler;

/**
 * Test kit: the rules of {@link Scheduler}, checked against every implementation (the Paper/Folia
 * one and the Spigot one). Subclasses supply the implementation.
 *
 * <p>PackMerger's port of the template's contract. PackMerger's {@code Scheduler} has no delayed
 * or repeating global task and no immediate entity task with a retired callback, and tells the
 * caller that a player task will not run by returning {@code false} or {@code null} instead of
 * an empty handle; each rule is checked through the calls PackMerger has.
 */
public abstract class SchedulerContract {

    protected ServerMock server;
    protected Plugin plugin;
    protected Scheduler scheduler;
    private final List<String> ran = new CopyOnWriteArrayList<>();

    protected abstract Scheduler create(Plugin plugin);

    @BeforeEach
    void setUp() {
        server = MockBukkit.mock();
        plugin = MockBukkit.createMockPlugin();
        scheduler = create(plugin);
    }

    @AfterEach
    void tearDown() {
        MockBukkit.unmock();
    }

    /** Ticks until {@code count} tasks ran or a second passed (async tasks run on other threads). */
    private void awaitRan(int count) throws InterruptedException {
        for (int i = 0; i < 200 && ran.size() < count; i++) {
            server.getScheduler().performOneTick();
            Thread.sleep(5);
        }
    }

    @Test
    public void globalTasksRunOnALaterTick() {
        scheduler.runGlobal(() -> ran.add("now"));
        assertEquals(List.of(), ran, "never inline");

        server.getScheduler().performOneTick();
        assertEquals(List.of("now"), ran);
    }

    @Test
    public void aDelayBelowOneRunsNextTick() {
        PlayerMock player = server.addPlayer();
        scheduler.runForPlayerLater(player, () -> ran.add("zero"), null, 0);
        assertEquals(List.of(), ran, "never inline");
        server.getScheduler().performOneTick();
        assertEquals(List.of("zero"), ran);
    }

    @Test
    public void timersRepeatUntilCancelled() throws InterruptedException {
        Scheduler.Task timer = scheduler.runAsyncAtFixedRate(() -> ran.add("tick"), 50, 50, TimeUnit.MILLISECONDS);
        awaitRan(3);
        assertTrue(ran.size() >= 3, "ran " + ran.size() + " times");
        timer.cancel();
        // A run already started when it was cancelled may still finish.
        server.getScheduler().performTicks(2);
        Thread.sleep(20);
        int stopped = ran.size();
        server.getScheduler().performTicks(10);
        Thread.sleep(100);
        assertEquals(stopped, ran.size(), "it ran on after cancel()");
    }

    @Test
    public void playerTasksRunForAnOnlinePlayer() {
        PlayerMock player = server.addPlayer();
        assertTrue(scheduler.runForPlayer(player, () -> ran.add("now")));
        assertNotNull(scheduler.runForPlayerLater(player, () -> ran.add("later"), () -> ran.add("retired"), 3));
        server.getScheduler().performTicks(3);
        assertEquals(List.of("now", "later"), ran);
    }

    @Test
    public void playerTasksRetireWhenThePlayerLeft() {
        PlayerMock player = server.addPlayer();
        scheduler.runForPlayer(player, () -> ran.add("now"));
        scheduler.runForPlayerLater(player, () -> ran.add("later"), () -> ran.add("retired"), 2);
        player.disconnect();
        server.getScheduler().performTicks(3);
        assertEquals(List.of("retired"), ran);
    }

    @Test
    public void aPlayerWhoIsGoneIsToldToTheCaller() {
        PlayerMock player = server.addPlayer();
        player.disconnect();
        assertFalse(scheduler.runForPlayer(player, () -> ran.add("now")));
        assertNull(scheduler.runForPlayerLater(player, () -> ran.add("later"), () -> ran.add("retired"), 2));
        server.getScheduler().performTicks(3);
        assertEquals(List.of(), ran);
    }

    @Test
    public void cancelledTasksDoNotRun() throws InterruptedException {
        PlayerMock player = server.addPlayer();
        scheduler.runForPlayerLater(player, () -> ran.add("player"), null, 2).cancel();
        scheduler.runAsyncLater(() -> ran.add("async"), 50, TimeUnit.MILLISECONDS).cancel();
        server.getScheduler().performTicks(5);
        Thread.sleep(100);
        server.getScheduler().performTicks(5);
        assertEquals(List.of(), ran);
    }

    @Test
    public void cancelAllStopsEverything() throws InterruptedException {
        PlayerMock player = server.addPlayer();
        scheduler.runGlobal(() -> ran.add("global"));
        scheduler.runAsyncLater(() -> ran.add("async"), 50, TimeUnit.MILLISECONDS);
        scheduler.runAsyncAtFixedRate(() -> ran.add("timer"), 50, 50, TimeUnit.MILLISECONDS);
        scheduler.runForPlayer(player, () -> ran.add("player"));
        scheduler.runForPlayerLater(player, () -> ran.add("player later"), null, 2);
        scheduler.cancelAll();
        server.getScheduler().performTicks(5);
        Thread.sleep(150);
        server.getScheduler().performTicks(5);
        assertEquals(List.of(), ran);
    }

    @Test
    public void asyncTasksRunOffTheMainThread() throws InterruptedException {
        CountDownLatch done = new CountDownLatch(1);
        Thread main = Thread.currentThread();
        boolean[] offMain = new boolean[1];
        scheduler.runAsync(() -> {
            offMain[0] = Thread.currentThread() != main;
            done.countDown();
        });
        for (int i = 0; i < 100 && done.getCount() > 0; i++) {
            server.getScheduler().performOneTick();
            done.await(10, TimeUnit.MILLISECONDS);
        }
        assertTrue(done.await(1, TimeUnit.SECONDS));
        assertTrue(offMain[0]);
    }

    @Test
    public void nothingIsScheduledOnceThePluginIsDisabled() {
        server.getPluginManager().disablePlugin(plugin);
        PlayerMock player = server.addPlayer();
        assertDoesNotThrow(() -> scheduler.runGlobal(() -> ran.add("global")));
        assertFalse(assertDoesNotThrow(() -> scheduler.runForPlayer(player, () -> ran.add("player"))),
                "the caller is told the task will not run");
        assertNull(assertDoesNotThrow(() -> scheduler.runForPlayerLater(player, () -> ran.add("later"), null, 1)),
                "the caller is told the task will not run");
        server.getScheduler().performTicks(2);
        assertEquals(List.of(), ran);
    }
}
