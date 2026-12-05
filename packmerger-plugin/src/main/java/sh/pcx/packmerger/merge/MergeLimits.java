package sh.pcx.packmerger.merge;

/**
 * Size caps for the merge ({@code merge.limits} in config.yml).
 *
 * <p>The merge holds every source file in memory until the output zip is written, so a
 * huge (or hostile, zip-bomb) pack used to be able to exhaust the server's heap. These
 * caps bound that: a pack that breaks one is left out of the merge as a whole, with a
 * message naming the cap and the setting to raise.</p>
 *
 * <p>{@code 0} disables a cap.</p>
 *
 * @param maxEntryBytes          largest uncompressed size of one file in a pack
 * @param maxTotalBytes          largest uncompressed size of everything the merge holds
 * @param maxEntries             most files the merge holds
 * @param maxRemoteDownloadBytes largest download of one remote pack (remote-packs,
 *                               URL-published plugin packs, API packs registered by URL)
 */
public record MergeLimits(long maxEntryBytes, long maxTotalBytes, int maxEntries, long maxRemoteDownloadBytes) {

    private static final long MB = 1024L * 1024L;

    /** Defaults: 128 MB per file, 1024 MB in total, 200 000 files, 512 MB per remote download. */
    public static final MergeLimits DEFAULT = ofMegabytes(128, 1024, 200_000, 512);

    /** No caps at all (tests, and callers that only need the reading logic). */
    public static final MergeLimits UNLIMITED = new MergeLimits(0, 0, 0, 0);

    public MergeLimits {
        maxEntryBytes = Math.max(0, maxEntryBytes);
        maxTotalBytes = Math.max(0, maxTotalBytes);
        maxEntries = Math.max(0, maxEntries);
        maxRemoteDownloadBytes = Math.max(0, maxRemoteDownloadBytes);
    }

    /** Builds limits from the megabyte values in config.yml (non-positive = unlimited). */
    public static MergeLimits ofMegabytes(long entryMb, long totalMb, int maxEntries, long remoteDownloadMb) {
        return new MergeLimits(Math.max(0, entryMb) * MB, Math.max(0, totalMb) * MB, maxEntries,
                Math.max(0, remoteDownloadMb) * MB);
    }

    /** @return {@code true} if a file of {@code size} bytes is over the per-file cap */
    public boolean entryTooLarge(long size) {
        return maxEntryBytes > 0 && size > maxEntryBytes;
    }

    /** @return {@code true} if holding {@code size} bytes in total is over the total cap */
    public boolean totalTooLarge(long size) {
        return maxTotalBytes > 0 && size > maxTotalBytes;
    }

    /** @return {@code true} if holding {@code count} files is over the file-count cap */
    public boolean tooManyEntries(long count) {
        return maxEntries > 0 && count > maxEntries;
    }

    /** @return {@code true} if a download of {@code size} bytes is over the remote cap */
    public boolean downloadTooLarge(long size) {
        return maxRemoteDownloadBytes > 0 && size > maxRemoteDownloadBytes;
    }

    /** Formats a byte count the way the cap messages show it (whole MB when exact). */
    public static String describe(long bytes) {
        if (bytes >= MB && bytes % MB == 0) return (bytes / MB) + " MB";
        if (bytes < 1024) return bytes + " B";
        if (bytes < MB) return String.format("%.1f KB", bytes / 1024.0);
        return String.format("%.1f MB", bytes / (double) MB);
    }
}
