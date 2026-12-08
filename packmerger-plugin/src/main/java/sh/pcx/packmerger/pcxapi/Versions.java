package sh.pcx.packmerger.pcxapi;

import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Version comparison and the two version patterns the PCX service sends: unsafe-version ranges
 * ({@code >=1.1.0 <1.1.3}) and Minecraft compatibility keys ({@code 26.3}, {@code 1.20.5-1.21.11}).
 * Stateless; any thread.
 */
public final class Versions {

    private static final Pattern COMPARATOR = Pattern.compile("(>=|<=|>|<|=)?(\\S+)");
    private static final Pattern NUMERIC = Pattern.compile("[0-9]+(\\.[0-9]+)*");
    private static final java.util.regex.Pattern LEADING_NUMBERS =
            java.util.regex.Pattern.compile("^\\d+(?:\\.\\d+)*");

    private Versions() {
    }

    /**
     * Compares dotted versions: numeric parts as numbers, a missing part as zero, anything else
     * as text. A version with a suffix ({@code 1.1.0-beta}) sorts before the plain one; null
     * sorts first.
     */
    public static int compare(String a, String b) {
        if (Objects.equals(a, b)) {
            return 0;
        }
        if (a == null) {
            return -1;
        }
        if (b == null) {
            return 1;
        }
        String[] aRelease = a.trim().split("-", 2);
        String[] bRelease = b.trim().split("-", 2);
        String[] ap = aRelease[0].split("\\.");
        String[] bp = bRelease[0].split("\\.");
        for (int i = 0; i < Math.max(ap.length, bp.length); i++) {
            String ai = i < ap.length ? ap[i] : "0";
            String bi = i < bp.length ? bp[i] : "0";
            int cmp;
            try {
                cmp = Long.compare(Long.parseLong(ai), Long.parseLong(bi));
            } catch (NumberFormatException e) {
                cmp = ai.compareTo(bi);
            }
            if (cmp != 0) {
                return cmp;
            }
        }
        boolean aPre = aRelease.length > 1;
        boolean bPre = bRelease.length > 1;
        if (aPre != bPre) {
            return aPre ? -1 : 1;
        }
        return aPre ? aRelease[1].compareTo(bRelease[1]) : 0;
    }

    /**
     * Whether {@code version} is inside {@code range}: space-separated comparators
     * ({@code >=a}, {@code <=a}, {@code >a}, {@code <a}, {@code =a} or a bare {@code a}), all of
     * which must hold. A blank or unreadable range matches nothing.
     */
    public static boolean inRange(String version, String range) {
        if (version == null || range == null || range.isBlank()) {
            return false;
        }
        for (String part : range.trim().split("\\s+")) {
            Matcher matcher = COMPARATOR.matcher(part);
            if (!matcher.matches()) {
                return false;
            }
            int cmp = compare(version, matcher.group(2));
            String op = matcher.group(1) == null ? "=" : matcher.group(1);
            boolean holds = switch (op) {
                case ">=" -> cmp >= 0;
                case "<=" -> cmp <= 0;
                case ">" -> cmp > 0;
                case "<" -> cmp < 0;
                default -> cmp == 0;
            };
            if (!holds) {
                return false;
            }
        }
        return true;
    }

    /**
     * Whether the running Minecraft version is covered by a compatibility key: an inclusive range
     * {@code 1.20.5-1.21.11}, or one version, which also covers its patch releases ({@code 26.3}
     * covers {@code 26.3} and {@code 26.3.1}).
     */
    public static boolean minecraftMatches(String minecraft, String key) {
        if (minecraft == null || key == null || key.isBlank()) {
            return false;
        }
        String k = key.trim();
        int dash = k.indexOf('-');
        if (dash > 0) {
            String low = k.substring(0, dash);
            String high = k.substring(dash + 1);
            if (NUMERIC.matcher(low).matches() && NUMERIC.matcher(high).matches()) {
                return compare(minecraft, low) >= 0 && compare(minecraft, high) <= 0;
            }
        }
        return compare(minecraft, k) == 0 || minecraft.startsWith(k + ".");
    }

    /**
     * The Minecraft version inside a Bukkit version: {@code 26.3} from {@code 26.3.build.273-stable}
     * (Paper 26.x) and {@code 1.21.4} from {@code 1.21.4-R0.1-SNAPSHOT}.
     */
    public static String minecraftOf(String bukkitVersion) {
        if (bukkitVersion == null) {
            return "";
        }
        // The leading run of numbers: Paper 26.x answers "26.3.build.273-stable", Spigot and older
        // Paper "1.21.4-R0.1-SNAPSHOT". Anything else is cut at the first dash, as before.
        java.util.regex.Matcher numbers = LEADING_NUMBERS.matcher(bukkitVersion);
        if (numbers.find()) {
            return numbers.group();
        }
        int dash = bukkitVersion.indexOf('-');
        return dash < 0 ? bukkitVersion : bukkitVersion.substring(0, dash);
    }
}
