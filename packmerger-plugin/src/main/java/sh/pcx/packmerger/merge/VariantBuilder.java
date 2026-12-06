package sh.pcx.packmerger.merge;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/**
 * Builds the per-client-version variant of a merged pack for one pack format
 * ({@code distribution.variants}).
 *
 * <p>Overlays suffice when the client understands them (pack format 18, Minecraft 1.20.2,
 * and newer) and the merged pack declares the client's format as supported: the client
 * then applies the overlays meant for it, and the merged pack itself serves that band
 * ({@link Plan#SHARED}). Otherwise ({@link Plan#SEPARATE}) a zip of its own is built:
 * the overlays whose range covers the format are applied to the root in their listed
 * order (a later overlay wins, as on the client), the overlay folders are left out, and
 * {@code pack.mcmeta} declares exactly that format, without overlays ({@code pack_format}
 * below format 65, {@code min_format}/{@code max_format} from 65 on).</p>
 *
 * <p>Entries are streamed from the merged zip, not held in memory, and written in sorted
 * order with fixed timestamps, so the same input always gives the same SHA-1.</p>
 */
public final class VariantBuilder {

    /** The first pack format whose clients read {@code overlays} and {@code supported_formats}. */
    public static final int OVERLAY_SUPPORT_FORMAT = 18;

    private static final String MCMETA = "pack.mcmeta";

    /** Whether a band needs a zip of its own. */
    public enum Plan {
        /** The merged pack serves the band (its overlays cover it). */
        SHARED,
        /** The band gets a flattened zip of its own. */
        SEPARATE
    }

    private VariantBuilder() {}

    /**
     * Decides how clients of pack format {@code format} are served.
     *
     * @param mcmeta the merged pack's {@code pack.mcmeta}, or {@code null} if it has none
     */
    public static Plan plan(JsonObject mcmeta, int format) {
        if (format < OVERLAY_SUPPORT_FORMAT || mcmeta == null) return Plan.SEPARATE;
        int[] range = declaredRange(packBlock(mcmeta));
        return range != null && format >= range[0] && format <= range[1] ? Plan.SHARED : Plan.SEPARATE;
    }

    /** Reads {@code pack.mcmeta} from a zip, or {@code null} if it is missing or not a JSON object. */
    public static JsonObject readMcmeta(File zip) throws IOException {
        try (ZipFile zf = new ZipFile(zip)) {
            ZipEntry e = zf.getEntry(MCMETA);
            if (e == null) return null;
            try (InputStream in = zf.getInputStream(e)) {
                JsonElement el = JsonParser.parseString(new String(in.readAllBytes(), StandardCharsets.UTF_8));
                return el.isJsonObject() ? el.getAsJsonObject() : null;
            } catch (RuntimeException malformed) {
                return null;
            }
        }
    }

    /**
     * Writes the flattened variant of {@code merged} for pack format {@code format} to
     * {@code out}.
     *
     * @param compressionLevel the deflate level (0-9)
     */
    public static void build(File merged, int format, File out, int compressionLevel) throws IOException {
        build(merged, format, out, compressionLevel, false);
    }

