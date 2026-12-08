package sh.pcx.packmerger.platform.paper;

import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import sh.pcx.packmerger.platform.Scheduler;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * {@link Scheduler} on Paper's region-aware schedulers, which Folia requires and Paper
 * also provides: async, global region and per-entity. {@code BukkitScheduler} is never
 * used (it throws on Folia).
 *
 * <p>The same rules as on Spigot: a player who left counts as gone even where the server has
 * not retired the player's scheduler yet, and once PackMerger is disabled nothing is scheduled
 * (the server would throw): global tasks are dropped and player tasks report that they will
 * not run.</p>
 */
final class PaperScheduler implements Scheduler {

    private final Plugin plugin;

    PaperScheduler(Plugin plugin) {
        this.plugin = plugin;
    }

    /**
     * Schedules {@code task} through {@code submit}; null when the server refused it. The task checks
     * its own cancelled flag before it runs, so a cancelled task never runs even where the server's
     * cancel is late or not available.
     */
    private static Task schedule(Runnable task, Function<Consumer<ScheduledTask>, ScheduledTask> submit) {
        AtomicBoolean cancelled = new AtomicBoolean();
        ScheduledTask scheduled = submit.apply(t -> {
            if (!cancelled.get()) task.run();
        });
        if (scheduled == null) return null;
        return () -> {
            cancelled.set(true);
            try {
                scheduled.cancel();
            } catch (RuntimeException e) {
                // Some implementations cannot cancel; the flag keeps the task from running.
            }
        };
    }

    @Override
    public Task runAsync(Runnable task) {
        return schedule(task, body -> Bukkit.getAsyncScheduler().runNow(plugin, body));
    }

    @Override
    public Task runAsyncLater(Runnable task, long delay, TimeUnit unit) {
        // The async scheduler rejects a zero delay.
        if (delay <= 0) return runAsync(task);
        return schedule(task, body -> Bukkit.getAsyncScheduler().runDelayed(plugin, body, delay, unit));
    }

    @Override
    public Task runAsyncAtFixedRate(Runnable task, long initialDelay, long period, TimeUnit unit) {
        return schedule(task, body -> Bukkit.getAsyncScheduler().runAtFixedRate(plugin, body,
                Math.max(1, initialDelay), period, unit));
    }

    @Override
    public void runGlobal(Runnable task) {
        if (!plugin.isEnabled()) return;
        Bukkit.getGlobalRegionScheduler().run(plugin, t -> task.run());
    }

    @Override
    public boolean runForPlayer(Player player, Runnable task) {
        if (!player.isOnline() || !plugin.isEnabled()) return false;
        return player.getScheduler().run(plugin, t -> {
            if (player.isOnline()) task.run();
        }, null) != null;
    }

    @Override
    public Task runForPlayerLater(Player player, Runnable task, Runnable retired, long delayTicks) {
        if (!player.isOnline() || !plugin.isEnabled()) return null;
        return schedule(() -> {
            if (player.isOnline()) {
                task.run();
            } else if (retired != null) {
                retired.run();
            }
        }, body -> player.getScheduler().runDelayed(plugin, body, retired, Math.max(1, delayTicks)));
    }

    @Override
    public boolean isOwnedByCurrentThread(Player player) {
        return Bukkit.isOwnedByCurrentRegion(player);
    }

    @Override
    public void cancelAll() {
        // The global-region and entity schedulers cancel a disabled plugin's tasks themselves.
        Bukkit.getAsyncScheduler().cancelTasks(plugin);
    }
}
