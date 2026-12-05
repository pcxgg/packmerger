package sh.pcx.packmerger.config;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/**
 * One {@code distribution.variants} entry: clients whose protocol number lies in
 * {@code [minProtocol, maxProtocol]} get the pack built for {@code packFormat}.
 *
 * @param name        the entry's key (letters, digits, {@code -}, {@code _}); used in file
 *                    names, S3 keys and Polymath ids
 * @param minProtocol lowest client protocol (inclusive)
 * @param maxProtocol highest client protocol (inclusive)
 * @param packFormat  the resource pack format of those clients
 */
public record VariantBand(String name, int minProtocol, int maxProtocol, int packFormat) {

    private static final Pattern NAME = Pattern.compile("[A-Za-z0-9_-]{1,32}");

    /**
     * Parses one entry.
     *
     * @param protocols {@code "763-765"} or {@code "767"}
     * @throws IllegalArgumentException with the reason when the entry is invalid
     */
    public static VariantBand parse(String name, String protocols, int packFormat) {
        if (name == null || !NAME.matcher(name).matches()) {
            throw new IllegalArgumentException("the name may only use letters, digits, '-' and '_' (at most 32)");
        }
        if (protocols == null || protocols.isBlank()) {
            throw new IllegalArgumentException("'protocols' is missing (e.g. \"763-765\")");
        }
        String p = protocols.trim();
        int min;
        int max;
        try {
            int dash = p.indexOf('-', 1);
            if (dash < 0) {
                min = max = Integer.parseInt(p);
            } else {
                min = Integer.parseInt(p.substring(0, dash).trim());
                max = Integer.parseInt(p.substring(dash + 1).trim());
            }
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("'protocols' must be a protocol number or a range like \"763-765\"");
        }
        if (min < 0 || max < min) {
            throw new IllegalArgumentException("'protocols' must be a non-negative range with min <= max");
        }
        if (packFormat < 1) {
            throw new IllegalArgumentException("'pack-format' must be 1 or more");
        }
        return new VariantBand(name, min, max, packFormat);
    }

    /** @return {@code true} if the two bands share a protocol number */
    public boolean overlaps(VariantBand other) {
        return minProtocol <= other.maxProtocol && other.minProtocol <= maxProtocol;
    }

    /**
     * Drops bands that overlap an earlier one (the earlier one would always win anyway).
     *
     * @param warn receives a message per dropped band
     */
    public static List<VariantBand> withoutOverlaps(List<VariantBand> bands, Consumer<String> warn) {
        List<VariantBand> kept = new ArrayList<>();
        for (VariantBand b : bands) {
            VariantBand clash = kept.stream().filter(b::overlaps).findFirst().orElse(null);
            if (clash != null) {
                warn.accept("distribution.variants." + b.name() + " overlaps '" + clash.name()
                        + "' (protocols " + clash.minProtocol() + "-" + clash.maxProtocol() + "); it is ignored");
            } else {
                kept.add(b);
            }
        }
        return List.copyOf(kept);
    }
}
