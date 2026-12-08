package sh.pcx.packmerger.service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import sh.pcx.packmerger.config.ServiceSettings;
import sh.pcx.packmerger.pcxapi.PluginInfo;
import sh.pcx.packmerger.pcxapi.ServiceClient;
import sh.pcx.packmerger.pcxapi.Versions;
import sh.pcx.packmerger.pcxapi.PluginLog;

/**
 * What the PCX service's answer means for this server's admins: the update notice, the
 * announcements, and the compatibility and unsafe-version warnings. {@link #handle} turns each
 * answer into console lines; {@link #forJoin} into the messages a player with
 * {@code packmerger.service} is sent on join. Each part follows its switch under {@code service:}.
 *
 * <ul>
 *   <li>The update notice and the two warnings are logged once per server start (the check
 *   repeats every few hours and only a change is logged again) and shown on every admin join.</li>
 *   <li>An announcement is logged and shown once per id: its id is remembered in
 *   {@value #SHOWN_FILE}, so it is not repeated after a restart. A {@code critical} one is
 *   repeated on every start and is never remembered. Each admin sees each announcement once per
 *   server start, on their next join.</li>
 * </ul>
 *
 * <p>Any thread: {@link #handle} runs on the HTTP client's thread, {@link #forJoin} on the joining
 * player's.
 */
public final class ServiceNotices {

    /** The ids of announcements already shown, one per line, in the data folder. */
    public static final String SHOWN_FILE = "announcements-shown.txt";

    /** A message for an admin: a message key and its placeholders. */
    public record Notice(String key, Map<String, String> placeholders) {
    }

    private final PluginLog log;
    private final Supplier<ServiceSettings> settings;
    private final String running;
    private final String minecraft;
    private final Path shownFile;
    private final Set<String> remembered = new LinkedHashSet<>();
    /** What has been logged this start, so a repeated check only logs a change. */
    private final Set<String> logged = ConcurrentHashMap.newKeySet();
    /** The announcements of this start, for admins who join. */
    private final Map<String, PluginInfo.Announcement> current = new LinkedHashMap<>();
    /** Announcement ids each admin has been shown this start. */
    private final Map<UUID, Set<String>> shown = new ConcurrentHashMap<>();
    private volatile PluginInfo info;

    /**
     * @param running   this plugin's version
     * @param minecraft the server's Minecraft version ({@code 26.3})
     * @param dataFolder where {@value #SHOWN_FILE} is kept
     */
    public ServiceNotices(PluginLog log, Supplier<ServiceSettings> settings, String running, String minecraft,
                          Path dataFolder) {
        this.log = log;
        this.settings = settings;
        this.running = running;
        this.minecraft = minecraft;
        this.shownFile = dataFolder.resolve(SHOWN_FILE);
        try {
            if (Files.isRegularFile(shownFile)) {
                Files.readAllLines(shownFile, StandardCharsets.UTF_8).stream().map(String::strip)
                        .filter(line -> !line.isEmpty()).forEach(remembered::add);
            }
        } catch (IOException e) {
            log.debug("Cannot read " + SHOWN_FILE + ": " + e.getMessage());
        }
    }

