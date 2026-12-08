package sh.pcx.packmerger.listeners;

import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import sh.pcx.packmerger.PackMergerBootstrap;
import sh.pcx.packmerger.service.ServiceNotices;

import java.util.Map;

/**
 * Tells admins on join what the PCX service said at the last check: a newer release, the
 * announcements, and the compatibility and unsafe-version warnings (see {@link ServiceNotices}).
 * Only players with {@value #PERMISSION} are told, and each part only while its switch under
 * {@code service:} is on. Runs on the joining player's thread and only reads the last answer; it
 * never goes to the network.
 */
public final class ServiceNoticeListener implements Listener {

    /**
     * Who is told. Not {@code packmerger.notify}: that one predates the service and tells every
     * player about a new resource pack.
     */
    public static final String PERMISSION = "packmerger.service";

    private final PackMergerBootstrap plugin;

    public ServiceNoticeListener(PackMergerBootstrap plugin) {
        this.plugin = plugin;
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        ServiceNotices notices = plugin.getServiceNotices();
        if (notices == null || !player.hasPermission(PERMISSION)) {
            return;
        }
        for (ServiceNotices.Notice notice : notices.forJoin(player.getUniqueId())) {
            plugin.send(player, plugin.getMessageManager().getMessage(notice.key(), pairs(notice.placeholders())));
        }
    }

    /** {@code {name: value}} as the alternating pairs {@link sh.pcx.packmerger.config.MessageManager} takes. */
    static String[] pairs(Map<String, String> placeholders) {
        String[] out = new String[placeholders.size() * 2];
        int i = 0;
        for (Map.Entry<String, String> entry : placeholders.entrySet()) {
            out[i++] = entry.getKey();
            out[i++] = entry.getValue();
        }
        return out;
    }
}
