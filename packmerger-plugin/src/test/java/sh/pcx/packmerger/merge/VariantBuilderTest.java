package sh.pcx.packmerger.merge;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import static org.junit.jupiter.api.Assertions.*;

class VariantBuilderTest {

    @TempDir
    Path dir;

    private static JsonObject json(String s) {
        return JsonParser.parseString(s).getAsJsonObject();
    }

    private static final String MCMETA = """
            {"pack":{"pack_format":46,"supported_formats":[34,64],"description":"Merged"},
             "overlays":{"entries":[
               {"formats":[15,22],"directory":"old"},
               {"formats":{"min_inclusive":18,"max_inclusive":22},"directory":"mid"},
               {"min_format":55,"max_format":64,"directory":"new"}
             ]}}""";

    private File zip(Map<String, String> files) throws IOException {
        File f = dir.resolve("merged-" + files.hashCode() + ".zip").toFile();
        Map<String, byte[]> bytes = new LinkedHashMap<>();
        files.forEach((k, v) -> bytes.put(k, v.getBytes(StandardCharsets.UTF_8)));
        DeterministicZip.write(f, bytes, 6);
        return f;
    }

    private static Map<String, String> read(File zip) throws IOException {
        Map<String, String> out = new TreeMap<>();
        try (ZipFile zf = new ZipFile(zip)) {
            for (ZipEntry e : java.util.Collections.list(zf.entries())) {
                try (InputStream in = zf.getInputStream(e)) {
                    out.put(e.getName(), new String(in.readAllBytes(), StandardCharsets.UTF_8));
                }
            }
        }
        return out;
    }

    @Test
    void overlaysSufficeForOverlayAwareClientsInTheDeclaredRange() {
        JsonObject meta = json(MCMETA);
        assertEquals(VariantBuilder.Plan.SHARED, VariantBuilder.plan(meta, 34));
        assertEquals(VariantBuilder.Plan.SHARED, VariantBuilder.plan(meta, 64));
        assertEquals(VariantBuilder.Plan.SEPARATE, VariantBuilder.plan(meta, 22), "outside the declared range");
        assertEquals(VariantBuilder.Plan.SEPARATE, VariantBuilder.plan(meta, 75), "newer than the declared range");
        assertEquals(VariantBuilder.Plan.SEPARATE, VariantBuilder.plan(meta, 15), "1.20.1 does not read overlays");
        assertEquals(VariantBuilder.Plan.SEPARATE, VariantBuilder.plan(null, 46), "no pack.mcmeta");
    }

    @Test
    void declaredRangeReadsEveryNotation() {
        assertArrayEquals(new int[]{46, 46}, VariantBuilder.declaredRange(json("{\"pack_format\":46}")));
        assertArrayEquals(new int[]{34, 64}, VariantBuilder.declaredRange(json("{\"supported_formats\":[34,64]}")));
        assertArrayEquals(new int[]{34, 64},
                VariantBuilder.declaredRange(json("{\"supported_formats\":{\"min_inclusive\":34,\"max_inclusive\":64}}")));
        assertArrayEquals(new int[]{69, 84}, VariantBuilder.declaredRange(json("{\"min_format\":[69,0],\"max_format\":84}")));
        assertArrayEquals(new int[]{46, 84}, VariantBuilder.declaredRange(json("{\"pack_format\":46,\"max_format\":84}")));
        assertNull(VariantBuilder.declaredRange(json("{}")));
    }

    @Test
    void applicableOverlaysInListedOrder() {
        JsonObject meta = json(MCMETA);
        assertEquals(List.of("old"), VariantBuilder.applicableOverlays(meta, 15));
        assertEquals(List.of("old", "mid"), VariantBuilder.applicableOverlays(meta, 22));
        assertEquals(List.of("new"), VariantBuilder.applicableOverlays(meta, 64));
        assertEquals(List.of(), VariantBuilder.applicableOverlays(meta, 40));
    }

    @Test
    void separateVariantAppliesItsOverlaysAndDeclaresExactlyItsFormat() throws IOException {
        File merged = zip(Map.of(
                "pack.mcmeta", MCMETA,
                "assets/x/a.json", "root-a",
                "assets/x/b.json", "root-b",
                "old/assets/x/a.json", "old-a",
                "mid/assets/x/a.json", "mid-a",
                "mid/assets/x/c.json", "mid-c",
                "new/assets/x/b.json", "new-b"));
        File out = dir.resolve("legacy.zip").toFile();
        VariantBuilder.build(merged, 22, out, 6);

        Map<String, String> files = read(out);
        assertEquals("mid-a", files.get("assets/x/a.json"), "the later overlay wins, as on the client");
        assertEquals("root-b", files.get("assets/x/b.json"), "an overlay for other formats is not applied");
        assertEquals("mid-c", files.get("assets/x/c.json"));
        assertFalse(files.keySet().stream().anyMatch(k -> k.startsWith("old/") || k.startsWith("mid/")
                || k.startsWith("new/")), "overlay folders are left out: " + files.keySet());

        JsonObject meta = json(files.get("pack.mcmeta"));
        assertEquals(22, meta.getAsJsonObject("pack").get("pack_format").getAsInt());
        assertFalse(meta.getAsJsonObject("pack").has("supported_formats"));
        assertFalse(meta.has("overlays"));
        assertEquals("Merged", meta.getAsJsonObject("pack").get("description").getAsString());
    }

