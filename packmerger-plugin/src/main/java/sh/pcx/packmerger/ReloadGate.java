package sh.pcx.packmerger;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Runs {@code /pm reload} off the main thread, one at a time.
 *
 * <p>A reload re-reads the config, restarts the self-host HTTP server and re-fetches
 * remote packs, all of which can block on disk or the network. It used to run on the
 * main thread inside the command. The gate hands the work to an executor (the async
 * scheduler) and refuses a second reload while one runs, so two reloads can never
 * re-initialise the providers at the same time.</p>
 */
final class ReloadGate {

    private final AtomicBoolean running = new AtomicBoolean(false);

    /**
     * Starts {@code work} on {@code executor} unless a reload is already running.
     *
     * @return {@code null} if a reload is already running (nothing was started), otherwise
     *         a future that completes when {@code work} finished, exceptionally if it threw.
     *         The gate is open again before the future completes, so a follow-up step
     *         chained on it sees no reload running.
     */
    CompletableFuture<Void> submit(Executor executor, Runnable work) {
        if (!running.compareAndSet(false, true)) return null;
        CompletableFuture<Void> done = new CompletableFuture<>();
        try {
            executor.execute(() -> {
                Throwable failure = null;
                try {
                    work.run();
                } catch (Throwable t) {
                    failure = t;
                }
                running.set(false);
                if (failure == null) done.complete(null);
                else done.completeExceptionally(failure);
            });
        } catch (RuntimeException e) {
            // The executor refused the task (plugin disabling): nothing is running.
            running.set(false);
            throw e;
        }
        return done;
    }

    /** @return {@code true} while a reload runs */
    boolean isRunning() {
        return running.get();
    }
}
