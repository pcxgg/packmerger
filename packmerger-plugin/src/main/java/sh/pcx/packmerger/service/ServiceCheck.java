package sh.pcx.packmerger.service;

import sh.pcx.packmerger.config.ServiceSettings;

import java.util.function.Supplier;

/**
 * When the PCX service is asked what is new: at start-up, every six hours while a part that needs
 * the answer (updates, announcements, compatibility) is switched on, and at once when a reload
 * switches one of those on. {@link #apply} puts the {@code service:} switches in force at start and
 * after every reload; a reload that switches all three off stops the six-hourly check. Asking is
 * left to the {@code ask} task, which must not block: it hands the request to an async thread.
 * Any thread.
 */
public final class ServiceCheck {

    /** Starts a repeating task. */
    @FunctionalInterface
    public interface Timer {
        /**
         * Runs {@code task} every six hours, the first time six hours from now.
         *
         * @return stops the task
         */
        Runnable start(Runnable task);
    }

    private final Supplier<ServiceSettings> settings;
    private final Runnable ask;
    private final Timer timer;

    /** The switches last put in force by {@link #apply}; null before the first. */
    private ServiceSettings applied;
    /** Stops the running six-hourly check; null while none runs. */
    private Runnable running;
    private boolean stopped;

    /**
     * @param settings the current {@code service:} switches
     * @param ask      asks the service once, off the server threads; must return at once
     * @param timer    starts the six-hourly check
     */
    public ServiceCheck(Supplier<ServiceSettings> settings, Runnable ask, Timer timer) {
        this.settings = settings;
        this.ask = ask;
        this.timer = timer;
    }

    /**
     * Puts the current switches in force, at start and after a reload: the six-hourly check runs
     * while a part that needs it is on and is stopped otherwise, and the service is asked at once
     * the first time, or when such a part was just switched on.
     */
    public synchronized void apply() {
        if (stopped) {
            return;
        }
        ServiceSettings now = settings.get();
        ServiceSettings before = applied;
        applied = now;
        if (!now.checks()) {
            cancel();
            return;
        }
        if (running == null) {
            running = timer.start(ask);
        }
        if (before == null || now.checkSwitchedOn(before)) {
            ask.run();
        }
    }

    /** Whether the six-hourly check is running. */
    public synchronized boolean running() {
        return running != null;
    }

    /** Stops the check for good (on disable). */
    public synchronized void stop() {
        stopped = true;
        cancel();
    }

    private void cancel() {
        if (running != null) {
            running.run();
            running = null;
        }
    }
}
