package sh.pcx.packmerger.platform;

import net.kyori.adventure.text.Component;

import java.util.UUID;

/**
 * What PackMerger does when a connection is in the configuration phase, before the player
 * joins. Called by the platform layer ({@link Platform#registerConfigurationPhase}) on the
 * connection's own configuration thread, which may block: the connection does not continue
 * until the handler returns.
 */
public interface ConfigurationPhaseHandler {

    /**
     * @param player the connecting player's UUID
     * @param name   the connecting player's name (for logs)
     * @return the pack to offer now, or {@code null} to offer nothing (the join-time send
     *         then works as usual)
     */
    PackOffer offerFor(UUID player, String name);

    /** @return how long to wait for the client's final answer, in milliseconds */
    long timeoutMillis();

    /**
     * The client's final answer to {@code offer}.
     *
     * @param status the Adventure/Bukkit status name ({@code SUCCESSFULLY_LOADED},
     *               {@code DECLINED}, ...), or {@code null} if there was no final answer in time
     * @return a message to disconnect the player with, or {@code null} to let them join
     */
    Component onAnswer(UUID player, String name, PackOffer offer, String status);
}
