package sh.pcx.packmerger.platform.spigot;

import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitTask;
import sh.pcx.packmerger.platform.Scheduler;

import java.util.concurrent.TimeUnit;

/**
 * {@link Scheduler} on Spigot's {@code BukkitScheduler}: one main thread owns every
 * player, so the global and per-player variants both run there. Async delays are
 * converted to ticks (50 ms, at least one). Once PackMerger is disabled nothing is
 * scheduled (Spigot would throw): global tasks are dropped and player tasks report that
 * they will not run.
 */
final class SpigotScheduler implements Scheduler {

    private final Plugin plugin;

    SpigotScheduler(Plugin plugin) {
        this.plugin = plugin;
    }

    /** Converts a duration to server ticks, rounding up and never below one tick. */
    static long ticks(long amount, TimeUnit unit) {
        long ms = unit.toMillis(amount);
        return Math.max(1, (ms + 49) / 50);
    }

    private static Task wrap(BukkitTask task) {
        return task::cancel;
    }

    @Override
    public Task runAsync(Runnable task) {
        return wrap(Bukkit.getScheduler().runTaskAsynchronously(plugin, task));
    }

    @Override
    public Task runAsyncLater(Runnable task, long delay, TimeUnit unit) {
        return wrap(Bukkit.getScheduler().runTaskLaterAsynchronously(plugin, task, ticks(delay, unit)));
    }

    @Override
    public Task runAsyncAtFixedRate(Runnable task, long initialDelay, long period, TimeUnit unit) {
        return wrap(Bukkit.getScheduler().runTaskTimerAsynchronously(plugin, task,
                ticks(initialDelay, unit), ticks(period, unit)));
    }

    @Override
    public void runGlobal(Runnable task) {
        if (!plugin.isEnabled()) return;
        Bukkit.getScheduler().runTask(plugin, task);
    }

    @Override
    public boolean runForPlayer(Player player, Runnable task) {
        if (!player.isOnline() || !plugin.isEnabled()) return false;
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (player.isOnline()) task.run();
        });
        return true;
    }

    @Override
    public Task runForPlayerLater(Player player, Runnable task, Runnable retired, long delayTicks) {
        if (!player.isOnline() || !plugin.isEnabled()) return null;
        return wrap(Bukkit.getScheduler().runTaskLater(plugin, () -> {
            if (player.isOnline()) {
                task.run();
            } else if (retired != null) {
                retired.run();
            }
        }, Math.max(1, delayTicks)));
    }

    @Override
    public boolean isOwnedByCurrentThread(Player player) {
        return Bukkit.isPrimaryThread();
    }

    @Override
    public void cancelAll() {
        Bukkit.getScheduler().cancelTasks(plugin);
    }
}
