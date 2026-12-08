package sh.pcx.packmerger.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import sh.pcx.packmerger.config.ServiceSettings;

/** A reload puts the service: switches in force at once: the check starts, stops, and asks. */
class ServiceCheckTest {

    private static final ServiceSettings ALL_OFF = new ServiceSettings(false, true, true, true, true, true, true);
    private static final ServiceSettings CHECKS_OFF = new ServiceSettings(true, false, false, false, true, true, true);

    private final AtomicReference<ServiceSettings> settings = new AtomicReference<>(ServiceSettings.DEFAULTS);
    private int asks;
    private int timersStarted;
    private int timersStopped;
    private final ServiceCheck check = new ServiceCheck(settings::get, () -> asks++, task -> {
        timersStarted++;
        return () -> timersStopped++;
    });

    @Test
    void theStartAsksOnceAndStartsTheSixHourlyCheck() {
        check.apply();

        assertEquals(1, asks);
        assertEquals(1, timersStarted);
        assertTrue(check.running());
    }

    @Test
    void switchedOffAtTheStartNothingRunsAndAReloadThatSwitchesItOnAsksAtOnce() {
        settings.set(ALL_OFF);
        check.apply();
        assertEquals(0, asks);
        assertEquals(0, timersStarted);

        settings.set(ServiceSettings.DEFAULTS);
        check.apply();

        assertEquals(1, asks, "a reload that switches the check on asks at once");
        assertEquals(1, timersStarted);
    }

    @Test
    void aReloadThatSwitchesEveryCheckedPartOffStopsTheCheck() {
        check.apply();
        settings.set(CHECKS_OFF);
        check.apply();

        assertEquals(1, timersStopped);
        assertFalse(check.running());
        assertEquals(1, asks);
    }

    @Test
    void theMasterSwitchOffStopsTheCheckAndOnAgainRestartsIt() {
        check.apply();
        settings.set(ALL_OFF);
        check.apply();
        settings.set(ServiceSettings.DEFAULTS);
        check.apply();

        assertEquals(1, timersStopped);
        assertEquals(2, timersStarted);
        assertEquals(2, asks);
    }

    @Test
    void aReloadThatSwitchesOneMorePartOnAsksAgainAndAnUnchangedReloadDoesNot() {
        settings.set(new ServiceSettings(true, true, false, true, true, true, true));
        check.apply();
        check.apply();
        assertEquals(1, asks, "nothing changed");

        settings.set(ServiceSettings.DEFAULTS);
        check.apply();
        assertEquals(2, asks, "announcements were switched on");
        assertEquals(1, timersStarted, "the running check is kept");
    }

    @Test
    void switchingAPartOffOrACommandSwitchAsksNothing() {
        check.apply();
        settings.set(new ServiceSettings(true, false, true, true, false, false, false));
        check.apply();

        assertEquals(1, asks);
        assertEquals(0, timersStopped);
    }

    @Test
    void afterStopNothingStartsAgain() {
        check.apply();
        check.stop();
        check.apply();

        assertEquals(1, timersStopped);
        assertEquals(1, timersStarted);
        assertEquals(1, asks);
        assertFalse(check.running());
    }

    @Test
    void theTimerAsksTheSameWay() {
        Runnable[] timerTask = new Runnable[1];
        ServiceCheck withTimer = new ServiceCheck(settings::get, () -> asks++, task -> {
            timerTask[0] = task;
            return () -> { };
        });
        withTimer.apply();
        timerTask[0].run();

        assertEquals(2, asks);
    }
}
