package sh.pcx.packmerger.common;

import java.util.List;
import java.util.Objects;

/**
 * A per-client-version variant of a published pack: the pack clients whose protocol
 * number lies in {@code [minProtocol, maxProtocol]} get instead of the main one.
 *
 * <p>Shared by the backend (which builds and serves variants, {@code distribution.variants})
 * and the proxy plugins (which pick one by the connection's protocol).</p>
 *
 * @param name        the band's name from the backend config (informational)
 * @param minProtocol lowest client protocol number of the band (inclusive)
 * @param maxProtocol highest client protocol number of the band (inclusive)
 * @param pack        the variant's URL and SHA-1
 */
public record PackVariant(String name, int minProtocol, int maxProtocol, PackInfo pack) {

    public PackVariant {
        name = name == null ? "" : name;
        Objects.requireNonNull(pack, "pack");
        if (minProtocol > maxProtocol) {
            throw new IllegalArgumentException("minProtocol " + minProtocol + " > maxProtocol " + maxProtocol);
        }
    }

    /** @return {@code true} if a client of {@code protocol} belongs to this band */
    public boolean covers(int protocol) {
        return protocol >= minProtocol && protocol <= maxProtocol;
    }

    /**
     * Picks the pack for a client.
     *
     * @param main     the main pack
     * @param variants the variants, first match wins
     * @param protocol the client's protocol number, or a negative number when unknown
     * @return the first variant covering {@code protocol}, else {@code main}
     */
    public static PackInfo select(PackInfo main, List<PackVariant> variants, int protocol) {
        if (protocol < 0 || variants == null) return main;
        for (PackVariant v : variants) {
            if (v.covers(protocol) && v.pack().hasUrl()) return v.pack();
        }
        return main;
    }
}
