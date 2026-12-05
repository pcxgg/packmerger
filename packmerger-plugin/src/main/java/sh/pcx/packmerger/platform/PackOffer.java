package sh.pcx.packmerger.platform;

import net.kyori.adventure.text.Component;

import java.util.HexFormat;
import java.util.Objects;
import java.util.UUID;

/**
 * One resource pack offer, independent of the platform API that sends it.
 *
 * @param id       the pack id the client keys it by (a resend under the same id replaces it)
 * @param url      the download URL
 * @param sha1Hex  the SHA-1 as 40 hex digits, or {@code null} when unknown (the client then
 *                 downloads it every time)
 * @param required {@code true} to make the client's prompt mandatory
 * @param prompt   the prompt text, or {@code null} for the client's default
 */
public record PackOffer(UUID id, String url, String sha1Hex, boolean required, Component prompt) {

    public PackOffer {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(url, "url");
        if (sha1Hex != null && !sha1Hex.matches("[0-9a-fA-F]{40}")) {
            throw new IllegalArgumentException("not a SHA-1: " + sha1Hex);
        }
    }

    /** @return the SHA-1 as 20 bytes, or {@code null} when unknown */
    public byte[] sha1Bytes() {
        return sha1Hex == null ? null : HexFormat.of().parseHex(sha1Hex);
    }
}
