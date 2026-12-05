package sh.pcx.packmerger.merge;

/** Human-readable byte counts for console and chat output. */
public final class PackSizes {

    private PackSizes() {}

    /** @return e.g. {@code 512 B}, {@code 1.5 KB}, {@code 2.0 MB} */
    public static String format(long bytes) {
        long abs = Math.abs(bytes);
        String sign = bytes < 0 ? "-" : "";
        if (abs < 1024) return sign + abs + " B";
        if (abs < 1024 * 1024) return sign + String.format(java.util.Locale.ROOT, "%.1f KB", abs / 1024.0);
        if (abs < 1024L * 1024 * 1024) return sign + String.format(java.util.Locale.ROOT, "%.1f MB", abs / (1024.0 * 1024));
        return sign + String.format(java.util.Locale.ROOT, "%.1f GB", abs / (1024.0 * 1024 * 1024));
    }

    /** @return {@link #format} with an explicit sign, e.g. {@code +1.5 KB} or {@code -200 B} */
    public static String signed(long bytes) {
        return (bytes > 0 ? "+" : bytes == 0 ? "±" : "") + format(bytes);
    }
}
