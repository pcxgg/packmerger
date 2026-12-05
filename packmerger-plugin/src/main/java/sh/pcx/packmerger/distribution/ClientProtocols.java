package sh.pcx.packmerger.distribution;

import org.bukkit.Bukkit;
import org.bukkit.plugin.Plugin;

import java.lang.reflect.Method;
import java.util.UUID;

/**
 * The protocol number of a player's own client, from ViaVersion, so a player who joins
 * with an older or newer client through ViaVersion/ViaBackwards can be sent the
 * per-client-version variant built for it ({@code distribution.variants}).
 *
 * <p>ViaVersion is optional and not a compile dependency: its API is looked up
 * reflectively through its own class loader the first time it is needed. Without
 * ViaVersion every player counts as unknown and gets the main pack.</p>
 */
public final class ClientProtocols {

    /** The protocol is unknown (no ViaVersion, or it does not know the player). */
    public static final int UNKNOWN = -1;

    private final Object lock = new Object();
    private volatile boolean resolved;
    private Object api;
    private Method playerVersion;

    /** @return {@code true} if ViaVersion is installed and enabled */
    public boolean available() {
        Plugin via = Bukkit.getPluginManager().getPlugin("ViaVersion");
        return via != null && via.isEnabled();
    }

    /** @return the client protocol of {@code player}, or {@link #UNKNOWN} */
    public int protocolOf(UUID player) {
        Plugin via = Bukkit.getPluginManager().getPlugin("ViaVersion");
        if (via == null || !via.isEnabled()) return UNKNOWN;
        resolve(via);
        if (playerVersion == null) return UNKNOWN;
        try {
            Object v = playerVersion.invoke(api, player);
            return v instanceof Integer i && i >= 0 ? i : UNKNOWN;
        } catch (ReflectiveOperationException | RuntimeException e) {
            return UNKNOWN;
        }
    }

    private void resolve(Plugin via) {
        if (resolved) return;
        synchronized (lock) {
            if (resolved) return;
            try {
                Class<?> viaClass = Class.forName("com.viaversion.viaversion.api.Via", true,
                        via.getClass().getClassLoader());
                api = viaClass.getMethod("getAPI").invoke(null);
                // ViaAPI#getPlayerVersion(UUID) -> int: in ViaVersion 4 and 5. Looked up on the
                // public interface, not the implementation class.
                Class<?> apiInterface = Class.forName("com.viaversion.viaversion.api.ViaAPI", true,
                        via.getClass().getClassLoader());
                playerVersion = apiInterface.getMethod("getPlayerVersion", UUID.class);
            } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
                api = null;
                playerVersion = null;
            }
            resolved = true;
        }
    }
}
