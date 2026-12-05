package sh.pcx.packmerger;

import org.junit.jupiter.api.Test;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class ReloadGateTest {

    @Test
    void runsTheWorkOnTheExecutorNotTheCaller() throws Exception {
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            ReloadGate gate = new ReloadGate();
            Thread caller = Thread.currentThread();
            AtomicBoolean ranElsewhere = new AtomicBoolean();
            gate.submit(pool, () -> ranElsewhere.set(Thread.currentThread() != caller)).get(5, TimeUnit.SECONDS);
            assertTrue(ranElsewhere.get());
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void refusesASecondReloadWhileOneRuns() throws Exception {
        ExecutorService pool = Executors.newCachedThreadPool();
        try {
            ReloadGate gate = new ReloadGate();
            CountDownLatch release = new CountDownLatch(1);
            AtomicInteger runs = new AtomicInteger();
            CompletableFuture<Void> first = gate.submit(pool, () -> {
                runs.incrementAndGet();
                try {
                    release.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            });
            assertNotNull(first);
            assertTrue(gate.isRunning());
            assertNull(gate.submit(pool, runs::incrementAndGet), "a concurrent reload is refused");

            release.countDown();
            first.get(5, TimeUnit.SECONDS);
            assertFalse(gate.isRunning());
            gate.submit(pool, runs::incrementAndGet).get(5, TimeUnit.SECONDS);
            assertEquals(2, runs.get());
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void isOpenAgainWhenTheFutureCompletes() throws Exception {
        ReloadGate gate = new ReloadGate();
        AtomicBoolean runningSeenByFollowUp = new AtomicBoolean(true);
        gate.submit(Runnable::run, () -> {}).thenRun(() -> runningSeenByFollowUp.set(gate.isRunning()));
        assertFalse(runningSeenByFollowUp.get());
    }

    @Test
    void aFailedReloadReportsTheErrorAndReleasesTheGate() {
        ReloadGate gate = new ReloadGate();
        CompletableFuture<Void> f = gate.submit(Runnable::run, () -> { throw new IllegalStateException("bad yaml"); });
        ExecutionException e = assertThrows(ExecutionException.class, f::get);
        assertEquals("bad yaml", e.getCause().getMessage());
        assertFalse(gate.isRunning());
    }

    @Test
    void aRejectedTaskReleasesTheGate() {
        ReloadGate gate = new ReloadGate();
        assertThrows(RejectedExecutionException.class,
                () -> gate.submit(r -> { throw new RejectedExecutionException("disabled"); }, () -> {}));
        assertFalse(gate.isRunning());
    }
}
