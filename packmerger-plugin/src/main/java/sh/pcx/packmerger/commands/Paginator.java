package sh.pcx.packmerger.commands;

import java.util.List;

/** Splits report lines into chat pages ({@code /pm lint <page>}, {@code /pm diff <page>}). */
public final class Paginator {

    /** Lines per chat page. */
    public static final int PAGE_SIZE = 10;

    private Paginator() {}

    /** @return how many pages {@code lines} lines fill (at least 1) */
    public static int pages(int lines) {
        return Math.max(1, (lines + PAGE_SIZE - 1) / PAGE_SIZE);
    }

    /** @return {@code page} clamped to {@code 1..pages(lines)} */
    public static int clamp(int page, int lines) {
        return Math.min(Math.max(1, page), pages(lines));
    }

    /** @return the lines of a 1-based page (out-of-range pages are clamped) */
    public static List<String> page(List<String> lines, int page) {
        int p = clamp(page, lines.size());
        int from = (p - 1) * PAGE_SIZE;
        return lines.subList(Math.min(from, lines.size()), Math.min(from + PAGE_SIZE, lines.size()));
    }
}
