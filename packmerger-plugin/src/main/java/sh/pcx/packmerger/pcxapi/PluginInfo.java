package sh.pcx.packmerger.pcxapi;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * The PCX service's answer to {@code GET /v1/plugins/<id>}: the latest release, announcements,
 * Minecraft compatibility, versions to avoid and the recent changelog. Fields the plugin does not
 * know are ignored; a list the answer leaves out is empty. Immutable; any thread.
 *
 * @param name          the plugin's display name
 * @param latest        the newest release
 * @param latestUrl     where to read about it and download it, null when the answer has none
 * @param latestNotes   one line about it, null when the answer has none
 * @param announcements the announcements inside their time window (not yet filtered by version)
 * @param minecraft     Minecraft version or range to the lowest plugin version supporting it
 * @param compatibilityNotes free text about compatibility, null when there is none
 * @param unsafe        plugin versions to avoid
 * @param changelog     the last releases, newest first
 */
public record PluginInfo(String name, String latest, String latestUrl, String latestNotes,
                         List<Announcement> announcements, Map<String, String> minecraft,
                         String compatibilityNotes, List<Unsafe> unsafe, List<Release> changelog) {

    /** How loud an announcement is. */
    public enum Level {
        INFO, WARNING, CRITICAL;

        static Level of(String text) {
            return switch (text == null ? "" : text) {
                case "critical" -> CRITICAL;
                case "warning" -> WARNING;
                default -> INFO;
            };
        }
    }

    /**
     * A message for the admins of servers running a range of versions.
     *
     * @param minVersion lowest version it is for, null for no lower bound
     * @param maxVersion highest version it is for, null for no upper bound
     */
    public record Announcement(String id, Level level, String text, String url, String minVersion,
                               String maxVersion) {

        /** Whether it is meant for a server running {@code version}. */
        public boolean appliesTo(String version) {
            return (minVersion == null || Versions.compare(version, minVersion) >= 0)
                    && (maxVersion == null || Versions.compare(version, maxVersion) <= 0);
        }
    }

    /**
     * A range of plugin versions with a known problem.
     *
     * @param fixedIn the first version without it, null while there is no fix
     */
    public record Unsafe(String range, String reason, String fixedIn) {
    }

    /** One release in the changelog. */
    public record Release(String version, String date, List<String> notes) {
    }

    public PluginInfo {
        announcements = List.copyOf(announcements);
        minecraft = Map.copyOf(minecraft);
        unsafe = List.copyOf(unsafe);
        changelog = List.copyOf(changelog);
    }

    /**
     * Reads an answer.
     *
     * @throws IllegalArgumentException when it is not JSON or has no {@code latest}
     */
    public static PluginInfo parse(String json) {
        if (!(Json.parse(json) instanceof Map<?, ?> root)) {
            throw new IllegalArgumentException("not a JSON object");
        }
        String latest = text(root.get("latest"));
        if (latest == null) {
            throw new IllegalArgumentException("no \"latest\" version");
        }
        List<Announcement> announcements = new ArrayList<>();
        for (Map<?, ?> a : objects(root.get("announcements"))) {
            String id = text(a.get("id"));
            String body = text(a.get("text"));
            if (id != null && body != null) {
                announcements.add(new Announcement(id, Level.of(text(a.get("level"))), body, text(a.get("url")),
                        text(a.get("min_version")), text(a.get("max_version"))));
            }
        }
        Map<String, String> minecraft = new LinkedHashMap<>();
        String compatibilityNotes = null;
        if (root.get("compatibility") instanceof Map<?, ?> compatibility) {
            if (compatibility.get("minecraft") instanceof Map<?, ?> table) {
                table.forEach((key, value) -> {
                    String version = text(value);
                    if (key instanceof String k && version != null) {
                        minecraft.put(k, version);
                    }
                });
            }
            compatibilityNotes = text(compatibility.get("notes"));
        }
        List<Unsafe> unsafe = new ArrayList<>();
        for (Map<?, ?> u : objects(root.get("unsafe_versions"))) {
            String range = text(u.get("range"));
            if (range != null) {
                unsafe.add(new Unsafe(range, text(u.get("reason")), text(u.get("fixed_in"))));
            }
        }
        List<Release> changelog = new ArrayList<>();
        for (Map<?, ?> r : objects(root.get("changelog"))) {
            String version = text(r.get("version"));
            if (version == null) {
                continue;
            }
            List<String> notes = new ArrayList<>();
            if (r.get("notes") instanceof List<?> list) {
                list.stream().map(PluginInfo::text).filter(n -> n != null).forEach(notes::add);
            }
            changelog.add(new Release(version, text(r.get("date")), notes));
        }
        return new PluginInfo(text(root.get("name")), latest, text(root.get("latest_url")),
                text(root.get("latest_notes")), announcements, minecraft, compatibilityNotes, unsafe, changelog);
    }

    /** Whether {@link #latest} is newer than {@code running}. */
    public boolean newerThan(String running) {
        return Versions.compare(running, latest) < 0;
    }

    /** The announcements meant for a server running {@code version}. */
    public List<Announcement> announcementsFor(String version) {
        return announcements.stream().filter(a -> a.appliesTo(version)).toList();
    }

    /**
     * The lowest plugin version that supports {@code minecraft}, when the compatibility table
     * covers it. With several matching keys, the highest of their versions.
     */
    public Optional<String> requiredFor(String minecraft) {
        String required = null;
        for (Map.Entry<String, String> entry : this.minecraft.entrySet()) {
            if (Versions.minecraftMatches(minecraft, entry.getKey())
                    && (required == null || Versions.compare(entry.getValue(), required) > 0)) {
                required = entry.getValue();
            }
        }
        return Optional.ofNullable(required);
    }

    /** The first unsafe range {@code version} is in, if any. */
    public Optional<Unsafe> unsafeFor(String version) {
        return unsafe.stream().filter(u -> Versions.inRange(version, u.range())).findFirst();
    }

    private static List<Map<?, ?>> objects(Object value) {
        List<Map<?, ?>> out = new ArrayList<>();
        if (value instanceof List<?> list) {
            for (Object item : list) {
                if (item instanceof Map<?, ?> map) {
                    out.add(map);
                }
            }
        }
        return out;
    }

    /** A non-blank string, trimmed, or null. */
    private static String text(Object value) {
        return value instanceof String s && !s.isBlank() ? s.trim() : null;
    }
}
