package sh.pcx.packmerger.merge;

import java.util.Arrays;
import java.util.List;

/**
 * Lookup table from Minecraft version → expected resource-pack {@code pack_format}.
 *
 * <p>Mojang bumps the pack format whenever the resource-pack schema changes in a
 * backwards-incompatible way. A pack targeting a format higher than the server
 * renders assets against a schema the server doesn't understand — missing-texture
 * and missing-model crashes at runtime. A pack targeting a format much lower
 * also breaks: newer clients silently reject old overlays and models.</p>
 *
 * <p>Source: <a href="https://minecraft.wiki/w/Pack_format">minecraft.wiki — Pack format</a>.
 * Update this table when Mojang ships a new MC version; there's no way to derive
 * the mapping at runtime.</p>
 *
 * <p>Versions are compared by their numeric segments, not as string prefixes (a
 * prefix match read a future {@code 1.21.12} as {@code 1.21.1} and {@code 26.10} as
 * {@code 26.1}). See {@link #lookup} for how patch releases that have no entry of
 * their own are resolved, and {@link #noticeOnce} for the message logged when the
 * running version is not covered.</p>
 */
public final class PackFormatRegistry {

    private PackFormatRegistry() {}

    /**
     * A mapping from a Minecraft version to its resource-pack format. The version
     * is {@code <major>.<minor>} or {@code <major>.<minor>.<patch>}; see {@link #lookup}.
     */
    public record Entry(String minecraftPrefix, int packFormat) {}

    /** Registry table, newest first. */
    private static final List<Entry> TABLE = List.of(
            // 2026+ year-based scheme: <year>.<drop>[.<patch>]. Mojang switched
            // from 1.21.x to this after 1.21.11.
            // Values read from each Paper server jar's version.json (pack_version.resource_major).
            new Entry("26.3",    97),
            new Entry("26.2",    88),
            new Entry("26.1",    84),
            // Tail of the 1.21 line. Pack format gained minor versions in 1.21.9
            // (69.0); we track the integer major, which is what pack.mcmeta
            // declares and what the drift check compares.
            new Entry("1.21.11", 75),
            new Entry("1.21.10", 69),
            new Entry("1.21.9",  69),
            new Entry("1.21.8",  64),
            new Entry("1.21.7",  64),
            new Entry("1.21.6", 63),
            new Entry("1.21.5", 55),
            new Entry("1.21.4", 46),
            new Entry("1.21.3", 42),
            new Entry("1.21.2", 42),
            new Entry("1.21.1", 34),
            new Entry("1.21",   34),
            new Entry("1.20.6", 32),
            new Entry("1.20.5", 32),
            new Entry("1.20.4", 22),
            new Entry("1.20.3", 22),
            new Entry("1.20.2", 18),
            new Entry("1.20.1", 15),
            new Entry("1.20",   15),
            new Entry("1.19.4", 13),
            new Entry("1.19.3", 12),
            new Entry("1.19",   9)
    );

    /** How a version was resolved against the table. */
    public enum Match {
        /** The version (or, for the year-based scheme, its drop) is in the table. */
        EXACT,
        /**
         * The version is a patch release newer than anything the table lists for its
         * line; the format of the newest listed patch is assumed.
         */
        ASSUMED,
        /** Nothing in the table covers the version. */
        UNKNOWN
    }

    /**
     * Result of {@link #lookup}.
     *
     * @param packFormat     the expected pack format, or {@code -1} when {@link Match#UNKNOWN}
     * @param match          how it was resolved
     * @param matchedVersion the table entry used, or {@code null} when unknown
     */
    public record Lookup(int packFormat, Match match, String matchedVersion) {}

    private static final Lookup NOT_FOUND = new Lookup(-1, Match.UNKNOWN, null);

    /**
     * Resolves a Minecraft version to its pack format.
     *
     * <ul>
     *   <li>An entry for exactly that version wins.</li>
     *   <li>Otherwise the entry of the same {@code <major>.<minor>} line with the highest
     *       patch not above the version's is used: {@code 1.19.2} resolves to the
     *       {@code 1.19} entry, {@code 26.1.2} to {@code 26.1}.</li>
     *   <li>In the year-based scheme ({@code 26.x}) patch releases of a listed drop keep
     *       its format, so that is an {@link Match#EXACT} match. In the {@code 1.x}
     *       scheme patch releases did change the format, so a patch above everything
     *       listed for its line is only {@link Match#ASSUMED}.</li>
     *   <li>A version whose line is not listed at all is {@link Match#UNKNOWN}.</li>
     * </ul>
     *
     * @param mcVersion the running Minecraft version (e.g. {@code "1.21.4"} from
     *                  {@code Bukkit.getMinecraftVersion()}); a suffix such as
     *                  {@code -pre1} is ignored
     */
    public static Lookup lookup(String mcVersion) {
        int[] version = parse(mcVersion);
        if (version == null) return NOT_FOUND;

        Entry best = null;
        int bestPatch = -1;
        int lineMaxPatch = -1;
        for (Entry e : TABLE) {
            int[] entry = parse(e.minecraftPrefix());
            if (entry[0] != version[0] || entry[1] != version[1]) continue;
            lineMaxPatch = Math.max(lineMaxPatch, entry[2]);
            if (entry[2] <= version[2] && entry[2] > bestPatch) {
                best = e;
                bestPatch = entry[2];
            }
        }
        if (best == null) return NOT_FOUND;
        boolean legacyScheme = version[0] == 1;
        boolean beyondLine = version[2] > lineMaxPatch;
        return new Lookup(best.packFormat(), legacyScheme && beyondLine ? Match.ASSUMED : Match.EXACT,
                best.minecraftPrefix());
    }

