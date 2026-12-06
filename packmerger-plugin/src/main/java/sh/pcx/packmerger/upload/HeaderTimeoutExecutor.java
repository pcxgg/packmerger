package sh.pcx.packmerger.upload;

import com.sun.net.httpserver.Filter;
import com.sun.net.httpserver.HttpExchange;

import java.io.IOException;
import java.time.Duration;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * Closes connections whose client is too slow sending the request line and headers (a
 * "slowloris" client), which would otherwise hold a self-host pool thread indefinitely.
 *
 * <p>The JDK {@code HttpServer} reads a request's line and headers on the executor
 * thread that runs the exchange, with a blocking read and no time limit of its own
 * (its {@code sun.net.httpserver.maxReqTime} limit is a JVM-wide system property, read
 * once for every {@code HttpServer} in the process, so it cannot be set for this server
 * alone). This executor wraps each exchange task and records when it started; the
 * {@link #filter()} installed on the context marks the moment the headers have been
 * parsed. A task still reading headers after {@code headerTimeout} has its thread
 * interrupted, which closes the blocking socket channel it reads from
 * ({@link java.nio.channels.ClosedByInterruptException}) and so ends the connection.</p>
 *
 * <p>Covered: a client that has sent at least one byte of a request (the JDK hands the
 * connection to the pool only then) and does not finish the request line and headers
 * in time. Not covered here: a connection that sends nothing (it waits in the JDK's
 * selector and holds no pool thread), and a client that stalls while receiving the
 * response (handled by {@link PackHttpHandler}'s stall watchdog).</p>
 */
final class HeaderTimeoutExecutor implements Executor {

    /** One exchange task: its thread, when it started, and whether its headers are read. */
    private static final class Task {
        final Thread thread;
        final long startNanos;
        boolean headersRead;
        boolean timedOut;

        Task(Thread thread, long startNanos) {
            this.thread = thread;
            this.startNanos = startNanos;
        }
    }

    private final Executor delegate;
    private final long timeoutNanos;
    private final Set<Task> running = ConcurrentHashMap.newKeySet();
    private final ThreadLocal<Task> current = new ThreadLocal<>();
    private final ScheduledFuture<?> check;

    /**
     * @param delegate      runs the exchanges (the server pool)
     * @param headerTimeout how long a request's line and headers may take to arrive
     * @param watchdog      runs the check once a second; owned by the caller
     */
    HeaderTimeoutExecutor(Executor delegate, Duration headerTimeout, ScheduledExecutorService watchdog) {
        this.delegate = delegate;
        this.timeoutNanos = headerTimeout.toNanos();
        long period = Math.max(50, Math.min(1000, headerTimeout.toMillis() / 4));
        this.check = watchdog.scheduleAtFixedRate(this::closeSlowRequests, period, period, TimeUnit.MILLISECONDS);
    }

    @Override
    public void execute(Runnable exchange) {
        delegate.execute(() -> {
            Task task = new Task(Thread.currentThread(), System.nanoTime());
            current.set(task);
            running.add(task);
            try {
                exchange.run();
            } finally {
                synchronized (task) {
                    running.remove(task);
                    task.headersRead = true; // nothing to interrupt any more
                }
                current.remove();
                Thread.interrupted(); // a late interrupt must not reach the next task on this thread
            }
        });
    }

    /** Interrupts the tasks still reading headers past the timeout. */
    void closeSlowRequests() {
        long now = System.nanoTime();
        for (Task task : running) {
            synchronized (task) {
                if (!task.headersRead && !task.timedOut && now - task.startNanos > timeoutNanos) {
                    task.timedOut = true;
                    task.thread.interrupt();
                }
            }
        }
    }

    /** Stops the periodic check (the server is stopping). */
    void stop() {
        check.cancel(false);
    }

    /** @return the number of exchanges running now (for tests) */
    int running() {
        return running.size();
    }

    /**
     * The context filter that marks a request's headers as read. A request that was
     * interrupted just as its headers completed is closed instead of served.
     */
    Filter filter() {
        return new Filter() {
            @Override
            public void doFilter(HttpExchange exchange, Chain chain) throws IOException {
                Task task = current.get();
                if (task != null) {
                    boolean late;
                    synchronized (task) {
                        task.headersRead = true;
                        late = task.timedOut;
                    }
                    if (late) {
                        Thread.interrupted();
                        exchange.close();
                        return;
                    }
                }
                chain.doFilter(exchange);
            }

            @Override
            public String description() {
                return "request header time limit";
            }
        };
    }
}
