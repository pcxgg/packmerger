package sh.pcx.packmerger.remote;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class RefreshScheduleTest {

    private static final ZoneId UTC = ZoneOffset.UTC;

    private static Instant at(String local) {
        return LocalDateTime.parse(local).atZone(UTC).toInstant();
    }

    private static String next(String schedule, String after) {
        Instant n = RefreshSchedule.parse(schedule).nextAfter(at(after), UTC);
        return n == null ? null : LocalDateTime.ofInstant(n, UTC).toString();
    }

    @Test
    void blankIsNoSchedule() {
        assertNull(RefreshSchedule.parse(null));
        assertNull(RefreshSchedule.parse("  "));
    }

    @Test
    void intervals() {
        assertTrue(RefreshSchedule.parse("every 30m").isInterval());
        assertEquals("2026-01-01T00:30", next("every 30m", "2026-01-01T00:00"));
        assertEquals("2026-01-01T06:00", next("EVERY 6h", "2026-01-01T00:00"));
        assertEquals("2026-01-03T00:00", next("every  2d", "2026-01-01T00:00"));
        assertThrows(IllegalArgumentException.class, () -> RefreshSchedule.parse("every 0m"));
        assertThrows(IllegalArgumentException.class, () -> RefreshSchedule.parse("every 5 weeks"));
        assertThrows(IllegalArgumentException.class, () -> RefreshSchedule.parse("every 99999999999999999999m"));
    }

    @Test
    void cronDailyAndHourly() {
        assertFalse(RefreshSchedule.parse("0 4 * * *").isInterval());
        assertEquals("2026-01-01T04:00", next("0 4 * * *", "2026-01-01T00:00"));
        assertEquals("2026-01-02T04:00", next("0 4 * * *", "2026-01-01T04:00"), "strictly after");
        assertEquals("2026-01-01T00:15", next("*/15 * * * *", "2026-01-01T00:00:30"));
        assertEquals("2026-01-01T01:05", next("5 * * * *", "2026-01-01T00:59"));
        assertEquals("2026-01-01T13:30", next("30 9-17/4 * * *", "2026-01-01T10:00"));
        assertEquals("2026-01-01T10:20", next("10,20 * * * *", "2026-01-01T10:10"));
    }

    @Test
    void cronDaysMonthsAndWeekdays() {
        // 2026-01-01 is a Thursday.
        assertEquals("2026-01-05T03:00", next("0 3 * * 1", "2026-01-01T00:00"), "next Monday");
        assertEquals("2026-01-04T00:00", next("0 0 * * 7", "2026-01-01T00:00"), "7 is Sunday");
        assertEquals("2026-01-04T00:00", next("0 0 * * 0", "2026-01-01T00:00"), "0 is Sunday");
        assertEquals("2026-03-01T00:00", next("0 0 1 3 *", "2026-01-01T00:00"));
        // Both restricted: either matches (the 15th, or a Monday).
        assertEquals("2026-01-05T00:00", next("0 0 15 * 1", "2026-01-01T00:00"));
        assertEquals("2028-02-29T00:00", next("0 0 29 2 *", "2026-01-01T00:00"), "leap day");
        assertNull(next("0 0 30 2 *", "2026-01-01T00:00"), "never matches");
    }

    @Test
    void cronHonoursTheZone() {
        ZoneId berlin = ZoneId.of("Europe/Berlin");
        Instant after = LocalDateTime.parse("2026-06-01T00:00").atZone(berlin).toInstant();
        Instant n = RefreshSchedule.parse("0 4 * * *").nextAfter(after, berlin);
        assertEquals(LocalDateTime.parse("2026-06-01T04:00").atZone(berlin).toInstant(), n);
    }

    @Test
    void cronRejectsBadFields() {
        for (String bad : List.of("0 4 * *", "60 * * * *", "* 24 * * *", "* * 0 * *", "* * * 13 *",
                "* * * * 8", "5-1 * * * *", "*/0 * * * *", "a * * * *", "1,,2 * * * *", "* * * * MON")) {
            assertThrows(IllegalArgumentException.class, () -> RefreshSchedule.parse(bad), bad);
        }
    }

    @Test
    void schedulerPlansOnFirstSightThenFiresWhenDue() {
        RemoteRefreshScheduler s = new RemoteRefreshScheduler();
        RemoteSpec scheduled = new RemoteSpec("a", "https://u", "on-startup", RemoteSpec.AuthSpec.NONE, false,
                null, RefreshSchedule.parse("every 10m"));
        RemoteSpec plain = new RemoteSpec("b", "https://u", "on-startup", RemoteSpec.AuthSpec.NONE, false);
        List<RemoteSpec> specs = List.of(scheduled, plain);
        Instant t0 = at("2026-01-01T00:00");

        assertTrue(s.takeDue(specs, t0, UTC).isEmpty(), "first sight only plans");
        assertEquals(at("2026-01-01T00:10"), s.nextDue("a"));
        assertNull(s.nextDue("b"));
        assertTrue(s.takeDue(specs, at("2026-01-01T00:09"), UTC).isEmpty());
        assertEquals(List.of(scheduled), s.takeDue(specs, at("2026-01-01T00:10:30"), UTC));
        assertEquals(at("2026-01-01T00:20:30"), s.nextDue("a"), "re-planned from the run");
        assertTrue(s.takeDue(specs, at("2026-01-01T00:11"), UTC).isEmpty());

        // A changed schedule is re-planned, not fired.
        RemoteSpec changed = new RemoteSpec("a", "https://u", "on-startup", RemoteSpec.AuthSpec.NONE, false,
                null, RefreshSchedule.parse("every 1h"));
        assertTrue(s.takeDue(List.of(changed), at("2026-01-01T00:30"), UTC).isEmpty());
        assertEquals(at("2026-01-01T01:30"), s.nextDue("a"));

        // Removed from config: forgotten.
        s.takeDue(List.of(plain), at("2026-01-01T02:00"), UTC);
        assertNull(s.nextDue("a"));
    }
}
