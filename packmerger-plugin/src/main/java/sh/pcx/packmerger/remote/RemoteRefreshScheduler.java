package sh.pcx.packmerger.remote;

import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Decides which remote packs are due for a scheduled re-fetch
 * ({@code remote-packs.<alias>.schedule}). Pure bookkeeping: the plugin calls
 * {@link #takeDue} from a once-a-minute async task and fetches what it returns.
 *
 * <p>A pack is first scheduled the first time it is seen (its startup or reload fetch
 * covers "now"), so the first scheduled fetch is one interval (or the next cron match)
 * later. Changing a pack's schedule in config re-plans it from the next tick; removing
 * it forgets the pack.</p>
 */
public final class RemoteRefreshScheduler {

    private record Entry(RefreshSchedule schedule, Instant next) {}

    private final Map<String, Entry> entries = new HashMap<>();

    /**
     * @param specs the configured remote packs
     * @param now   the current time
     * @param zone  the zone cron schedules are read in
     * @return the specs due now, each re-planned for its next run
     */
    public synchronized List<RemoteSpec> takeDue(List<RemoteSpec> specs, Instant now, ZoneId zone) {
        List<RemoteSpec> due = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (RemoteSpec spec : specs) {
            RefreshSchedule schedule = spec.schedule();
            if (schedule == null) continue;
            seen.add(spec.alias());
            Entry e = entries.get(spec.alias());
            if (e == null || !e.schedule().equals(schedule)) {
                entries.put(spec.alias(), new Entry(schedule, schedule.nextAfter(now, zone)));
                continue;
            }
            if (e.next() != null && !now.isBefore(e.next())) {
                due.add(spec);
                entries.put(spec.alias(), new Entry(schedule, schedule.nextAfter(now, zone)));
            }
        }
        entries.keySet().retainAll(seen);
        return due;
    }

    /** @return when {@code alias} is next due, or {@code null} if it has no (reachable) schedule */
    public synchronized Instant nextDue(String alias) {
        Entry e = entries.get(alias);
        return e == null ? null : e.next();
    }
}
