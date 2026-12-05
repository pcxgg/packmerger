package sh.pcx.packmerger.platform.paper;

import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import sh.pcx.packmerger.platform.Scheduler;

import java.util.concurrent.TimeUnit;

/**
 * {@link Scheduler} on Paper's region-aware schedulers, which Folia requires and Paper
 * also provides: async, global region and per-entity. {@code BukkitScheduler} is never
 * used (it throws on Folia).
 */
final class PaperScheduler implements Scheduler {

    private final Plugin plugin;

    PaperScheduler(Plugin plugin) {
        this.plugin = plugin;
    }

    private static Task wrap(ScheduledTask task) {
        return task == null ? null : task::cancel;
    }

    @Override
    public Task runAsync(Runnable task) {
        return wrap(Bukkit.getAsyncScheduler().runNow(plugin, t -> task.run()));
    }

    @Override
    public Task runAsyncLater(Runnable task, long delay, TimeUnit unit) {
        // The async scheduler rejects a zero delay.
        if (delay <= 0) return runAsync(task);
        return wrap(Bukkit.getAsyncScheduler().runDelayed(plugin, t -> task.run(), delay, unit));
    }

    @Override
    public Task runAsyncAtFixedRate(Runnable task, long initialDelay, long period, TimeUnit unit) {
        return wrap(Bukkit.getAsyncScheduler().runAtFixedRate(plugin, t -> task.run(),
                Math.max(1, initialDelay), period, unit));
    }

    @Override
    public void runGlobal(Runnable task) {
        Bukkit.getGlobalRegionScheduler().run(plugin, t -> task.run());
    }

    @Override
    public boolean runForPlayer(Player player, Runnable task) {
        return player.getScheduler().run(plugin, t -> task.run(), null) != null;
    }

    @Override
    public Task runForPlayerLater(Player player, Runnable task, Runnable retired, long delayTicks) {
        return wrap(player.getScheduler().runDelayed(plugin, t -> task.run(), retired, Math.max(1, delayTicks)));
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
