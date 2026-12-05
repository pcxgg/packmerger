package sh.pcx.packmerger.platform;

import net.kyori.adventure.text.Component;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import sh.pcx.packmerger.platform.command.CommandSpec;

import java.util.UUID;

/**
 * Everything PackMerger does that differs between Paper (and Folia) and Spigot.
 *
 * <p>One implementation is chosen at startup by class detection ({@link Platforms#create}):
 * {@code sh.pcx.packmerger.platform.paper.PaperPlatform} on Paper and Folia (native
 * Adventure, Brigadier commands, region-aware schedulers) and
 * {@link sh.pcx.packmerger.platform.spigot.SpigotPlatform} on Spigot (adventure-platform-bukkit,
 * a Bukkit command, the Bukkit scheduler).</p>
 *
 * <p>Rules for code outside the platform packages:</p>
 * <ul>
 *   <li>Never call {@code sendMessage(Component)}, {@code kick(Component)},
 *       {@code sendResourcePacks}, Paper's schedulers or any other Paper-only API: the
 *       shared code is compiled against the Spigot API, so the build fails if it does.</li>
 *   <li>Text is Adventure ({@code net.kyori}) everywhere; hand it to {@link #sendMessage}.</li>
 *   <li>Touch a player only on its own thread: {@link Scheduler#runForPlayer}.</li>
 * </ul>
 */
public interface Platform {

    /** @return "Paper", "Folia" or "Spigot", for logs and {@code /pm status} */
    String name();

    /** @return the scheduler (region-aware on Folia) */
    Scheduler scheduler();

    /** Sends a message to a player or the console. Callable from any thread. */
    void sendMessage(CommandSender to, Component message);

    /**
     * Offers a resource pack to a player, leaving every other pack the client has
     * applied (another plugin's, a proxy's) untouched. Call on the player's thread.
     */
    void sendResourcePack(Player player, PackOffer offer);

    /** Removes one pack (by id) from the player's client. Call on the player's thread. */
    void removeResourcePack(Player player, UUID packId);

    /** Disconnects a player with a message. Call on the player's thread. */
    void kick(Player player, Component reason);

    /** @return the running Minecraft version, e.g. {@code 1.21.4} or {@code 26.3} */
    String minecraftVersion();

    /** @return PackMerger's own version, from its plugin descriptor */
    String pluginVersion();

    /** @return {@code true} while the server shuts down (always {@code false} where unknown) */
    boolean isStopping();

    /**
     * @return {@code true} if the server lets plugins talk to a connection in the
     *         configuration phase, before the player joins (Paper 1.21.7+ and Folia)
     */
    default boolean supportsConfigurationPhase() {
        return false;
    }

    /**
     * Hands every connection's configuration phase to {@code handler}. Call once, on
     * enable, and only when {@link #supportsConfigurationPhase()} is {@code true}.
     *
     * @throws UnsupportedOperationException where the server has no configuration-phase API
     */
    default void registerConfigurationPhase(ConfigurationPhaseHandler handler) {
        throw new UnsupportedOperationException(name() + " has no configuration-phase API");
    }

    /** Registers the command tree as {@code /<name>} plus its aliases. Call once, on enable. */
    void registerCommands(CommandSpec spec);

    /** Releases platform resources on disable. */
    void shutdown();
}