    /**
     * As {@link #build(File, int, File, int)}; with {@code storePrecompressed}
     * ({@code merge.optimization.store-precompressed}) PNG and OGG entries are STORED, as in
     * the merged pack.
     */
    public static void build(File merged, int format, File out, int compressionLevel, boolean storePrecompressed)
            throws IOException {
        try (ZipFile zf = new ZipFile(merged)) {
            JsonObject mcmeta = null;
            ZipEntry metaEntry = zf.getEntry(MCMETA);
            if (metaEntry != null) {
                try (InputStream in = zf.getInputStream(metaEntry)) {
                    JsonElement el = JsonParser.parseString(new String(in.readAllBytes(), StandardCharsets.UTF_8));
                    if (el.isJsonObject()) mcmeta = el.getAsJsonObject();
                } catch (RuntimeException malformed) {
                    mcmeta = null;
                }
            }
            List<String> overlays = applicableOverlays(mcmeta, format);
            List<String> allOverlays = overlayDirectories(mcmeta);

            // Output path -> source entry; later overlays replace what is already mapped.
            Map<String, String> sources = new TreeMap<>();
            for (Enumeration<? extends ZipEntry> en = zf.entries(); en.hasMoreElements(); ) {
                ZipEntry e = en.nextElement();
                if (e.isDirectory() || e.getName().equals(MCMETA)) continue;
                if (insideAny(e.getName(), allOverlays)) continue;
                sources.put(e.getName(), e.getName());
            }
            for (String dir : overlays) {
                String prefix = dir + "/";
                for (Enumeration<? extends ZipEntry> en = zf.entries(); en.hasMoreElements(); ) {
                    ZipEntry e = en.nextElement();
                    if (e.isDirectory() || !e.getName().startsWith(prefix)) continue;
                    String target = e.getName().substring(prefix.length());
                    if (!target.isEmpty() && !target.equals(MCMETA)) sources.put(target, e.getName());
                }
            }
            byte[] meta = flattenedMcmeta(mcmeta, format).toString().getBytes(StandardCharsets.UTF_8);
            sources.put(MCMETA, null);

            try (OutputStream os = new BufferedOutputStream(new FileOutputStream(out));
                 ZipOutputStream zos = new ZipOutputStream(os)) {
                zos.setLevel(compressionLevel);
                for (Map.Entry<String, String> e : sources.entrySet()) {
                    ZipEntry entry = DeterministicZip.entry(e.getKey());
                    if (storePrecompressed && e.getValue() != null && DeterministicZip.isPrecompressed(e.getKey())) {
                        // Size and CRC come from the source's central directory: still streamed.
                        ZipEntry source = zf.getEntry(e.getValue());
                        if (source.getSize() >= 0 && source.getCrc() >= 0) {
                            entry.setMethod(ZipEntry.STORED);
                            entry.setSize(source.getSize());
                            entry.setCompressedSize(source.getSize());
                            entry.setCrc(source.getCrc());
                        }
                    }
                    zos.putNextEntry(entry);
                    if (e.getValue() == null) {
                        zos.write(meta);
                    } else {
                        try (InputStream in = zf.getInputStream(zf.getEntry(e.getValue()))) {
                            in.transferTo(zos);
                        }
                    }
                    zos.closeEntry();
                }
            }
        }
    }

    /** The overlay directories that apply to {@code format}, in listed order. */
    static List<String> applicableOverlays(JsonObject mcmeta, int format) {
        List<String> dirs = new ArrayList<>();
        for (JsonObject entry : overlayEntries(mcmeta)) {
            String dir = directory(entry);
            if (dir == null) continue;
            int[] range = readIntRange(entry.get("formats"));
            if (range == null) {
                Integer min = readMajor(entry.get("min_format"));
                Integer max = readMajor(entry.get("max_format"));
                if (min != null || max != null) {
                    range = new int[] { min != null ? min : max, max != null ? max : min };
                }
            }
            if (range != null && format >= range[0] && format <= range[1]) dirs.add(dir);
        }
        return dirs;
    }

    private static List<String> overlayDirectories(JsonObject mcmeta) {
        List<String> dirs = new ArrayList<>();
        for (JsonObject entry : overlayEntries(mcmeta)) {
            String dir = directory(entry);
            if (dir != null) dirs.add(dir);
        }
        return dirs;
    }

    private static List<JsonObject> overlayEntries(JsonObject mcmeta) {
        List<JsonObject> out = new ArrayList<>();
        if (mcmeta == null || !mcmeta.has("overlays") || !mcmeta.get("overlays").isJsonObject()) return out;
        JsonElement entries = mcmeta.getAsJsonObject("overlays").get("entries");
        if (entries == null || !entries.isJsonArray()) return out;
        for (JsonElement el : entries.getAsJsonArray()) {
            if (el.isJsonObject()) out.add(el.getAsJsonObject());
        }
        return out;
    }

    private static String directory(JsonObject entry) {
        JsonElement d = entry.get("directory");
        if (d == null || !d.isJsonPrimitive()) return null;
        String dir = d.getAsString();
        return dir.isEmpty() || dir.contains("/") || dir.contains("..") ? null : dir;
    }

    private static boolean insideAny(String name, List<String> dirs) {
        for (String d : dirs) if (name.startsWith(d + "/")) return true;
        return false;
    }

