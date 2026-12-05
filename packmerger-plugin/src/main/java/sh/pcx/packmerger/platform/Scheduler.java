package sh.pcx.packmerger.platform;

import org.bukkit.entity.Player;

import java.util.concurrent.TimeUnit;

/**
 * The scheduling PackMerger needs, on top of Paper/Folia's region-aware schedulers or
 * Spigot's {@code BukkitScheduler}.
 *
 * <ul>
 *   <li>Async tasks run off every game thread: disk and network work.</li>
 *   <li>{@link #runGlobal} runs on the global region (Folia) or the main thread.</li>
 *   <li>{@link #runForPlayer} runs on the thread that owns the player: that player's region
 *       on Folia, the main thread elsewhere. Every Bukkit call on a player goes there.</li>
 * </ul>
 */
public interface Scheduler {

    /** A scheduled task that can still be cancelled. */
    interface Task {
        void cancel();
    }

    Task runAsync(Runnable task);

    Task runAsyncLater(Runnable task, long delay, TimeUnit unit);

    Task runAsyncAtFixedRate(Runnable task, long initialDelay, long period, TimeUnit unit);

    /** Runs on the global region / main thread, on the next tick. */
    void runGlobal(Runnable task);

    /**
     * Runs on the player's thread on the next tick.
     *
     * @return {@code false} if the player is gone (logged out) and the task will not run
     */
    boolean runForPlayer(Player player, Runnable task);

    /**
     * Runs on the player's thread after {@code delayTicks} ticks (at least 1).
     *
     * @param retired run instead of {@code task} if the player logs out first; may be {@code null}
     * @return the task, or {@code null} if the player is already gone
     */
    Task runForPlayerLater(Player player, Runnable task, Runnable retired, long delayTicks);

    /** @return {@code true} if the current thread may touch the player right now */
    boolean isOwnedByCurrentThread(Player player);

    /** Cancels every task PackMerger scheduled (on disable). */
    void cancelAll();
}