    /** Parses {@code a.b[.c]} (ignoring any non-numeric suffix) into {@code [a, b, c]}; {@code null} if malformed. */
    private static int[] parse(String version) {
        if (version == null) return null;
        java.util.regex.Matcher m = VERSION.matcher(version.trim());
        if (!m.lookingAt()) return null;
        try {
            return new int[] {
                    Integer.parseInt(m.group(1)),
                    Integer.parseInt(m.group(2)),
                    m.group(3) == null ? 0 : Integer.parseInt(m.group(3)) };
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static final java.util.regex.Pattern VERSION =
            java.util.regex.Pattern.compile("(\\d+)\\.(\\d+)(?:\\.(\\d+))?");

    /**
     * @param mcVersion the running Minecraft version (e.g. {@code "1.21.4"} from
     *                  {@code Bukkit.getMinecraftVersion()})
     * @return the expected pack_format for that version, or {@code -1} if the
     *         version isn't in the registry
     */
    public static int forMinecraftVersion(String mcVersion) {
        return lookup(mcVersion).packFormat();
    }

    /**
     * The format to write into a generated pack.mcmeta: the running version's, or, when
     * the version is not in the table, the nearest end of the table (the newest known
     * format for a newer server, the oldest for an older one).
     */
    public static int formatOrNewest(String mcVersion) {
        Lookup found = lookup(mcVersion);
        if (found.packFormat() >= 0) return found.packFormat();
        Entry newest = TABLE.get(0);
        Entry oldest = TABLE.get(TABLE.size() - 1);
        int[] version = parse(mcVersion);
        return version != null && compare(version, parse(oldest.minecraftPrefix())) < 0
                ? oldest.packFormat() : newest.packFormat();
    }

    private static int compare(int[] a, int[] b) {
        for (int i = 0; i < 3; i++) {
            if (a[i] != b[i]) return Integer.compare(a[i], b[i]);
        }
        return 0;
    }

    /** Versions {@link #noticeOnce} has already produced a message for. */
    private static final java.util.Set<String> NOTICED = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /**
     * @return what an operator should know when {@code mcVersion} is not an exact table
     *         match (the pack-format check is off, or runs against an assumed format),
     *         or {@code null} when the version is covered
     */
    public static String coverageNotice(String mcVersion) {
        Lookup found = lookup(mcVersion);
        String newest = TABLE.get(0).minecraftPrefix();
        return switch (found.match()) {
            case EXACT -> null;
            case ASSUMED -> "Minecraft " + mcVersion + " is newer than the newest " + "version of its line in PackMerger's "
                    + "pack-format table (" + found.matchedVersion() + "); assuming pack format " + found.packFormat()
                    + " for the pack-format check and the generated pack.mcmeta. Update PackMerger if a newer "
                    + "release is available.";
            case UNKNOWN -> "Minecraft " + mcVersion + " is not in PackMerger's pack-format table (it covers "
                    + TABLE.get(TABLE.size() - 1).minecraftPrefix() + " to " + newest + "), so "
                    + "validation.pack-format-check is NOT running and a generated pack.mcmeta uses format "
                    + formatOrNewest(mcVersion) + ". Update PackMerger if a newer release is available.";
        };
    }

    /**
     * Like {@link #coverageNotice}, but returns the message only the first time it is
     * asked about a version, so callers can log it without repeating it on every merge.
     */
    public static String noticeOnce(String mcVersion) {
        String notice = coverageNotice(mcVersion);
        if (notice == null) return null;
        return NOTICED.add(String.valueOf(mcVersion)) ? notice : null;
    }

    /**
     * Classifies the severity of the gap between a pack's declared format and
     * the server's expected format.
     */
    public enum Drift {
        /** Exact match — pack will load correctly. */
        MATCH,
        /** Pack targets a slightly older or newer format; may load with rendering
         *  quirks. Warranted as a warning. */
        MINOR,
        /** Pack targets a format gap large enough that many assets will break.
         *  Warranted as an error. */
        MAJOR,
        /** Server version isn't in the registry — we can't check. */
        UNKNOWN
    }

    /** Minor-drift threshold: packs within this many format numbers are treated as a warning. */
    public static final int MINOR_DRIFT_THRESHOLD = 1;

    /**
     * @param packFormat       the {@code pack_format} declared by a pack.mcmeta
     * @param supportedFormats the optional {@code supported_formats} range, or
     *                         an empty list / {@code null} if the pack didn't
     *                         declare one. If supplied (as [min, max]), the
     *                         server's expected format falling inside the range
     *                         is treated as a MATCH regardless of {@code packFormat}.
     * @param mcVersion        the running Minecraft version
     */
    public static Drift classify(int packFormat, int[] supportedFormats, String mcVersion) {
        int expected = forMinecraftVersion(mcVersion);
        if (expected < 0) return Drift.UNKNOWN;

        // If the pack declares a supported range, honor it first.
        if (supportedFormats != null && supportedFormats.length == 2
                && expected >= supportedFormats[0] && expected <= supportedFormats[1]) {
            return Drift.MATCH;
        }

        int gap = Math.abs(packFormat - expected);
        if (gap == 0) return Drift.MATCH;
        if (gap <= MINOR_DRIFT_THRESHOLD) return Drift.MINOR;
        return Drift.MAJOR;
    }

    /** @return a human-readable summary of the registry, mostly for diagnostics. */
    public static String describe() {
        return "PackFormatRegistry: " + TABLE.size() + " entries ("
                + TABLE.get(0).minecraftPrefix() + " … " + TABLE.get(TABLE.size() - 1).minecraftPrefix() + ")";
    }

    /** Used by tests. */
    static List<Entry> registry() { return Arrays.asList(TABLE.toArray(new Entry[0])); }
}
