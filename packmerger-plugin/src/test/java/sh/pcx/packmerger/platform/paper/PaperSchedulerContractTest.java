package sh.pcx.packmerger.platform.paper;

import org.bukkit.plugin.Plugin;
import sh.pcx.packmerger.platform.Scheduler;
import sh.pcx.packmerger.testkit.SchedulerContract;

/** The scheduler contract for Paper's and Folia's region-aware schedulers. */
class PaperSchedulerContractTest extends SchedulerContract {

    @Override
    protected Scheduler create(Plugin plugin) {
        return new PaperScheduler(plugin);
    }
}
