package sh.pcx.packmerger.platform.spigot;

import net.kyori.adventure.platform.bukkit.BukkitAudiences;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandMap;
import org.bukkit.command.CommandSender;
import org.bukkit.command.SimpleCommandMap;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import sh.pcx.packmerger.platform.PackOffer;
import sh.pcx.packmerger.platform.Platform;
import sh.pcx.packmerger.platform.Scheduler;
import sh.pcx.packmerger.platform.command.CommandSpec;

import java.util.UUID;

/**
 * The Spigot platform layer.
 *
 * <ul>
 *   <li>Text: Spigot has no Adventure, so PackMerger brings its own (adventure-platform-bukkit
 *       and MiniMessage, added by the loader on Spigot only) and sends through
 *       {@link BukkitAudiences}.</li>
 *   <li>Resource packs: Bukkit's {@code addResourcePack(UUID, …)} / {@code removeResourcePack(UUID)}
 *       (1.20.3+), so like on Paper only PackMerger's own pack id is replaced.</li>
 *   <li>Commands: a Bukkit command registered in the server's command map, parsed from the
 *       same tree Paper hands to Brigadier ({@link SpigotCommand}).</li>
 *   <li>Scheduling: the Bukkit scheduler ({@link SpigotScheduler}).</li>
 * </ul>
 */
public final class SpigotPlatform implements Platform {

    private static final LegacyComponentSerializer LEGACY = LegacyComponentSerializer.legacySection();

    private final JavaPlugin plugin;
    private final SpigotScheduler scheduler;
    private final BukkitAudiences audiences;
    private volatile SpigotCommand command;

    public SpigotPlatform(JavaPlugin plugin) {
        this.plugin = plugin;
        this.scheduler = new SpigotScheduler(plugin);
        this.audiences = BukkitAudiences.create(plugin);
    }

    @Override
    public String name() {
        return "Spigot";
    }

    @Override
    public Scheduler scheduler() {
        return scheduler;
    }

    @Override
    public void sendMessage(CommandSender to, Component message) {
        audiences.sender(to).sendMessage(message);
    }

    @Override
    public void sendResourcePack(Player player, PackOffer offer) {
        String prompt = offer.prompt() == null ? null : LEGACY.serialize(offer.prompt());
        player.addResourcePack(offer.id(), offer.url(), offer.sha1Bytes(), prompt, offer.required());
    }

    @Override
    public void removeResourcePack(Player player, UUID packId) {
        player.removeResourcePack(packId);
    }

    @Override
    public void kick(Player player, Component reason) {
        player.kickPlayer(LEGACY.serialize(reason));
    }

    @Override
    public String minecraftVersion() {
        return minecraftVersion(Bukkit.getBukkitVersion());
    }

    /** {@code 1.21.4-R0.1-SNAPSHOT} → {@code 1.21.4}. */
    static String minecraftVersion(String bukkitVersion) {
        int dash = bukkitVersion.indexOf('-');
        return dash > 0 ? bukkitVersion.substring(0, dash) : bukkitVersion;
    }

    @Override
    public String pluginVersion() {
        return plugin.getDescription().getVersion();
    }

    /**
     * Spigot has no "server is stopping" API (Paper's {@code Bukkit.isStopping()}). Counts
     * as stopping once PackMerger is being disabled (on shutdown that is before its tasks
     * are cancelled; {@code isEnabled()} is already {@code false} inside {@code onDisable})
     * or the JVM is shutting down. Earlier phases of a shutdown, while other plugins are
     * disabled, are not detected.
     */
    @Override
    public boolean isStopping() {
        return stopping(plugin.isEnabled(), SpigotPlatform::jvmShuttingDown);
    }

    static boolean stopping(boolean pluginEnabled, java.util.function.BooleanSupplier jvmShuttingDown) {
        return !pluginEnabled || jvmShuttingDown.getAsBoolean();
    }

    /** @return {@code true} once the JVM runs its shutdown hooks (no hook can be added then) */
    static boolean jvmShuttingDown() {
        Thread probe = new Thread(() -> { });
        try {
            Runtime.getRuntime().addShutdownHook(probe);
            Runtime.getRuntime().removeShutdownHook(probe);
            return false;
        } catch (IllegalStateException shutdownInProgress) {
            return true;
        } catch (SecurityException denied) {
            return false;
        }
    }

    @Override
    public void registerCommands(CommandSpec spec) {
        CommandMap map = commandMap();
        command = new SpigotCommand(spec, this::sendMessage);
        map.register(plugin.getName().toLowerCase(java.util.Locale.ROOT), command);
    }

    /** CraftServer exposes its command map through a public method that is not in the API. */
    private static CommandMap commandMap() {
        try {
            return (CommandMap) Bukkit.getServer().getClass().getMethod("getCommandMap").invoke(Bukkit.getServer());
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("cannot reach the server's command map", e);
        }
    }

    @Override
    public void shutdown() {
        // A command registered at runtime is not removed by the plugin manager on disable.
        SpigotCommand registered = command;
        if (registered != null) {
            try {
                CommandMap map = commandMap();
                registered.unregister(map);
                if (map instanceof SimpleCommandMap) {
                    // knownCommands is protected on Spigot (Paper adds a getter).
                    java.lang.reflect.Field known = SimpleCommandMap.class.getDeclaredField("knownCommands");
                    known.setAccessible(true);
                    @SuppressWarnings("unchecked")
                    java.util.Map<String, org.bukkit.command.Command> commands =
                            (java.util.Map<String, org.bukkit.command.Command>) known.get(map);
                    commands.values().removeIf(c -> c == registered);
                }
            } catch (ReflectiveOperationException | RuntimeException ignored) {
                // Shutting down anyway.
            }
        }
        audiences.close();
    }
}
