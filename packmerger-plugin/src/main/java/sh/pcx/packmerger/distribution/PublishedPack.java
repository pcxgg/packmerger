package sh.pcx.packmerger.distribution;

import sh.pcx.packmerger.common.PackInfo;
import sh.pcx.packmerger.common.PackVariant;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * The pack PackMerger is currently offering to players: one immutable
 * {@code (url, sha1, uuid)} triple.
 *
 * <p>A record is only built after the upload provider has accepted the file, and it
 * is swapped in as a whole, so a player can never be sent a new hash with an old
 * URL (or the reverse). If an upload fails, the previous record simply stays live.</p>
 *
 * @param url               the public download URL returned by the upload provider
 * @param sha1              raw SHA-1 of the zip (20 bytes); defensively copied
 * @param packId            the stable pack UUID for this server (see {@link PackIdentity})
 * @param publishedAt       when the record went live
 * @param providerGeneration which upload-provider instance produced the URL; used to
 *                          detect that a re-initialised provider still needs the
 *                          existing pack re-published
 * @param variants          per-client-version variants ({@code distribution.variants}) that
 *                          have a zip of their own; clients outside them get this pack
 */
public record PublishedPack(String url, byte[] sha1, UUID packId, Instant publishedAt, int providerGeneration,
                            List<PackVariant> variants) {

    public PublishedPack {
        Objects.requireNonNull(url, "url");
        Objects.requireNonNull(packId, "packId");
        Objects.requireNonNull(publishedAt, "publishedAt");
        if (sha1 == null || sha1.length != 20) {
            throw new IllegalArgumentException("sha1 must be 20 bytes");
        }
        sha1 = sha1.clone();
        variants = variants == null ? List.of() : List.copyOf(variants);
    }

    /** A record without variants. */
    public PublishedPack(String url, byte[] sha1, UUID packId, Instant publishedAt, int providerGeneration) {
        this(url, sha1, packId, publishedAt, providerGeneration, List.of());
    }

    /**
     * The pack a client gets.
     *
     * @param protocol the client's protocol number, or negative when unknown
     * @return the URL and SHA-1 (hex) of the matching variant, else of this pack
     */
    public PackInfo forProtocol(int protocol) {
        return PackVariant.select(new PackInfo(url, sha1Hex()), variants, protocol);
    }

    /** @return this pack's URL followed by every variant's */
    public List<String> allUrls() {
        List<String> urls = new ArrayList<>();
        urls.add(url);
        for (PackVariant v : variants) urls.add(v.pack().url());
        return urls;
    }

    /** @return a copy of the raw SHA-1 bytes */
    @Override
    public byte[] sha1() {
        return sha1.clone();
    }

    /** @return lowercase hex SHA-1 (40 characters) */
    public String sha1Hex() {
        return HexFormat.of().formatHex(sha1);
    }

    /**
     * @return {@code true} if {@code other} carries the same pack bytes (same SHA-1) and the
     *         same variant contents for the same client bands
     */
    public boolean sameContentAs(PublishedPack other) {
        if (other == null || !Arrays.equals(sha1, other.sha1) || variants.size() != other.variants.size()) return false;
        for (int i = 0; i < variants.size(); i++) {
            PackVariant a = variants.get(i);
            PackVariant b = other.variants.get(i);
            if (a.minProtocol() != b.minProtocol() || a.maxProtocol() != b.maxProtocol()
                    || !Objects.equals(a.pack().sha1Hex(), b.pack().sha1Hex())) {
                return false;
            }
        }
        return true;
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof PublishedPack p && url.equals(p.url) && Arrays.equals(sha1, p.sha1)
                && packId.equals(p.packId) && publishedAt.equals(p.publishedAt)
                && providerGeneration == p.providerGeneration && variants.equals(p.variants);
    }

    @Override
    public int hashCode() {
        return Objects.hash(url, Arrays.hashCode(sha1), packId, publishedAt, providerGeneration, variants);
    }

    @Override
    public String toString() {
        return "PublishedPack[url=" + url + ", sha1=" + sha1Hex() + ", packId=" + packId
                + (variants.isEmpty() ? "" : ", variants=" + variants.size()) + "]";
    }
}
