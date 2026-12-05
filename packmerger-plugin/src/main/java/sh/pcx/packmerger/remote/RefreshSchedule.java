package sh.pcx.packmerger.remote;

import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.util.BitSet;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * When a remote pack is re-fetched on its own ({@code remote-packs.<alias>.schedule}).
 *
 * <p>Two forms:</p>
 * <ul>
 *   <li>{@code every <n><unit>}: a fixed interval counted from the previous check, with
 *       units {@code m} (minutes), {@code h} (hours) and {@code d} (days), for example
 *       {@code every 30m}. At least one minute.</li>
 *   <li>A five-field cron expression {@code minute hour day-of-month month day-of-week}
 *       in the server's time zone, for example {@code 0 4 * * *} (04:00 every day). Each
 *       field takes {@code *}, a number, a range {@code a-b}, a list {@code a,b}, and a
 *       step {@code * /n} or {@code a-b/n} (written without the space). Day of week is
 *       0-7 with 0 and 7 both Sunday. As in classic cron, when day-of-month and
 *       day-of-week are both restricted a day matching either one counts. Names
 *       ({@code MON}, {@code JAN}) are not supported.</li>
 * </ul>
 */
public final class RefreshSchedule {

    private static final Pattern EVERY = Pattern.compile("every\\s+(\\d+)\\s*([mhd])", Pattern.CASE_INSENSITIVE);

    /** Cron search horizon: past this, an expression that never matches (Feb 30) gives up. */
    private static final long HORIZON_YEARS = 5;

    private final String text;
    private final Duration interval;
    private final Cron cron;

    private RefreshSchedule(String text, Duration interval, Cron cron) {
        this.text = text;
        this.interval = interval;
        this.cron = cron;
    }

    /**
     * Parses a schedule.
     *
     * @return the schedule, or {@code null} for a blank value (no schedule)
     * @throws IllegalArgumentException with a readable reason when it cannot be parsed
     */
    public static RefreshSchedule parse(String raw) {
        if (raw == null || raw.isBlank()) return null;
        String text = raw.trim().replaceAll("\\s+", " ");
        Matcher m = EVERY.matcher(text);
        if (m.matches()) {
            long n;
            try {
                n = Long.parseLong(m.group(1));
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("interval too large: " + text);
            }
            Duration d = switch (m.group(2).toLowerCase(Locale.ROOT)) {
                case "m" -> Duration.ofMinutes(n);
                case "h" -> Duration.ofHours(n);
                default -> Duration.ofDays(n);
            };
            if (d.compareTo(Duration.ofMinutes(1)) < 0) {
                throw new IllegalArgumentException("interval must be at least 1 minute: " + text);
            }
            return new RefreshSchedule(text, d, null);
        }
        if (text.toLowerCase(Locale.ROOT).startsWith("every")) {
            throw new IllegalArgumentException("expected 'every <n>m|h|d', got '" + text + "'");
        }
        return new RefreshSchedule(text, null, Cron.parse(text));
    }

    /** @return the schedule as configured (whitespace collapsed) */
    public String text() { return text; }

    /** @return {@code true} for an {@code every ...} schedule, {@code false} for cron */
    public boolean isInterval() { return interval != null; }

    /**
     * @param after the previous check (interval) or the current time (cron)
     * @param zone  time zone cron fields are read in
     * @return the next time the pack is due, strictly after {@code after}; {@code null}
     *         if a cron expression never matches within five years
     */
    public Instant nextAfter(Instant after, ZoneId zone) {
        if (interval != null) return after.plus(interval);
        return cron.nextAfter(ZonedDateTime.ofInstant(after, zone));
    }

    @Override
    public String toString() { return text; }

    @Override
    public boolean equals(Object o) {
        return o instanceof RefreshSchedule other && other.text.equals(text);
    }

    @Override
    public int hashCode() { return text.hashCode(); }

    /** A five-field cron expression. */
    private record Cron(BitSet minutes, BitSet hours, BitSet daysOfMonth, BitSet months, BitSet daysOfWeek,
                        boolean domRestricted, boolean dowRestricted) {

        static Cron parse(String text) {
            String[] f = text.split(" ");
            if (f.length != 5) {
                throw new IllegalArgumentException("expected 'every <n>m|h|d' or five cron fields "
                        + "(minute hour day-of-month month day-of-week), got '" + text + "'");
            }
            BitSet dow = field(f[4], 0, 7, "day-of-week");
            if (dow.get(7)) {
                dow.set(0);
                dow.clear(7);
            }
            return new Cron(field(f[0], 0, 59, "minute"), field(f[1], 0, 23, "hour"),
                    field(f[2], 1, 31, "day-of-month"), field(f[3], 1, 12, "month"), dow,
                    !f[2].equals("*"), !f[4].equals("*"));
        }

        private static BitSet field(String spec, int min, int max, String name) {
            BitSet out = new BitSet(max + 1);
            for (String part : spec.split(",", -1)) {
                if (part.isEmpty()) throw new IllegalArgumentException("empty " + name + " field entry in '" + spec + "'");
                int step = 1;
                String range = part;
                int slash = part.indexOf('/');
                if (slash >= 0) {
                    step = number(part.substring(slash + 1), 1, Integer.MAX_VALUE, name + " step");
                    range = part.substring(0, slash);
                }
                int lo;
                int hi;
                if (range.equals("*")) {
                    lo = min;
                    hi = max;
                } else if (range.contains("-")) {
                    String[] ab = range.split("-", 2);
                    lo = number(ab[0], min, max, name);
                    hi = number(ab[1], min, max, name);
                    if (lo > hi) throw new IllegalArgumentException(name + " range " + range + " runs backwards");
                } else {
                    lo = number(range, min, max, name);
                    hi = slash >= 0 ? max : lo;
                }
                for (int v = lo; v <= hi; v += step) out.set(v);
            }
            return out;
        }

        private static int number(String s, int min, int max, String name) {
            int v;
            try {
                v = Integer.parseInt(s);
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException(name + " '" + s + "' is not a number");
            }
            if (v < min || v > max) {
                throw new IllegalArgumentException(name + " " + v + " is outside " + min + "-" + max);
            }
            return v;
        }

        private boolean dayMatches(ZonedDateTime t) {
            boolean dom = daysOfMonth.get(t.getDayOfMonth());
            DayOfWeek day = t.getDayOfWeek();
            boolean dowMatch = daysOfWeek.get(day.getValue() % 7);
            if (domRestricted && dowRestricted) return dom || dowMatch;
            return dom && dowMatch;
        }

        Instant nextAfter(ZonedDateTime after) {
            ZonedDateTime t = after.truncatedTo(ChronoUnit.MINUTES).plusMinutes(1);
            ZonedDateTime limit = after.plusYears(HORIZON_YEARS);
            ZoneId zone = after.getZone();
            while (t.isBefore(limit)) {
                if (!months.get(t.getMonthValue())) {
                    t = t.toLocalDate().withDayOfMonth(1).plusMonths(1).atStartOfDay(zone);
                    continue;
                }
                if (!dayMatches(t)) {
                    t = t.toLocalDate().plusDays(1).atStartOfDay(zone);
                    continue;
                }
                if (!hours.get(t.getHour())) {
                    t = t.truncatedTo(ChronoUnit.HOURS).plusHours(1);
                    continue;
                }
                if (!minutes.get(t.getMinute())) {
                    t = t.plusMinutes(1);
                    continue;
                }
                return t.toInstant();
            }
            return null;
        }
    }
}
