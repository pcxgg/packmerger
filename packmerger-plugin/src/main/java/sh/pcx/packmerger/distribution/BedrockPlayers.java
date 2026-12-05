package sh.pcx.packmerger.distribution;

import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

import java.lang.reflect.Method;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Detects Bedrock players connected through Geyser, so PackMerger does not send them a
 * Java resource pack they cannot use.
 *
 * <p>Two sources are asked, each optional and looked up reflectively through the
 * plugin's own class loader the first time it is needed:</p>
 * <ul>
 *   <li><strong>Floodgate</strong> ({@code FloodgateApi#isFloodgatePlayer}). If Floodgate is
 *       installed but its API cannot be called, Floodgate's UUID scheme is used instead.</li>
 *   <li><strong>Geyser</strong> ({@code GeyserApi#isBedrockPlayer}), which also covers Geyser
 *       without Floodgate (Bedrock players signed in with a linked Java account).</li>
 * </ul>
 * With neither installed, nobody is treated as a Bedrock player.
 */
public final class BedrockPlayers {

    /** One way of asking whether a UUID is a Bedrock player. */
    interface Source {
        /** @return the answer, or {@code null} if this source is not installed or cannot answer */
        Boolean isBedrock(UUID playerId);
    }

    private final Source floodgate;
    private final Source geyser;

    public BedrockPlayers() {
        this(new Floodgate(() -> loaderOf(plugin("floodgate"))), new Geyser(() -> loaderOf(geyserPlugin())));
    }

    BedrockPlayers(Source floodgate, Source geyser) {
        this.floodgate = floodgate;
        this.geyser = geyser;
    }

    /** @return {@code true} if Floodgate or Geyser reports the player as a Bedrock player */
    public boolean isBedrock(Player player) {
        return isBedrock(player.getUniqueId());
    }

    /** @return {@code true} if Floodgate or Geyser reports this UUID as a Bedrock player */
    public boolean isBedrock(UUID playerId) {
        return Boolean.TRUE.equals(floodgate.isBedrock(playerId))
                || Boolean.TRUE.equals(geyser.isBedrock(playerId));
    }

    private static ClassLoader loaderOf(Plugin p) {
        return p == null ? null : p.getClass().getClassLoader();
    }

    private static Plugin plugin(String name) {
        Plugin p = Bukkit.getPluginManager().getPlugin(name);
        return p != null && p.isEnabled() ? p : null;
    }

    /** Geyser's Bukkit plugin is {@code Geyser-Spigot} (also on Paper); any {@code Geyser-*} is accepted. */
    private static Plugin geyserPlugin() {
        Plugin p = plugin("Geyser-Spigot");
        if (p != null) return p;
        for (Plugin candidate : Bukkit.getPluginManager().getPlugins()) {
            if (candidate.getName().startsWith("Geyser-") && candidate.isEnabled()) return candidate;
        }
        return null;
    }

    /**
     * Calls a boolean {@code (UUID)} method on an API singleton found through a plugin's
     * class loader ({@code null} while the plugin is not installed or enabled). Resolved
     * once per class loader, so a reloaded plugin is looked up again.
     */
    abstract static class ReflectiveSource implements Source {
        private final Supplier<ClassLoader> loader;
        private final Object lock = new Object();
        private ClassLoader resolvedFor;
        private Object api;
        private Method method;

        ReflectiveSource(Supplier<ClassLoader> loader) {
            this.loader = loader;
        }

        /** Looks up the API object and its method; either may be {@code null} on failure. */
        abstract Object[] lookup(ClassLoader loader) throws ReflectiveOperationException;

        /** The answer when the plugin is installed but its API failed. */
        Boolean fallback(UUID playerId) {
            return null;
        }

        @Override
        public Boolean isBedrock(UUID playerId) {
            ClassLoader p = loader.get();
            if (p == null) return null;
            Object apiNow;
            Method methodNow;
            synchronized (lock) {
                if (resolvedFor != p) {
                    try {
                        Object[] found = lookup(p);
                        api = found[0];
                        method = (Method) found[1];
                    } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
                        api = null;
                        method = null;
                    }
                    resolvedFor = p;
                }
                apiNow = api;
                methodNow = method;
            }
            if (apiNow != null && methodNow != null) {
                try {
                    return (Boolean) methodNow.invoke(apiNow, playerId);
                } catch (ReflectiveOperationException | RuntimeException e) {
                    // fall through
                }
            }
            return fallback(playerId);
        }
    }

    static final class Floodgate extends ReflectiveSource {
        Floodgate(Supplier<ClassLoader> loader) {
            super(loader);
        }

        @Override
        Object[] lookup(ClassLoader loader) throws ReflectiveOperationException {
            Class<?> api = Class.forName("org.geysermc.floodgate.api.FloodgateApi", true, loader);
            return new Object[]{api.getMethod("getInstance").invoke(null),
                    api.getMethod("isFloodgatePlayer", UUID.class)};
        }

        @Override
        Boolean fallback(UUID playerId) {
            return looksLikeFloodgateUuid(playerId);
        }
    }

    static final class Geyser extends ReflectiveSource {
        Geyser(Supplier<ClassLoader> loader) {
            super(loader);
        }

        @Override
        Object[] lookup(ClassLoader loader) throws ReflectiveOperationException {
            Class<?> api = Class.forName("org.geysermc.geyser.api.GeyserApi", true, loader);
            return new Object[]{api.getMethod("api").invoke(null),
                    api.getMethod("isBedrockPlayer", UUID.class)};
        }
    }

    /**
     * Floodgate gives Bedrock players {@code new UUID(0, xuid)}; Java accounts never have
     * zero high bits. Only used as a fallback when Floodgate is installed but its API
     * could not be called.
     */
    static boolean looksLikeFloodgateUuid(UUID id) {
        return id != null && id.getMostSignificantBits() == 0L && id.getLeastSignificantBits() != 0L;
    }
}
