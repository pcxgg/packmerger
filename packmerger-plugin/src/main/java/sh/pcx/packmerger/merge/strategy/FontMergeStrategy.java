package sh.pcx.packmerger.merge.strategy;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import sh.pcx.packmerger.merge.JsonMerger;

import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * Merges font definition JSON files under {@code assets/<namespace>/font/}.
 *
 * <p>A font file declares an array of {@code providers} — each contributing glyphs
 * via a bitmap, TTF reference, or legacy_unicode source. Multiple packs routinely
 * add custom glyphs (chat icons, custom UI characters) to the default font; this
 * strategy concatenates {@code providers} so all of them coexist. High-priority
 * providers are listed first, which matters because Minecraft's font resolver
 * consults providers in array order.</p>
 *
 * <p>Concatenation cannot give two packs the same character: when a code point is
 * defined by a provider of each pack, the higher-priority pack's glyph is the one the
 * client draws and the other pack's glyph is unreachable. That is reported as a warning
 * (console, provenance note and {@code /pm inspect collisions}) naming both packs and
 * the code points, since the usual cause is two plugins picking the same private-use
 * characters. Only {@code bitmap} ({@code chars}) and {@code space} ({@code advances})
 * providers are inspected; {@code ttf}, {@code unihex} and {@code reference} providers
 * do not list their glyphs in the JSON.</p>
 */
public class FontMergeStrategy implements MergeStrategy {

    private static final String PROVIDERS_KEY = "providers";

    @Override
    public boolean matches(String path) {
        return path.toLowerCase().matches(OVERLAY_PREFIX + "assets/[^/]+/font/.+\\.json");
    }

    @Override
    public JsonObject merge(JsonObject high, JsonObject low, MergeContext ctx) {
        boolean highHas = high.has(PROVIDERS_KEY) && high.get(PROVIDERS_KEY).isJsonArray();
        boolean lowHas = low.has(PROVIDERS_KEY) && low.get(PROVIDERS_KEY).isJsonArray();

        if (!highHas && !lowHas) {
            return JsonMerger.deepMergeObjects(high, low);
        }

        JsonObject highWithout = copyWithout(high, PROVIDERS_KEY);
        JsonObject lowWithout = copyWithout(low, PROVIDERS_KEY);
        JsonObject result = JsonMerger.deepMergeObjects(highWithout, lowWithout);

        JsonArray highArr = highHas ? high.getAsJsonArray(PROVIDERS_KEY) : new JsonArray();
        JsonArray lowArr = lowHas ? low.getAsJsonArray(PROVIDERS_KEY) : new JsonArray();
        JsonArray merged = JsonMerger.concatArraysWithDedup(highArr, lowArr, JsonElement::toString);
        result.add(PROVIDERS_KEY, merged);
        warnGlyphCollisions(highArr, lowArr, ctx);
        return result;
    }

    /** How many colliding code points a warning lists before it says "and N more". */
    private static final int MAX_LISTED_GLYPHS = 8;

    /** Warns when a provider of each pack defines the same code point (identical providers aside). */
    private static void warnGlyphCollisions(JsonArray highArr, JsonArray lowArr, MergeContext ctx) {
        Set<String> highProviders = new java.util.HashSet<>();
        Set<Integer> highGlyphs = new TreeSet<>();
        for (JsonElement provider : highArr) {
            highProviders.add(provider.toString());
            highGlyphs.addAll(glyphsOf(provider));
        }
        Set<Integer> colliding = new TreeSet<>();
        for (JsonElement provider : lowArr) {
            if (highProviders.contains(provider.toString())) continue; // the same provider in both packs
            for (Integer glyph : glyphsOf(provider)) {
                if (highGlyphs.contains(glyph)) colliding.add(glyph);
            }
        }
        if (colliding.isEmpty()) return;
        ctx.warn("font glyph collision: " + colliding.size() + " character(s) are defined by both "
                + ctx.highLabel() + " and " + ctx.lowLabel() + " (" + describeGlyphs(colliding) + "); "
                + ctx.highLabel() + " wins, the other pack's glyphs for them are not shown");
    }

    /** Formats code points as {@code U+E001, U+E002, ... and N more}. */
    public static String describeGlyphs(Set<Integer> codePoints) {
        StringBuilder sb = new StringBuilder();
        int listed = 0;
        for (Integer cp : codePoints) {
            if (listed == MAX_LISTED_GLYPHS) break;
            if (listed++ > 0) sb.append(", ");
            sb.append(String.format("U+%04X", cp));
        }
        if (codePoints.size() > listed) sb.append(" and ").append(codePoints.size() - listed).append(" more");
        return sb.toString();
    }

    /**
     * The code points a font provider declares in its JSON: the {@code chars} rows of a
     * {@code bitmap} provider and the keys of a {@code space} provider's {@code advances}.
     * The padding characters U+0000 and space in {@code chars} are skipped (they mark
     * unused cells of the texture grid). Malformed providers yield an empty set.
     */
    public static Set<Integer> glyphsOf(JsonElement provider) {
        Set<Integer> out = new TreeSet<>();
        if (provider == null || !provider.isJsonObject()) return out;
        JsonObject obj = provider.getAsJsonObject();
        JsonElement chars = obj.get("chars");
        if (chars != null && chars.isJsonArray()) {
            for (JsonElement row : chars.getAsJsonArray()) {
                if (!row.isJsonPrimitive() || !row.getAsJsonPrimitive().isString()) continue;
                row.getAsString().codePoints().filter(cp -> cp != 0 && cp != ' ').forEach(out::add);
            }
        }
        JsonElement advances = obj.get("advances");
        if (advances != null && advances.isJsonObject()) {
            for (String key : advances.getAsJsonObject().keySet()) {
                if (key.codePointCount(0, key.length()) == 1) out.add(key.codePointAt(0));
            }
        }
        return out;
    }

    @Override
    public String name() {
        return "font";
    }

    private static JsonObject copyWithout(JsonObject source, String excludedKey) {
        JsonObject copy = new JsonObject();
        for (Map.Entry<String, JsonElement> entry : source.entrySet()) {
            if (!entry.getKey().equals(excludedKey)) {
                copy.add(entry.getKey(), entry.getValue().deepCopy());
            }
        }
        return copy;
    }
}
