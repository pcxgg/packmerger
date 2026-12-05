package sh.pcx.packmerger.platform.paper;

import net.kyori.adventure.resource.ResourcePackInfo;
import net.kyori.adventure.resource.ResourcePackRequest;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import sh.pcx.packmerger.platform.ConfigurationPhaseHandler;
import sh.pcx.packmerger.platform.PackOffer;
import sh.pcx.packmerger.platform.Platform;
import sh.pcx.packmerger.platform.Scheduler;
import sh.pcx.packmerger.platform.command.CommandSpec;

import java.net.URI;
import java.util.UUID;

/**
 * The Paper and Folia platform layer: native Adventure, Adventure resource-pack requests,
 * Brigadier commands through the lifecycle API, region-aware schedulers. Created
 * reflectively by {@link sh.pcx.packmerger.platform.Platforms}, so nothing outside this
 * package links against the Paper API.
 */
public final class PaperPlatform implements Platform {

    private final JavaPlugin plugin;
    private final boolean folia;
    private final PaperScheduler scheduler;

    public PaperPlatform(JavaPlugin plugin, boolean folia) {
        this.plugin = plugin;
        this.folia = folia;
        this.scheduler = new PaperScheduler(plugin);
    }

    @Override
    public String name() {
        return folia ? "Folia" : "Paper";
    }

    @Override
    public Scheduler scheduler() {
        return scheduler;
    }

    @Override
    public void sendMessage(CommandSender to, Component message) {
        to.sendMessage(message);
    }

    @Override
    public void sendResourcePack(Player player, PackOffer offer) {
        ResourcePackInfo.Builder info = ResourcePackInfo.resourcePackInfo()
                .uri(URI.create(offer.url()))
                .id(offer.id());
        if (offer.sha1Hex() != null) info.hash(offer.sha1Hex());
        ResourcePackRequest.Builder request = ResourcePackRequest.resourcePackRequest()
                .packs(info.build())
                .replace(false)
                .required(offer.required());
        if (offer.prompt() != null) request.prompt(offer.prompt());
        player.sendResourcePacks(request.build());
    }

    @Override
    public void removeResourcePack(Player player, UUID packId) {
        player.removeResourcePacks(packId);
    }

    @Override
    public void kick(Player player, Component reason) {
        player.kick(reason);
    }

    @Override
    public String minecraftVersion() {
        return Bukkit.getMinecraftVersion();
    }

    @Override
    public String pluginVersion() {
        return plugin.getPluginMeta().getVersion();
    }

    @Override
    public boolean isStopping() {
        return Bukkit.isStopping();
    }

    @Override
    public boolean supportsConfigurationPhase() {
        return ConfigurationPhaseHook.available(plugin.getClass().getClassLoader());
    }

    @Override
    public void registerConfigurationPhase(ConfigurationPhaseHandler handler) {
        if (!supportsConfigurationPhase()) Platform.super.registerConfigurationPhase(handler);
        ConfigurationPhaseHook.register(plugin, handler);
    }

    @Override
    public void registerCommands(CommandSpec spec) {
        BrigadierCommands.register(plugin, spec);
    }

    @Override
    public void shutdown() {
        // Nothing to release: Adventure is the server's own.
    }
}
