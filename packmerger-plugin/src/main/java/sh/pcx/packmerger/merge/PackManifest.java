package sh.pcx.packmerger.merge;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.File;
import java.io.IOException;
import java.time.Instant;
import java.util.Collections;
import java.util.Enumeration;
import java.util.Map;
import java.util.TreeMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * What a pack zip contains: each file's CRC-32 and uncompressed size, plus the zip's
 * size and SHA-1. Read from the zip's central directory (no file is decompressed), and
 * small enough to keep one per published pack for {@code /pm diff}.
 *
 * @param sha1Hex     the zip's SHA-1
 * @param zipSize     the zip's size in bytes
 * @param publishedAt when it was published (or read, for a pack that is not published)
 * @param files       path to entry, sorted by path
 */
public record PackManifest(String sha1Hex, long zipSize, Instant publishedAt, Map<String, Entry> files) {

    /** One file: CRC-32 of its content and its uncompressed size. */
    public record Entry(long crc, long size) {}

    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();

    public PackManifest {
        files = Collections.unmodifiableMap(new TreeMap<>(files));
    }

    /** Reads a zip's central directory. */
    public static PackManifest of(File zip, String sha1Hex, Instant at) throws IOException {
        Map<String, Entry> files = new TreeMap<>();
        try (ZipFile zf = new ZipFile(zip)) {
            Enumeration<? extends ZipEntry> en = zf.entries();
            while (en.hasMoreElements()) {
                ZipEntry e = en.nextElement();
                if (e.isDirectory()) continue;
                files.put(e.getName().replace('\\', '/'), new Entry(e.getCrc(), e.getSize()));
            }
        }
        return new PackManifest(sha1Hex, zip.length(), at, files);
    }

    /** @return the sum of the files' uncompressed sizes */
    public long contentSize() {
        long total = 0;
        for (Entry e : files.values()) total += Math.max(0, e.size());
        return total;
    }

    public String toJson() {
        JsonObject root = new JsonObject();
        root.addProperty("sha1", sha1Hex);
        root.addProperty("zipSize", zipSize);
        root.addProperty("publishedAt", publishedAt.toString());
        JsonObject f = new JsonObject();
        for (Map.Entry<String, Entry> e : files.entrySet()) {
            com.google.gson.JsonArray pair = new com.google.gson.JsonArray();
            pair.add(e.getValue().crc());
            pair.add(e.getValue().size());
            f.add(e.getKey(), pair);
        }
        root.add("files", f);
        return GSON.toJson(root);
    }

    /** @throws IllegalArgumentException if {@code json} is not a manifest */
    public static PackManifest fromJson(String json) {
        try {
            JsonObject root = JsonParser.parseString(json).getAsJsonObject();
            Map<String, Entry> files = new TreeMap<>();
            for (Map.Entry<String, com.google.gson.JsonElement> e : root.getAsJsonObject("files").entrySet()) {
                com.google.gson.JsonArray pair = e.getValue().getAsJsonArray();
                files.put(e.getKey(), new Entry(pair.get(0).getAsLong(), pair.get(1).getAsLong()));
            }
            return new PackManifest(root.get("sha1").getAsString(), root.get("zipSize").getAsLong(),
                    Instant.parse(root.get("publishedAt").getAsString()), files);
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("not a pack manifest: " + e.getMessage(), e);
        }
    }
}
