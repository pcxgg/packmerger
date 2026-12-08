package sh.pcx.packmerger.platform.spigot;

import org.bukkit.plugin.Plugin;
import sh.pcx.packmerger.platform.Scheduler;
import sh.pcx.packmerger.testkit.SchedulerContract;

/** The scheduler contract for Spigot's BukkitScheduler. */
class SpigotSchedulerContractTest extends SchedulerContract {

    @Override
    protected Scheduler create(Plugin plugin) {
        return new SpigotScheduler(plugin);
    }
}
