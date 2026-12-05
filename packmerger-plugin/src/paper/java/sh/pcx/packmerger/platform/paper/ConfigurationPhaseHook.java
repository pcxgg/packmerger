package sh.pcx.packmerger.platform.paper;

import com.destroystokyo.paper.profile.PlayerProfile;
import net.kyori.adventure.audience.Audience;
import net.kyori.adventure.resource.ResourcePackInfo;
import net.kyori.adventure.resource.ResourcePackRequest;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.event.Event;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.plugin.java.JavaPlugin;
import sh.pcx.packmerger.platform.ConfigurationPhaseHandler;
import sh.pcx.packmerger.platform.PackOffer;

import java.lang.reflect.Method;
import java.net.URI;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.logging.Level;

/**
 * Offers the pack in the configuration phase through Paper's
 * {@code AsyncPlayerConnectionConfigureEvent} (Paper 1.21.7+).
 *
 * <p>The event is newer than the Paper API PackMerger compiles against (1.21.4), so it is
 * looked up by name and its three accessors are called reflectively; everything else (the
 * Adventure request, the callback) is ordinary Paper API. The event runs on a thread of its
 * own per connection and the connection waits for it, so the handler blocks here until the
 * client answers or the timeout passes.</p>
 */
final class ConfigurationPhaseHook {

    static final String EVENT = "io.papermc.paper.event.connection.configuration.AsyncPlayerConnectionConfigureEvent";

    private ConfigurationPhaseHook() {}

    /** @return {@code true} if the running server has the configuration-phase event */
    static boolean available(ClassLoader loader) {
        try {
            Class.forName(EVENT, false, loader);
            return true;
        } catch (ClassNotFoundException | LinkageError e) {
            return false;
        }
    }

    static void register(JavaPlugin plugin, ConfigurationPhaseHandler handler) {
        Class<? extends Event> eventClass;
        Method getConnection;
        Method getAudience;
        Method getProfile;
        Method disconnect;
        try {
            eventClass = Class.forName(EVENT, true, plugin.getClass().getClassLoader()).asSubclass(Event.class);
            getConnection = eventClass.getMethod("getConnection");
            Class<?> connection = getConnection.getReturnType();
            getAudience = connection.getMethod("getAudience");
            getProfile = connection.getMethod("getProfile");
            disconnect = connection.getMethod("disconnect", Component.class);
        } catch (ReflectiveOperationException | LinkageError e) {
            throw new IllegalStateException("the configuration-phase API is not usable on this server", e);
        }
        Listener owner = new Listener() {};
        Bukkit.getPluginManager().registerEvent(eventClass, owner, EventPriority.NORMAL, (listener, event) -> {
            if (!eventClass.isInstance(event)) return;
            try {
                Object connection = getConnection.invoke(event);
                PlayerProfile profile = (PlayerProfile) getProfile.invoke(connection);
                UUID id = profile.getId();
                if (id == null) return;
                // A reconfiguration of a player already in the game keeps their packs.
                if (Bukkit.getPlayer(id) != null) return;
                String name = profile.getName() == null ? id.toString() : profile.getName();
                PackOffer offer = handler.offerFor(id, name);
                if (offer == null) return;
                Audience audience = (Audience) getAudience.invoke(connection);
                String status = offerAndWait(audience, offer, handler.timeoutMillis());
                Component kick = handler.onAnswer(id, name, offer, status);
                if (kick != null) disconnect.invoke(connection, kick);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (Exception e) {
                plugin.getLogger().log(Level.WARNING, "Configuration-phase pack offer failed; the pack is sent "
                        + "after join instead", e);
            }
        }, plugin, true);
    }

    /**
     * Sends the offer and waits for the client's final answer.
     *
     * @return the final status name, or {@code null} if none came within {@code timeoutMillis}
     */
    private static String offerAndWait(Audience audience, PackOffer offer, long timeoutMillis)
            throws InterruptedException {
        CompletableFuture<String> answer = new CompletableFuture<>();
        ResourcePackInfo.Builder info = ResourcePackInfo.resourcePackInfo()
                .uri(URI.create(offer.url()))
                .id(offer.id());
        if (offer.sha1Hex() != null) info.hash(offer.sha1Hex());
        ResourcePackRequest.Builder request = ResourcePackRequest.resourcePackRequest()
                .packs(info.build())
                .replace(false)
                .required(offer.required())
                .callback((packId, status, ignored) -> {
                    if (offer.id().equals(packId) && !status.intermediate()) answer.complete(status.name());
                });
        if (offer.prompt() != null) request.prompt(offer.prompt());
        audience.sendResourcePacks(request.build());
        try {
            return answer.get(timeoutMillis, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            return null;
        } catch (ExecutionException e) {
            return null; // never completed exceptionally
        }
    }
}
