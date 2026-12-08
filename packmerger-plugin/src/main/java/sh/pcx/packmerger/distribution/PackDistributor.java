package sh.pcx.packmerger.distribution;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerResourcePackStatusEvent;
import sh.pcx.packmerger.PackMergerBootstrap;
import sh.pcx.packmerger.PluginLogger;
import sh.pcx.packmerger.api.events.PackSentToPlayerEvent;
import sh.pcx.packmerger.config.ConfigManager;
import sh.pcx.packmerger.platform.ConfigurationPhaseHandler;
import sh.pcx.packmerger.platform.PackOffer;
import sh.pcx.packmerger.platform.Platform;

import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Sends the published pack to players and keeps delivery reliable.
 *
 * <ul>
 *   <li>The pack is sent on <b>every</b> join. The client drops server packs when it
 *       disconnects, and its own SHA-1 cache already avoids re-downloading an unchanged
 *       pack, so there is nothing to gain from skipping the send.</li>
 *   <li>Players who join before any pack is published are remembered and sent the pack
 *       as soon as the first one goes live ({@link #onPublished}).</li>
 *   <li>The pack carries a stable per-server UUID ({@link PackIdentity}); a resend
 *       replaces PackMerger's own pack and never touches packs from a proxy or other
 *       plugins.</li>
 *   <li>Status reports for PackMerger's pack drive a bounded self-heal resend on
 *       {@code FAILED_DOWNLOAD} / {@code DISCARDED}, and optional kick enforcement for
 *       required packs ({@link #handleStatus}).</li>
 * </ul>
 *
 * <p>Every Bukkit player call is made on that player's thread
 * ({@link sh.pcx.packmerger.platform.Scheduler#runForPlayer}), so methods here can be
 * called from any thread (Folia-safe). The offer itself goes through the
 * {@link Platform} (Adventure on Paper, Bukkit's pack API on Spigot).</p>
 *
 * @see sh.pcx.packmerger.listeners.PlayerJoinListener
 */
public class PackDistributor {

    private final PackMergerBootstrap plugin;
    private final PluginLogger logger;
    private final MiniMessage miniMessage = MiniMessage.miniMessage();
    private final DeliveryTracker tracker;
    private final BedrockPlayers bedrockPlayers = new BedrockPlayers();
    private final ConfigurationPhaseDelivery configurationPhase = new ConfigurationPhaseDelivery();
    private final ProxyHandshake proxyHandshake = new ProxyHandshake();
    private final ClientProtocols clientProtocols = new ClientProtocols();
    /** Set once the "variants without ViaVersion" notice was logged (reset by reload). */
    private final java.util.concurrent.atomic.AtomicBoolean warnedNoVia = new java.util.concurrent.atomic.AtomicBoolean();
    /** Set once a player got no acknowledgement in time, so the hint is logged once per reload. */
    private final java.util.concurrent.atomic.AtomicBoolean warnedNoAck = new java.util.concurrent.atomic.AtomicBoolean();

    public PackDistributor(PackMergerBootstrap plugin) {
        this.plugin = plugin;
        this.logger = plugin.getPluginLogger();
        this.tracker = new DeliveryTracker(plugin.getConfigManager().getRetryMaxAttempts());
    }

    /** Re-reads config values that the tracker caches (called after {@code /pm reload}). */
    public void reloadSettings() {
        tracker.setMaxAttempts(plugin.getConfigManager().getRetryMaxAttempts());
        warnedNoAck.set(false);
        warnedNoVia.set(false);
        noticeConfigurationPhase();
    }

    /** @return the proxy acknowledgements of this session ({@code distribution.proxy-handshake}) */
    public ProxyHandshake getProxyHandshake() {
        return proxyHandshake;
    }

    /**
     * @return {@code true} while the proxy handshake decides the join-time send:
     *         {@code proxy-handshake} on, a secret to authenticate the proxy, and distribution on
     */
    public boolean isProxyHandshakeActive() {
        ConfigManager config = plugin.getConfigManager();
        return config.isDistributionEnabled() && config.isProxyHandshake() && config.getProxySecret() != null;
    }

    /** @return ticks between a join and the join-time send (longer while waiting for the proxy) */
    public long joinSendDelayTicks() {
        ConfigManager config = plugin.getConfigManager();
        long delay = Math.max(1, config.getJoinDelayTicks());
        return isProxyHandshakeActive() ? Math.max(delay, config.getProxyHandshakeTimeoutTicks()) : delay;
    }

    /**
     * The join-time send (and the on-new-pack resend) with the proxy handshake: skipped when
     * the proxy acknowledged delivering the published pack to this player, sent otherwise.
     * Without the handshake this is {@link #sendPack}.
     */
    public void sendPackUnlessProxyDelivers(Player player, boolean forced) {
        PublishedPack pack = plugin.getPublishedPack();
        if (pack != null && isProxyHandshakeActive()) {
            UUID id = player.getUniqueId();
            sh.pcx.packmerger.common.PackInfo own = packFor(pack, id);
            switch (proxyHandshake.check(id, own.sha1Hex())) {
                case PROXY_DELIVERS -> {
                    tracker.onSent(id);
                    logger.debug("The proxy delivers the pack to " + player.getName() + "; not sending it from here");
                    return;
                }
                case DIFFERENT_PACK -> logger.info("The proxy delivers another pack to " + player.getName() + " ("
                        + proxyHandshake.acknowledgedSha1(id) + ") than this server publishes (" + own.sha1Hex()
                        + "); sending this server's pack");
                case NO_ACK -> {
                    if (warnedNoAck.compareAndSet(false, true)) {
                        logger.info("No acknowledgement from the proxy for " + player.getName() + " within "
                                + plugin.getConfigManager().getProxyHandshakeTimeoutTicks() + " ticks; sending the "
                                + "pack from this server (distribution.proxy-handshake). Is the PackMerger proxy "
                                + "plugin 1.4 or newer installed, with the same secret? Further misses are logged "
                                + "at debug level.");
                    } else {
                        logger.debug("No proxy acknowledgement for " + player.getName() + "; sending the pack");
                    }
                }
            }
        }
        sendPack(player, forced);
    }

    /** Set once the platform hands configuration phases to {@link #configurationPhaseHandler()}. */
    private volatile boolean configurationPhaseHooked;

    /**
     * Hooks the configuration phase where the server has the API (on enable, once). The
     * handler checks {@code distribution.configuration-phase} on every connection, so
     * switching it with {@code /pm reload} takes effect without a restart.
     */
    public void hookConfigurationPhase() {
        Platform platform = plugin.getPlatform();
        if (platform.supportsConfigurationPhase()) {
            try {
                platform.registerConfigurationPhase(configurationPhaseHandler());
                configurationPhaseHooked = true;
            } catch (RuntimeException e) {
                logger.warning("Could not hook the configuration phase (" + e.getMessage()
                        + "); the pack is sent after join instead");
            }
        }
        noticeConfigurationPhase();
    }

    /** @return {@code true} if configuration-phase offers can be made on this server */
    public boolean isConfigurationPhaseAvailable() {
        return configurationPhaseHooked;
    }

    /** @return the "Delivery" line of {@code /pm status} */
    public String describeDelivery() {
        PublishedPack pack = plugin.getPublishedPack();
        String path = describeDeliveryPath();
        int bands = plugin.getConfigManager().getVariantBands().size();
        if (bands == 0) return path;
        int separate = pack == null ? 0 : pack.variants().size();
        return path + "; " + bands + " client-version band(s), " + separate + " with a zip of their own"
                + (clientProtocols.available() ? "" : " (no ViaVersion: this server sends the main pack)");
    }

    private String describeDeliveryPath() {
        ConfigManager config = plugin.getConfigManager();
        if (!config.isDistributionEnabled()) return "off (distribution.enabled: false)";
        if (isProxyHandshakeActive()) {
            return "at join, unless the proxy acknowledges delivering the same pack within "
                    + config.getProxyHandshakeTimeoutTicks() + " ticks (proxy handshake)";
        }
        if (configurationPhaseActive(config)) {
            return configurationPhaseHooked ? "configuration phase, join-time fallback"
                    : "at join (configuration phase unavailable on " + plugin.getPlatform().name() + " "
                    + plugin.getPlatform().minecraftVersion() + ")";
        }
        return "at join";
    }

    private void noticeConfigurationPhase() {
        ConfigManager config = plugin.getConfigManager();
        if (!config.isConfigurationPhase()) return;
        if (!configurationPhaseHooked) {
            Platform platform = plugin.getPlatform();
            logger.info("distribution.configuration-phase is on, but " + platform.name() + " "
                    + platform.minecraftVersion() + " has no configuration-phase API (it needs Paper or Folia "
                    + "1.21.7 or newer); the pack is sent after join instead.");
        }
    }

    /** @return the per-session delivery state (awaiting players, resend counters) */
    public DeliveryTracker getTracker() {
        return tracker;
    }

    /** Called when a player joins: a new client session starts with no pack. */
    public void onJoin(Player player) {
        tracker.onJoin(player.getUniqueId());
    }

    /** Called when a player quits. */
    public void onQuit(Player player) {
        tracker.onQuit(player.getUniqueId());
        previewing.remove(player.getUniqueId());
        configurationPhase.forget(player.getUniqueId());
        proxyHandshake.forget(player.getUniqueId());
    }

    /**
     * Whether configuration-phase delivery applies now: switched on, distribution on, and
     * not left to the proxy ({@code distribution.proxy-handshake}).
     */
    private boolean configurationPhaseActive(ConfigManager config) {
        return config.isDistributionEnabled() && config.isConfigurationPhase() && !isProxyHandshakeActive();
    }

    /**
     * The handler the platform calls for every connection in the configuration phase
     * ({@code distribution.configuration-phase}). It offers the published pack and
     * remembers the answer for {@link #configurationPhaseAtJoin}.
     */
    public ConfigurationPhaseHandler configurationPhaseHandler() {
        return new ConfigurationPhaseHandler() {
            @Override
            public PackOffer offerFor(UUID player, String name) {
                ConfigManager config = plugin.getConfigManager();
                if (!configurationPhaseActive(config)) return null;
                PublishedPack pack = plugin.getPublishedPack();
                if (pack == null) return null; // sent once the first pack is published
                if (config.isSkipBedrockPlayers() && bedrockPlayers.isBedrock(player)) return null;
                logger.debug("Offering the resource pack to " + name + " in the configuration phase");
                return PackDistributor.this.offerFor(config, pack, player);
            }

            @Override
            public long timeoutMillis() {
                return plugin.getConfigManager().getConfigurationPhaseTimeoutSeconds() * 1000L;
            }

            @Override
            public Component onAnswer(UUID player, String name, PackOffer offer, String status) {
                DeliveryTracker.Status parsed = status == null ? null : DeliveryTracker.Status.of(status);
                ConfigurationPhaseDelivery.Outcome outcome = ConfigurationPhaseDelivery.outcomeOf(parsed);
                if (outcome == null) outcome = ConfigurationPhaseDelivery.Outcome.FAILED;
                configurationPhase.record(player, offer.sha1Hex(), offer.id(), outcome, Instant.now());
                ConfigManager config = plugin.getConfigManager();
                switch (outcome) {
                    case LOADED -> logger.debug(name + " loaded the resource pack in the configuration phase");
                    case DECLINED -> {
                        logger.info(name + " declined the resource pack (configuration phase)");
                        if (config.isRequired() && config.isEnforceRequired()) {
                            logger.info("Disconnecting " + name + ": declined the required resource pack "
                                    + "(distribution.enforce-required)");
                            return miniMessage.deserialize(config.getEnforceKickMessage());
                        }
                    }
                    case FAILED -> logger.info(name + " reported " + status + " for the resource pack in the "
                            + "configuration phase; sending it again after join");
                    case TIMED_OUT -> logger.info("No answer from " + name + " to the resource pack offer within "
                            + config.getConfigurationPhaseTimeoutSeconds() + " s of the configuration phase; "
                            + "letting them join and sending it again after join");
                }
                return null;
            }
        };
    }

    /**
     * Called on join, on the player's thread. Consumes the configuration-phase answer.
     *
     * @return {@code true} if the join-time send is not needed (the player already applied
     *         the published pack, or declined it while configuring)
     */
    public boolean configurationPhaseAtJoin(Player player) {
        PublishedPack pack = plugin.getPublishedPack();
        sh.pcx.packmerger.common.PackInfo own = pack == null ? null : packFor(pack, player.getUniqueId());
        ConfigurationPhaseDelivery.JoinAction action = configurationPhase.atJoin(player.getUniqueId(),
                own == null ? null : own.sha1Hex(), pack == null ? null : pack.packId(), Instant.now());
        switch (action) {
            case SKIP_LOADED -> {
                tracker.onSent(player.getUniqueId());
                logger.debug(player.getName() + " already applied the resource pack in the configuration phase");
                Bukkit.getPluginManager().callEvent(new PackSentToPlayerEvent(player, own.url(), own.sha1Hex(), false));
                return true;
            }
            case SKIP_DECLINED -> {
                tracker.onSent(player.getUniqueId());
                return true;
            }
            default -> {
                return false;
            }
        }
    }

    private PackOffer offerFor(ConfigManager config, PublishedPack pack, UUID player) {
        String promptMsg = config.getPromptMessage();
        Component prompt = promptMsg != null && !promptMsg.isEmpty() ? miniMessage.deserialize(promptMsg) : null;
        sh.pcx.packmerger.common.PackInfo own = packFor(pack, player);
        return new PackOffer(pack.packId(), own.url(), own.sha1Hex(), config.isRequired(), prompt);
    }

    /**
     * The pack this player's client gets: the per-client-version variant for their protocol
     * (from ViaVersion) when one was published, else the main pack.
     */
    sh.pcx.packmerger.common.PackInfo packFor(PublishedPack pack, UUID player) {
        if (pack.variants().isEmpty()) return pack.forProtocol(ClientProtocols.UNKNOWN);
        if (!clientProtocols.available()) {
            if (warnedNoVia.compareAndSet(false, true)) {
                logger.info("distribution.variants is set, but ViaVersion is not installed on this server, so it "
                        + "can't tell which client version a player has: everyone gets the main pack from this "
                        + "server. (A PackMerger proxy still picks the variant by the connection's protocol.)");
            }
            return pack.forProtocol(ClientProtocols.UNKNOWN);
        }
        return pack.forProtocol(clientProtocols.protocolOf(player));
    }

    /**
     * Sends the published pack to a player.
     *
     * <p>If nothing is published yet, the player is remembered and receives the pack
     * when the first one goes live. Floodgate (Bedrock) players are skipped when
     * {@code distribution.skip-bedrock-players} is on.</p>
     *
     * <p>Does nothing with {@code distribution.enabled: false}; {@link #applyPack} is
     * the admin send that ignores it.</p>
     *
     * @param player the player
     * @param forced {@code true} for sends an admin or a new-pack resend triggered
     *               (reported as {@link PackSentToPlayerEvent#bypassedCache()})
     */
    public void sendPack(Player player, boolean forced) {
        send(player, forced, false);
    }

    /**
     * {@code /pm apply}: sends the published pack to a player even with
     * {@code distribution.enabled: false}, which only turns off the automatic sends.
     *
     * @param player the player
     */
    public void applyPack(Player player) {
        send(player, true, true);
    }

    /**
     * Whether a send goes ahead: automatic sends follow {@code distribution.enabled},
     * an admin's {@code /pm apply} always does.
     */
    static boolean sendAllowed(boolean distributionEnabled, boolean adminApply) {
        return distributionEnabled || adminApply;
    }

    private void send(Player player, boolean forced, boolean adminApply) {
        ConfigManager config = plugin.getConfigManager();
        if (!sendAllowed(config.isDistributionEnabled(), adminApply)) return;
        // Any send of the published pack replaces a preview the player was shown.
        previewing.remove(player.getUniqueId());

        if (config.isSkipBedrockPlayers() && bedrockPlayers.isBedrock(player)) {
            logger.debug("Skipping Java resource pack for Bedrock player " + player.getName());
            return;
        }

        PublishedPack pack = plugin.getPublishedPack();
        if (pack == null) {
            tracker.markAwaiting(player.getUniqueId());
            logger.debug("No pack published yet; " + player.getName()
                    + " will be sent the pack as soon as the first one is published");
            return;
        }

        plugin.scheduler().runForPlayer(player, () -> deliver(player, config, pack, forced));
    }

    /** Runs on the player's region thread. */
    private void deliver(Player player, ConfigManager config, PublishedPack pack, boolean forced) {
        try {
            PackOffer offer = offerFor(config, pack, player.getUniqueId());

            Platform platform = plugin.getPlatform();
            if (!config.isUseAddResourcePack()) {
                // Replace mode: drop PackMerger's previous pack explicitly. Only our own
                // UUID is removed, so packs from a proxy or other plugins stay applied.
                platform.removeResourcePack(player, pack.packId());
            }
            platform.sendResourcePack(player, offer);
            tracker.onSent(player.getUniqueId());

            logger.debug("Sent resource pack to " + player.getName() + " (URL: " + offer.url() + ")");
            Bukkit.getPluginManager().callEvent(new PackSentToPlayerEvent(player, offer.url(), offer.sha1Hex(), forced));
        } catch (Exception e) {
            logger.warning("Failed to send resource pack to " + player.getName() + ": " + e.getMessage());
        }
    }

    /**
     * Sends the pack a BungeeCord proxy asked this server to deliver (a verified OFFER,
     * see {@link ProxyLink}). It goes out under the proxy's pack id, so it replaces the
     * proxy's previous pack in place and never touches this server's own pack. Sent
     * regardless of {@code distribution.enabled}; Bedrock players are still skipped.
     */
    public void sendProxyOffer(Player player, sh.pcx.packmerger.common.PackMessage offer) {
        if (plugin.getConfigManager().isSkipBedrockPlayers() && bedrockPlayers.isBedrock(player)) {
            logger.debug("Skipping the proxy's Java resource pack for Bedrock player " + player.getName());
            return;
        }
        plugin.scheduler().runForPlayer(player, () -> {
            try {
                plugin.getPlatform().sendResourcePack(player, new PackOffer(offer.packId(), offer.pack().url(),
                        offer.pack().hasHash() ? offer.pack().sha1Hex() : null, offer.required(),
                        offer.prompt().isBlank() ? null : Component.text(offer.prompt())));
            } catch (Exception e) {
                logger.warning("Failed to send the proxy's resource pack to " + player.getName() + ": " + e.getMessage());
            }
        });
    }

    /** Players shown a {@code /pm preview} candidate, with who to tell about its status. */
    private final java.util.Map<UUID, java.util.function.Consumer<String>> previewing =
            new java.util.concurrent.ConcurrentHashMap<>();

    /** @return the pack id PackMerger's own pack uses (the published one's, or this server's) */
    private UUID ownPackId() {
        PublishedPack pack = plugin.getPublishedPack();
        if (pack != null) return pack.packId();
        ConfigManager config = plugin.getConfigManager();
        return PackIdentity.of(config.getServerName(), config.isProxyNotify());
    }

    /**
     * Sends a {@code /pm preview} candidate to one player under PackMerger's own pack id, so
     * it replaces the published pack on that client only. Not required (no kick), no
     * self-heal resend; status reports go to {@code onStatus} instead of the tracker. Sent
     * whatever {@code distribution.enabled} says: an admin asked for it.
     */
    public void sendPreview(Player player, String url, String sha1Hex, java.util.function.Consumer<String> onStatus) {
        UUID packId = ownPackId();
        previewing.put(player.getUniqueId(), onStatus);
        plugin.scheduler().runForPlayer(player, () -> {
            try {
                Platform platform = plugin.getPlatform();
                if (!plugin.getConfigManager().isUseAddResourcePack()) platform.removeResourcePack(player, packId);
                platform.sendResourcePack(player, new PackOffer(packId, url, sha1Hex, false,
                        Component.text("PackMerger preview " + sha1Hex.substring(0, 8))));
                logger.debug("Sent the preview pack to " + player.getName() + " (URL: " + url + ")");
            } catch (Exception e) {
                previewing.remove(player.getUniqueId());
                logger.warning("Failed to send the preview pack to " + player.getName() + ": " + e.getMessage());
            }
        });
    }

    /** @return {@code true} if the player is being shown a preview candidate */
    public boolean isPreviewing(UUID player) {
        return previewing.containsKey(player);
    }

    /** Forgets a preview without sending anything (it was confirmed: the player has that pack). */
    public void forgetPreview(UUID player) {
        previewing.remove(player);
    }

    /**
     * Ends a preview: the player gets the published pack again, or, with none published,
     * the preview pack is removed.
     */
    public void endPreview(Player player) {
        if (previewing.remove(player.getUniqueId()) == null) return;
        if (plugin.getPublishedPack() != null && plugin.getConfigManager().isDistributionEnabled()) {
            sendPack(player, true);
            return;
        }
        UUID packId = ownPackId();
        plugin.scheduler().runForPlayer(player, () -> plugin.getPlatform().removeResourcePack(player, packId));
    }

    /** {@code /pm apply} without a player: {@link #applyPack} for every online player. */
    public void applyToAll() {
        for (Player player : Bukkit.getOnlinePlayers()) {
            applyPack(player);
        }
    }

    /**
     * Called after a pack record went live.
     *
     * <p>Players who joined before any pack existed are always sent it. If the content
     * changed ({@code isNewPack}), everyone else is handled per {@code on-new-pack.action}.</p>
     *
     * @param isNewPack {@code true} if the SHA-1 differs from the previously published pack
     */
    public void onPublished(boolean isNewPack) {
        List<UUID> awaiting = tracker.drainAwaiting();
        Set<UUID> flushed = new HashSet<>();
        for (UUID id : awaiting) {
            Player player = Bukkit.getPlayer(id);
            if (player != null && player.isOnline()) {
                logger.info("Sending the newly published pack to " + player.getName()
                        + " (joined before a pack was available)");
                sendPack(player, true);
                flushed.add(id);
            }
        }
        if (isNewPack) {
            onNewPack(flushed);
        }
    }

    /**
     * Handles online players when the pack content changed, per {@code on-new-pack.action}.
     *
     * @param alreadySent players that were just sent the pack and must not get it twice
     */
    private void onNewPack(Set<UUID> alreadySent) {
        ConfigManager config = plugin.getConfigManager();
        String action = config.getOnNewPackAction();

        switch (action.toLowerCase()) {
            case "resend" -> {
                logger.info("New pack detected, resending to all online players");
                boolean handshake = isProxyHandshakeActive();
                for (Player player : Bukkit.getOnlinePlayers()) {
                    if (alreadySent.contains(player.getUniqueId())) continue;
                    if (!handshake) {
                        sendPack(player, true);
                        continue;
                    }
                    // Give the proxy time to re-offer the new pack and acknowledge it.
                    plugin.scheduler().runForPlayerLater(player, () -> {
                        if (player.isOnline()) sendPackUnlessProxyDelivers(player, true);
                    }, null, config.getProxyHandshakeTimeoutTicks());
                }
            }
            case "notify" -> {
                String message = config.getNotifyMessage();
                if (message != null && !message.isEmpty()) {
                    Component component = miniMessage.deserialize(message);
                    // Runs on an upload thread: check the permission and message each
                    // player on their own region (Folia).
                    for (Player player : Bukkit.getOnlinePlayers()) {
                        if (alreadySent.contains(player.getUniqueId())) continue;
                        plugin.scheduler().runForPlayer(player, () -> {
                            if (player.hasPermission("packmerger.notify")) plugin.send(player, component);
                        });
                    }
                    logger.info("Notified online players about new resource pack");
                }
            }
            case "none" -> logger.debug("New pack detected, but on-new-pack action is 'none'");
            default -> logger.warning("Unknown on-new-pack action: " + action);
        }
    }

    /**
     * @return {@code true} if a status report with this pack id is about PackMerger's pack.
     *         A {@code null} id (should not happen on 1.20.3+) is treated as ours.
     */
    public boolean isOwnPack(UUID reportedId) {
        if (reportedId == null) return true;
        PublishedPack pack = plugin.getPublishedPack();
        if (pack != null && pack.packId().equals(reportedId)) return true;
        ConfigManager config = plugin.getConfigManager();
        return PackIdentity.of(config.getServerName(), config.isProxyNotify()).equals(reportedId);
    }

    /**
     * Reacts to the client's status report: self-heal resends, diagnostics and optional
     * required-pack enforcement. Reports for other plugins' packs are ignored.
     */
    public void handleStatus(PlayerResourcePackStatusEvent event) {
        Player player = event.getPlayer();
        String name = player.getName();
        if (!isOwnPack(event.getID())) {
            logger.debug(name + " resource pack status " + event.getStatus() + " for another pack ("
                    + event.getID() + "); ignored");
            return;
        }

        java.util.function.Consumer<String> preview = previewing.get(player.getUniqueId());
        if (preview != null) {
            // A /pm preview candidate: no self-heal resend or kick, just tell the admin.
            logger.debug(name + " resource pack status " + event.getStatus() + " for the preview");
            preview.accept(event.getStatus().name());
            return;
        }

        ConfigManager config = plugin.getConfigManager();
        DeliveryTracker.Decision decision = tracker.onStatus(player.getUniqueId(),
                DeliveryTracker.Status.of(event.getStatus().name()));

        switch (decision.action()) {
            case LOADED -> logger.debug(name + " successfully loaded the resource pack");
            case DECLINED -> {
                logger.info(name + " declined the resource pack");
                enforceRequired(player, "declined the required resource pack");
            }
            case RESEND -> {
                long delay = config.getRetryDelayTicks();
                logger.info("Resource pack " + event.getStatus() + " for " + name + "; resending in "
                        + delay + " ticks (attempt " + decision.attempt() + "/" + decision.maxAttempts() + ")");
                scheduleResend(player, delay);
            }
            case RESEND_ALREADY_PENDING ->
                    logger.debug(name + " reported " + event.getStatus() + " while a resend is already scheduled");
            case GAVE_UP -> {
                logger.warning("Resource pack delivery to " + name + " failed (last status " + event.getStatus()
                        + ") after " + decision.attempt() + " resend(s); giving up for this session. "
                        + "Check that the pack URL is reachable from the player's network ("
                        + urlForLog() + "). /pm apply " + name + " sends it again.");
                enforceRequired(player, "could not download the required resource pack");
            }
            case INVALID_URL -> logger.warning(name + " reported INVALID_URL for the resource pack ("
                    + urlForLog() + "). This is a hosting/URL configuration problem, not a timing one, "
                    + "so PackMerger does not retry: check upload.self-host.public-url (or your S3/Polymath URL) "
                    + "is a full http(s) URL the client can reach.");
            case FAILED_RELOAD -> logger.warning(name + " downloaded the resource pack but the client failed to "
                    + "apply it (FAILED_RELOAD). Downloading it again cannot fix this, so PackMerger does not retry: "
                    + "check that client's latest.log for the resource reload error and run /pm validate.");
            case NONE -> logger.debug(name + " resource pack status: " + event.getStatus());
        }
    }

    private String urlForLog() {
        PublishedPack pack = plugin.getPublishedPack();
        return pack == null ? "no pack published" : pack.url();
    }

    /** Re-sends after a delay on the player's entity scheduler (cancelled with the player). */
    private void scheduleResend(Player player, long delayTicks) {
        UUID id = player.getUniqueId();
        var task = plugin.scheduler().runForPlayerLater(player, () -> {
            tracker.resendFinished(id);
            if (player.isOnline()) sendPack(player, true);
        }, () -> tracker.resendFinished(id), Math.max(1, delayTicks));
        if (task == null) tracker.resendFinished(id);
    }

    /** Kicks the player when the pack is required and enforcement is enabled. */
    private void enforceRequired(Player player, String reason) {
        ConfigManager config = plugin.getConfigManager();
        if (!config.isRequired() || !config.isEnforceRequired()) return;
        Component message = miniMessage.deserialize(config.getEnforceKickMessage());
        logger.info("Kicking " + player.getName() + ": " + reason + " (distribution.enforce-required)");
        plugin.scheduler().runForPlayer(player, () -> {
            if (player.isOnline()) plugin.getPlatform().kick(player, message);
        });
    }
}
