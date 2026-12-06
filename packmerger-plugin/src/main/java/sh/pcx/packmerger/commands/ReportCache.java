package sh.pcx.packmerger.commands;

import java.io.File;
import java.util.List;

/**
 * The last report of a command that inspects the merged pack ({@code /pm lint},
 * {@code /pm diff}), kept for its page arguments. A report belongs to the merged pack it
 * was made from: once the output file changed (a new merge), it is stale and the command
 * runs again instead of serving the old pages.
 */
final class ReportCache {

    private record Entry(List<String> lines, long lastModified, long length) {}

    private volatile Entry entry;

    /** Remembers {@code lines} as the report of {@code output} as it is now. */
    void put(File output, List<String> lines) {
        entry = new Entry(List.copyOf(lines), output.lastModified(), output.length());
    }

    /** @return the report of {@code output} if it has not changed since, else {@code null} */
    List<String> get(File output) {
        Entry e = entry;
        if (e == null || !output.isFile()) return null;
        return e.lastModified() == output.lastModified() && e.length() == output.length() ? e.lines() : null;
    }
}