    /** Logs what a new answer says. Any thread; never throws. */
    public synchronized void handle(PluginInfo answer) {
        info = answer;
        ServiceSettings on = settings.get();
        String name = answer.name() == null ? "PackMerger" : answer.name();
        if (on.updates()) {
            if (answer.newerThan(running)) {
                once("update:" + answer.latest(), () -> log.info(name + " " + answer.latest() + " is available (this "
                        + "server runs " + running + "): " + updateUrl(answer)
                        + (answer.latestNotes() == null ? "" : " - " + answer.latestNotes())));
            } else {
                log.debug(name + " is up to date (" + running + ")");
            }
        }
        if (on.compatibility()) {
            newerNeeded(answer).ifPresent(required -> once("needs:" + required,
                    () -> log.warn(name + " " + running + " does not support Minecraft " + minecraft + "; "
                            + required + " or newer does. Update: " + updateUrl(answer))));
            answer.unsafeFor(running).ifPresent(unsafe -> once("unsafe:" + unsafe.range(),
                    () -> log.warn(name + " " + running + " has a known problem"
                            + (unsafe.reason() == null ? "" : ": " + unsafe.reason())
                            + (unsafe.fixedIn() == null ? " (no fix yet)" : "; update to " + unsafe.fixedIn())
                            + ". " + ServiceClient.DOCS_URL)));
        }
        if (on.announcements()) {
            boolean remember = false;
            for (PluginInfo.Announcement announcement : answer.announcementsFor(running)) {
                boolean critical = announcement.level() == PluginInfo.Level.CRITICAL;
                if (current.containsKey(announcement.id()) || (!critical && remembered.contains(announcement.id()))) {
                    continue;
                }
                current.put(announcement.id(), announcement);
                String line = "[" + announcement.level().name().toLowerCase(Locale.ROOT) + "] "
                        + announcement.text() + (announcement.url() == null ? "" : " " + announcement.url());
                if (announcement.level() == PluginInfo.Level.INFO) {
                    log.info(line);
                } else {
                    log.warn(line);
                }
                if (!critical) {
                    remembered.add(announcement.id());
                    remember = true;
                }
            }
            if (remember) {
                saveShown();
            }
        }
    }

    /** What a player with {@code packmerger.service} is told on join. Any thread. */
    public List<Notice> forJoin(UUID player) {
        PluginInfo answer = info;
        if (answer == null) {
            return List.of();
        }
        ServiceSettings on = settings.get();
        List<Notice> out = new ArrayList<>();
        if (on.compatibility()) {
            newerNeeded(answer).ifPresent(required -> out.add(new Notice("service-incompatible",
                    Map.of("version", running, "minecraft", minecraft, "required", required,
                            "url", updateUrl(answer)))));
            answer.unsafeFor(running).ifPresent(unsafe -> out.add(new Notice(
                    unsafe.fixedIn() == null ? "service-unsafe-unfixed" : "service-unsafe",
                    Map.of("version", running, "reason", unsafe.reason() == null ? "" : unsafe.reason(),
                            "fixed", unsafe.fixedIn() == null ? "" : unsafe.fixedIn(),
                            "url", ServiceClient.DOCS_URL))));
        }
        if (on.updates() && answer.newerThan(running)) {
            out.add(new Notice("update-available", Map.of("latest", answer.latest(), "version", running,
                    "url", updateUrl(answer))));
        }
        if (on.announcements()) {
            List<PluginInfo.Announcement> announcements;
            synchronized (this) {
                announcements = List.copyOf(current.values());
            }
            Set<String> told = shown.computeIfAbsent(player, id -> ConcurrentHashMap.newKeySet());
            for (PluginInfo.Announcement announcement : announcements) {
                if (told.add(announcement.id())) {
                    out.add(new Notice(announcement.level() == PluginInfo.Level.CRITICAL
                            ? "service-announcement-critical" : "service-announcement",
                            Map.of("text", announcement.text(),
                                    "url", announcement.url() == null ? ServiceClient.DOCS_URL : announcement.url())));
                }
            }
        }
        return out;
    }

    /** The release this Minecraft version needs, when it is newer than the running one. */
    private Optional<String> newerNeeded(PluginInfo answer) {
        return answer.requiredFor(minecraft).filter(required -> Versions.compare(running, required) < 0);
    }

    private static String updateUrl(PluginInfo answer) {
        return answer.latestUrl() == null ? ServiceClient.DOWNLOAD_URL : answer.latestUrl();
    }

    private void once(String key, Runnable action) {
        if (logged.add(key)) {
            action.run();
        }
    }

    private void saveShown() {
        try {
            Files.writeString(shownFile, String.join("\n", remembered) + "\n", StandardCharsets.UTF_8);
        } catch (IOException e) {
            log.debug("Cannot write " + SHOWN_FILE + ": " + e.getMessage());
        }
    }
}
