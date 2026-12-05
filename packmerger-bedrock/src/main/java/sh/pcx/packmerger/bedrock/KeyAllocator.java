package sh.pcx.packmerger.bedrock;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Hands out Bedrock-safe keys ({@code [a-z0-9_]}) that stay unique even when two
 * different sources sanitise to the same text ({@code a:b_c} and {@code a_b:c} both
 * become {@code a_b_c}). The same source always gets the same key; a later source
 * whose key is taken gets {@code _2}, {@code _3}, ... appended.
 */
final class KeyAllocator {

    private final Map<String, String> bySource = new HashMap<>();
    private final Set<String> taken = new HashSet<>();

    /** @return the key for {@code source}, derived from {@code desired} (sanitised) on first use */
    String allocate(String source, String desired) {
        String existing = bySource.get(source);
        if (existing != null) return existing;
        String base = sanitize(desired);
        String key = base;
        for (int n = 2; !taken.add(key); n++) {
            key = base + "_" + n;
        }
        bySource.put(source, key);
        return key;
    }

    /** @return the key for a source whose desired key is the source itself */
    String allocate(String source) {
        return allocate(source, source);
    }

    static String sanitize(String s) {
        String out = s.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_]", "_");
        return out.isEmpty() ? "_" : out;
    }
}