    /**
     * The first resource pack format (Minecraft 1.21.9, 25w31a) whose clients require
     * {@code min_format} and {@code max_format} in {@code pack.mcmeta}. A pack that supports
     * no older format must not declare {@code supported_formats}; {@code pack_format} is
     * optional for it and required only to support older formats (minecraft.wiki,
     * Pack.mcmeta and Java Edition 25w31a).
     */
    public static final int MIN_MAX_FORMAT_REQUIRED = 65;

    /**
     * The variant's {@code pack.mcmeta}: the merged one declaring exactly {@code format},
     * without overlays. Below format 65 that is {@code pack_format}; from 65 on it is
     * {@code min_format} and {@code max_format} (no {@code pack_format} or
     * {@code supported_formats}), as those clients require.
     */
    static JsonObject flattenedMcmeta(JsonObject mcmeta, int format) {
        JsonObject out = mcmeta == null ? new JsonObject() : mcmeta.deepCopy();
        out.remove("overlays");
        JsonObject pack = out.has("pack") && out.get("pack").isJsonObject() ? out.getAsJsonObject("pack") : new JsonObject();
        pack.remove("supported_formats");
        pack.remove("min_format");
        pack.remove("max_format");
        pack.remove("pack_format");
        if (format >= MIN_MAX_FORMAT_REQUIRED) {
            pack.addProperty("min_format", format);
            pack.addProperty("max_format", format);
        } else {
            pack.addProperty("pack_format", format);
        }
        if (!pack.has("description")) pack.addProperty("description", "");
        out.add("pack", pack);
        return out;
    }

    private static JsonObject packBlock(JsonObject mcmeta) {
        JsonElement pack = mcmeta.get("pack");
        return pack != null && pack.isJsonObject() ? pack.getAsJsonObject() : new JsonObject();
    }

    /** The formats a pack block declares: min/max_format, supported_formats, else pack_format. */
    static int[] declaredRange(JsonObject pack) {
        Integer packFormat = readMajor(pack.get("pack_format"));
        int[] supported = readIntRange(pack.get("supported_formats"));
        Integer min = readMajor(pack.get("min_format"));
        Integer max = readMajor(pack.get("max_format"));
        if (min != null || max != null) {
            int lo = min != null ? min : supported != null ? supported[0] : packFormat != null ? packFormat : max;
            int hi = max != null ? max : supported != null ? supported[1] : packFormat != null ? packFormat : min;
            return new int[] { Math.min(lo, hi), Math.max(lo, hi) };
        }
        if (supported != null) return supported;
        return packFormat == null ? null : new int[] { packFormat, packFormat };
    }

    /** A format number: an int, or a {@code [major, minor]} array (major is used). */
    private static Integer readMajor(JsonElement el) {
        if (el == null || el.isJsonNull()) return null;
        try {
            if (el.isJsonPrimitive() && el.getAsJsonPrimitive().isNumber()) return el.getAsInt();
            if (el.isJsonArray() && !el.getAsJsonArray().isEmpty()) return el.getAsJsonArray().get(0).getAsInt();
        } catch (RuntimeException malformed) {
            return null;
        }
        return null;
    }

    /** {@code n}, {@code [min, max]} or {@code {min_inclusive, max_inclusive}}. */
    private static int[] readIntRange(JsonElement el) {
        if (el == null || el.isJsonNull()) return null;
        try {
            if (el.isJsonPrimitive() && el.getAsJsonPrimitive().isNumber()) {
                int n = el.getAsInt();
                return new int[] { n, n };
            }
            if (el.isJsonArray() && el.getAsJsonArray().size() == 2) {
                JsonArray arr = el.getAsJsonArray();
                int a = arr.get(0).getAsInt();
                int b = arr.get(1).getAsInt();
                return new int[] { Math.min(a, b), Math.max(a, b) };
            }
            if (el.isJsonObject() && el.getAsJsonObject().has("min_inclusive")
                    && el.getAsJsonObject().has("max_inclusive")) {
                int a = el.getAsJsonObject().get("min_inclusive").getAsInt();
                int b = el.getAsJsonObject().get("max_inclusive").getAsInt();
                return new int[] { Math.min(a, b), Math.max(a, b) };
            }
        } catch (RuntimeException malformed) {
            return null;
        }
        return null;
    }
}