    @Test
    void sameInputGivesTheSameBytes() throws IOException {
        File merged = zip(Map.of("pack.mcmeta", MCMETA, "assets/x/a.json", "a", "old/assets/x/a.json", "o"));
        File a = dir.resolve("a.zip").toFile();
        File b = dir.resolve("b.zip").toFile();
        VariantBuilder.build(merged, 15, a, 6);
        VariantBuilder.build(merged, 15, b, 6);
        assertArrayEquals(Files.readAllBytes(a.toPath()), Files.readAllBytes(b.toPath()));
    }

    @Test
    void packWithoutMcmetaGetsOne() throws IOException {
        File merged = zip(Map.of("assets/x/a.json", "a"));
        File out = dir.resolve("v.zip").toFile();
        VariantBuilder.build(merged, 15, out, 6);
        Map<String, String> files = read(out);
        assertEquals(15, json(files.get("pack.mcmeta")).getAsJsonObject("pack").get("pack_format").getAsInt());
        assertEquals("a", files.get("assets/x/a.json"));
        assertNull(VariantBuilder.readMcmeta(merged));
    }

    @Test
    void readMcmetaReadsTheMergedPacksDeclaration() throws IOException {
        File merged = zip(Map.of("pack.mcmeta", MCMETA));
        assertEquals(46, VariantBuilder.readMcmeta(merged).getAsJsonObject("pack").get("pack_format").getAsInt());
        File broken = zip(Map.of("pack.mcmeta", "{not json"));
        assertNull(VariantBuilder.readMcmeta(broken));
    }

    @Test
    void formatBelow65DeclaresOnlyPackFormat() {
        JsonObject pack = VariantBuilder.flattenedMcmeta(json(MCMETA), 64).getAsJsonObject("pack");
        assertEquals(64, pack.get("pack_format").getAsInt());
        assertFalse(pack.has("min_format"));
        assertFalse(pack.has("max_format"));
        assertFalse(pack.has("supported_formats"));
        assertEquals("Merged", pack.get("description").getAsString());
    }

    @Test
    void format65AndNewerDeclaresMinAndMaxFormatWithoutTheOldFields() {
        for (int format : new int[] {65, 69, 84}) {
            JsonObject meta = VariantBuilder.flattenedMcmeta(json(MCMETA), format);
            JsonObject pack = meta.getAsJsonObject("pack");
            assertEquals(format, pack.get("min_format").getAsInt());
            assertEquals(format, pack.get("max_format").getAsInt());
            assertFalse(pack.has("pack_format"), "supports no format below 65: pack_format is not needed");
            assertFalse(pack.has("supported_formats"), "must be absent when no format below 65 is supported");
            assertFalse(meta.has("overlays"));
            assertEquals("Merged", pack.get("description").getAsString());
        }
    }

    @Test
    void separateVariantForANewClientCarriesMinAndMaxFormat() throws IOException {
        File merged = zip(Map.of("pack.mcmeta", "{\"pack\":{\"pack_format\":46,\"description\":\"x\"}}",
                "assets/a/x.txt", "x"));
        File out = dir.resolve("v.zip").toFile();
        VariantBuilder.build(merged, 69, out, 6);
        JsonObject pack = json(read(out).get("pack.mcmeta")).getAsJsonObject("pack");
        assertEquals(69, pack.get("min_format").getAsInt());
        assertEquals(69, pack.get("max_format").getAsInt());
        assertFalse(pack.has("pack_format"));
    }

    @Test
    void storePrecompressedStoresPngAndOggInTheVariantToo() throws IOException {
        File merged = zip(Map.of("pack.mcmeta", "{\"pack\":{\"pack_format\":46,\"description\":\"x\"}}",
                "assets/a/textures/t.png", "png-bytes-png-bytes-png-bytes",
                "assets/a/sounds/s.ogg", "ogg-bytes-ogg-bytes-ogg-bytes",
                "assets/a/models/m.json", "{\"a\":1,\"a2\":1,\"a3\":1,\"a4\":1}"));
        File stored = dir.resolve("stored.zip").toFile();
        File deflated = dir.resolve("deflated.zip").toFile();
        VariantBuilder.build(merged, 22, stored, 6, true);
        VariantBuilder.build(merged, 22, deflated, 6, false);
        try (ZipFile zf = new ZipFile(stored)) {
            assertEquals(ZipEntry.STORED, zf.getEntry("assets/a/textures/t.png").getMethod());
            assertEquals(ZipEntry.STORED, zf.getEntry("assets/a/sounds/s.ogg").getMethod());
            assertEquals(ZipEntry.DEFLATED, zf.getEntry("assets/a/models/m.json").getMethod());
        }
        try (ZipFile zf = new ZipFile(deflated)) {
            assertEquals(ZipEntry.DEFLATED, zf.getEntry("assets/a/textures/t.png").getMethod());
        }
        assertEquals(read(deflated), read(stored), "same content either way");
        File again = dir.resolve("again.zip").toFile();
        VariantBuilder.build(merged, 22, again, 6, true);
        assertArrayEquals(Files.readAllBytes(stored.toPath()), Files.readAllBytes(again.toPath()), "deterministic");
    }
}
