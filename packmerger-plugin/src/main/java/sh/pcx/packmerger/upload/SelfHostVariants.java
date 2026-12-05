package sh.pcx.packmerger.upload;

import java.io.File;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * The per-client-version variants the self-host server serves next to the pack
 * ({@code distribution.variants}), each at {@code <pack URL>?variant=<sha1>}.
 *
 * <p>Variants are grouped by the main pack they were published with. The groups of the
 * pack served now and of the one served before stay available (downloads in flight, players
 * who were offered the previous record); older groups are dropped when the served pack
 * changes, and their snapshots may then be deleted.</p>
 *
 * <p>Thread-safe; free of the HTTP server so it can be unit tested.</p>
 */
final class SelfHostVariants {

    /** Query parameter that selects a variant. */
    static final String PARAM = "variant";

    /** Main pack SHA-1 -> (variant SHA-1 -> served pack), oldest group first. */
    private final Map<String, Map<String, PackHttpHandler.ServedPack>> groups = new LinkedHashMap<>();

    /** Adds a variant published with the main pack {@code mainSha1}. */
    synchronized void add(String mainSha1, PackHttpHandler.ServedPack variant) {
        groups.computeIfAbsent(String.valueOf(mainSha1), k -> new HashMap<>()).put(variant.sha1Hex(), variant);
    }

    /** @return the variant with this SHA-1 in any kept group, or {@code null} */
    synchronized PackHttpHandler.ServedPack find(String variantSha1) {
        if (variantSha1 == null) return null;
        for (Map<String, PackHttpHandler.ServedPack> group : groups.values()) {
            PackHttpHandler.ServedPack p = group.get(variantSha1);
            if (p != null) return p;
        }
        return null;
    }

    /** The served pack changed: keep only the groups of {@code keepMainSha1s}. */
    synchronized void retainGroups(Set<String> keepMainSha1s) {
        groups.keySet().retainAll(keepMainSha1s);
    }

    /** @return {@code true} if {@code file} is the snapshot of a kept variant */
    synchronized boolean holds(File file) {
        for (Map<String, PackHttpHandler.ServedPack> group : groups.values()) {
            for (PackHttpHandler.ServedPack p : group.values()) {
                if (p.file().equals(file)) return true;
            }
        }
        return false;
    }

    /** @return the {@code variant} parameter of a raw query string, or {@code null} */
    static String variantParam(String rawQuery) {
        if (rawQuery == null) return null;
        for (String param : rawQuery.split("&")) {
            if (param.startsWith(PARAM + "=")) return param.substring(PARAM.length() + 1);
        }
        return null;
    }

    /** @return {@code url} with {@code variant=<sha1>} added to its query */
    static String withVariant(String url, String sha1Hex) {
        int hash = url.indexOf('#');
        String base = hash < 0 ? url : url.substring(0, hash);
        String fragment = hash < 0 ? "" : url.substring(hash);
        return base + (base.contains("?") ? "&" : "?") + PARAM + "=" + sha1Hex + fragment;
    }
}
