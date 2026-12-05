package sh.pcx.packmerger.merge;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import sh.pcx.packmerger.merge.strategy.FontMergeStrategy;
import sh.pcx.packmerger.merge.strategy.MergeStrategy;
import sh.pcx.packmerger.merge.strategy.ModelMergeStrategy;
import sh.pcx.packmerger.merge.strategy.ModelPolicy;
import sh.pcx.packmerger.merge.strategy.PackMcmetaMergeStrategy;
import sh.pcx.packmerger.merge.strategy.SoundsMergeStrategy;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The merge core: priority, whole-or-nothing packs, size caps, entry-name filtering,
 * the invalid-JSON rule and the custom pack.mcmeta override.
 */
class PackAssemblerTest {

    private static final String MCMETA = "{\"pack\":{\"pack_format\":46,\"description\":\"x\"}}";

    private final List<String> warnings = new ArrayList<>();

    private final PackAssembler.Log log = new PackAssembler.Log() {
        @Override
        public void warning(String message) {
            warnings.add(message);
        }

        @Override
        public void debug(String message) {
        }
    };

    private static List<MergeStrategy> strategies() {
        return List.of(new PackMcmetaMergeStrategy(), new SoundsMergeStrategy(),
                new ModelMergeStrategy(() -> ModelPolicy.WHOLE_FILE), new FontMergeStrategy());
    }

    private PackAssembler assembler(MergeLimits limits) {
        return new PackAssembler(strategies(), limits, true, log);
    }

    /** Writes a zip whose entries are given as alternating name, content. */
    private static File zip(File dir, String name, Object... entries) throws IOException {
        File file = new File(dir, name);
        try (ZipOutputStream zos = new ZipOutputStream(new FileOutputStream(file))) {
            for (int i = 0; i < entries.length; i += 2) {
                zos.putNextEntry(new ZipEntry((String) entries[i]));
                Object content = entries[i + 1];
                zos.write(content instanceof byte[] b ? b : ((String) content).getBytes(StandardCharsets.UTF_8));
                zos.closeEntry();
            }
        }
        return file;
    }

    private static String text(Map<String, byte[]> out, String path) {
        return new String(out.get(path), StandardCharsets.UTF_8);
    }

    // ------------------------------------------------------------------ priority

    @Test
    void laterPackWinsPlainFiles_andStrategyFilesAreMerged(@TempDir File tmp) throws IOException {
        File low = zip(tmp, "low.zip", "pack.mcmeta", MCMETA,
                "assets/a/textures/x.png", "low",
                "assets/minecraft/sounds.json", "{\"e\":{\"sounds\":[\"low:e\"]}}");
        File high = zip(tmp, "high.zip",
                "assets/a/textures/x.png", "high",
                "assets/minecraft/sounds.json", "{\"e\":{\"sounds\":[\"high:e\"]}}");
        PackAssembler a = assembler(MergeLimits.UNLIMITED);

        assertFalse(a.addPack("low.zip", low).rejected());
        assertFalse(a.addPack("high.zip", high).rejected());
        Map<String, byte[]> out = a.finish();

        assertEquals("high", text(out, "assets/a/textures/x.png"));
        JsonArray sounds = JsonMerger.parseJson(text(out, "assets/minecraft/sounds.json"))
                .getAsJsonObject("e").getAsJsonArray("sounds");
        assertEquals(2, sounds.size());
        MergeProvenance prov = a.provenance().build(List.of("high.zip", "low.zip"), java.time.Instant.now());
        assertEquals("high.zip", prov.files().get("assets/minecraft/sounds.json").winner());
        assertTrue(prov.files().get("assets/minecraft/sounds.json").wasMerged());
    }

    @Test
    void wrapperFolderIsStripped_andJunkIsDropped(@TempDir File tmp) throws IOException {
        File pack = zip(tmp, "wrapped.zip", "MyPack/pack.mcmeta", MCMETA,
                "MyPack/assets/a/textures/x.png", "x", "MyPack/.DS_Store", "junk", "MyPack/.git/config", "junk");
        PackAssembler a = assembler(MergeLimits.UNLIMITED);

        a.addPack("wrapped.zip", pack);

        assertEquals(java.util.Set.of("pack.mcmeta", "assets/a/textures/x.png"), a.finish().keySet());
    }

    // ------------------------------------------------------------------ '..' entries

    @Test
    void entriesWithParentSegmentsAreSkipped(@TempDir File tmp) throws IOException {
        File pack = zip(tmp, "evil.zip", "pack.mcmeta", MCMETA,
                "../outside.txt", "x",
                "assets/../../etc/passwd", "x",
                "assets\\..\\win.txt", "x",
                "assets/a/textures/ok..png", "fine",
                "assets/a/textures/ok.png", "fine");
        PackAssembler a = assembler(MergeLimits.UNLIMITED);

        PackAssembler.Result r = a.addPack("evil.zip", pack);
        Map<String, byte[]> out = a.finish();

        assertFalse(r.rejected());
        assertEquals(java.util.Set.of("pack.mcmeta", "assets/a/textures/ok..png", "assets/a/textures/ok.png"),
                out.keySet(), "only '..' as a whole path segment is filtered");
        assertTrue(warnings.stream().anyMatch(w -> w.contains("3 entries") && w.contains("'..'")), warnings.toString());
    }

    @Test
    void hasParentSegment() {
        assertTrue(PackAssembler.hasParentSegment(".."));
        assertTrue(PackAssembler.hasParentSegment("../a"));
        assertTrue(PackAssembler.hasParentSegment("a/../b"));
        assertTrue(PackAssembler.hasParentSegment("a/.."));
        assertFalse(PackAssembler.hasParentSegment("a/..b/c"));
        assertFalse(PackAssembler.hasParentSegment("a/b..png"));
    }

    // ------------------------------------------------------------------ caps

    @Test
    void entryOverThePerFileCap_rejectsTheWholePack(@TempDir File tmp) throws IOException {
        File small = zip(tmp, "small.zip", "pack.mcmeta", MCMETA, "assets/a/textures/s.png", new byte[100]);
        File big = zip(tmp, "big.zip", "assets/a/textures/first.png", new byte[10],
                "assets/a/textures/huge.png", new byte[5000]);
        PackAssembler a = assembler(new MergeLimits(1024, 0, 0, 0));

        assertFalse(a.addPack("small.zip", small).rejected());
        PackAssembler.Result r = a.addPack("big.zip", big);

        assertTrue(r.rejected());
        assertTrue(r.rejection().contains("assets/a/textures/huge.png")
                && r.rejection().contains("merge.limits.max-entry-size-mb"), r.rejection());
        assertFalse(a.finish().containsKey("assets/a/textures/first.png"),
                "a rejected pack must not be half-applied");
        assertEquals(2, a.fileCount());
    }

    @Test
    void entryExactlyAtTheCapIsAccepted(@TempDir File tmp) throws IOException {
        File pack = zip(tmp, "edge.zip", "assets/a/textures/edge.png", new byte[1024]);
        PackAssembler a = assembler(new MergeLimits(1024, 0, 0, 0));

        assertFalse(a.addPack("edge.zip", pack).rejected());
    }

    @Test
    void totalCap_rejectsThePackThatWouldExceedIt_andKeepsEarlierPacks(@TempDir File tmp) throws IOException {
        File one = zip(tmp, "one.zip", "assets/a/textures/1.png", new byte[600]);
        File two = zip(tmp, "two.zip", "assets/a/textures/2.png", new byte[600]);
        File three = zip(tmp, "three.zip", "assets/a/textures/3.png", new byte[300]);
        PackAssembler a = assembler(new MergeLimits(0, 1000, 0, 0));

        assertFalse(a.addPack("one.zip", one).rejected());
        PackAssembler.Result r = a.addPack("two.zip", two);
        assertTrue(r.rejected());
        assertTrue(r.rejection().contains("merge.limits.max-total-size-mb"), r.rejection());
        assertFalse(a.addPack("three.zip", three).rejected(), "a later pack that fits is still merged");

        assertEquals(java.util.Set.of("assets/a/textures/1.png", "assets/a/textures/3.png"), a.finish().keySet());
        assertEquals(900, a.totalBytes());
    }

    @Test
    void packLargerThanTheTotalCapOnItsOwn_stopsReadingEarly(@TempDir File tmp) throws IOException {
        File pack = zip(tmp, "bomb.zip", "a.bin", new byte[700], "b.bin", new byte[700], "c.bin", new byte[700]);
        PackAssembler a = assembler(new MergeLimits(0, 1000, 0, 0));

        PackAssembler.Result r = a.addPack("bomb.zip", pack);

        assertTrue(r.rejected());
        assertTrue(r.rejection().contains("on its own"), r.rejection());
        assertEquals(0, a.fileCount());
    }

    @Test
    void entryCountCap(@TempDir File tmp) throws IOException {
        File one = zip(tmp, "one.zip", "a.txt", "a", "b.txt", "b");
        File two = zip(tmp, "two.zip", "c.txt", "c", "d.txt", "d");
        File many = zip(tmp, "many.zip", "1", "1", "2", "2", "3", "3", "4", "4");
        PackAssembler a = assembler(new MergeLimits(0, 0, 3, 0));

        assertFalse(a.addPack("one.zip", one).rejected());
        PackAssembler.Result second = a.addPack("two.zip", two);
        assertTrue(second.rejected());
        assertTrue(second.rejection().contains("merge.limits.max-entries"), second.rejection());
        assertTrue(a.addPack("many.zip", many).rejected(), "a pack with more entries than the cap is rejected");
        assertEquals(2, a.fileCount());
    }

    @Test
    void directoryPackHonoursTheCapsToo(@TempDir File tmp) throws IOException {
        File dir = new File(tmp, "folder-pack");
        Files.createDirectories(dir.toPath().resolve("assets/a/textures"));
        Files.writeString(dir.toPath().resolve("pack.mcmeta"), MCMETA);
        Files.write(dir.toPath().resolve("assets/a/textures/huge.png"), new byte[5000]);
        PackAssembler a = assembler(new MergeLimits(1024, 0, 0, 0));

        PackAssembler.Result r = a.addPack("folder-pack", dir);

        assertTrue(r.rejected());
        assertTrue(r.rejection().contains("huge.png"), r.rejection());
        assertEquals(0, a.fileCount());
    }

    @Test
    void corruptZipIsRejectedWithoutThrowing(@TempDir File tmp) throws IOException {
        File corrupt = new File(tmp, "corrupt.zip");
        Files.writeString(corrupt.toPath(), "this is not a zip");
        PackAssembler a = assembler(MergeLimits.DEFAULT);

        PackAssembler.Result r = a.addPack("corrupt.zip", corrupt);

        assertTrue(r.rejected());
        assertTrue(r.rejection().startsWith("could not be read"), r.rejection());
    }

    // ------------------------------------------------------------------ invalid JSON priority

    @Test
    void higherPriorityInvalidJson_winsAsRawBytes_andProvenanceSaysSo(@TempDir File tmp) throws IOException {
        File low = zip(tmp, "low.zip", "assets/minecraft/sounds.json", "{\"e\":{\"sounds\":[\"low:e\"]}}");
        File mid = zip(tmp, "mid.zip", "assets/minecraft/sounds.json", "{\"f\":{\"sounds\":[\"mid:f\"]}}");
        File high = zip(tmp, "high.zip", "assets/minecraft/sounds.json", "{ this is not json");
        PackAssembler a = assembler(MergeLimits.UNLIMITED);

        a.addPack("low.zip", low);
        a.addPack("mid.zip", mid);
        a.addPack("high.zip", high);
        Map<String, byte[]> out = a.finish();

        assertEquals("{ this is not json", text(out, "assets/minecraft/sounds.json"),
                "the lower packs' merged JSON must not overwrite the higher-priority file");
        MergeProvenance.FileRecord rec = a.provenance().build(List.of(), java.time.Instant.now())
                .files().get("assets/minecraft/sounds.json");
        assertEquals("high.zip", rec.winner());
        assertEquals(List.of("low.zip", "mid.zip", "high.zip"), rec.contributors());
        assertFalse(rec.wasMerged(), "the output is not a strategy merge any more");
        assertNull(rec.strategyName());
        assertTrue(rec.notes().stream().anyMatch(n -> n.contains("raw bytes") && n.contains("high.zip")
                && n.contains("mid.zip")), rec.notes().toString());
        assertTrue(warnings.stream().anyMatch(w -> w.contains("Invalid JSON")), warnings.toString());
    }

    @Test
    void lowerPriorityInvalidJson_isReplacedByHigherValidJson(@TempDir File tmp) throws IOException {
        File low = zip(tmp, "low.zip", "assets/minecraft/sounds.json", "not json at all");
        File high = zip(tmp, "high.zip", "assets/minecraft/sounds.json", "{\"e\":{\"sounds\":[\"high:e\"]}}");
        PackAssembler a = assembler(MergeLimits.UNLIMITED);

        a.addPack("low.zip", low);
        a.addPack("high.zip", high);
        Map<String, byte[]> out = a.finish();

        JsonObject merged = JsonMerger.parseJson(text(out, "assets/minecraft/sounds.json"));
        assertNotNull(merged, "the valid higher-priority JSON is the output");
        assertTrue(merged.has("e"));
        MergeProvenance.FileRecord rec = a.provenance().build(List.of(), java.time.Instant.now())
                .files().get("assets/minecraft/sounds.json");
        assertEquals("high.zip", rec.winner());
        assertTrue(rec.notes().stream().anyMatch(n -> n.contains("unparsable copy from low.zip")),
                rec.notes().toString());
    }

    @Test
    void invalidJsonBetweenTwoValidOnes_onlyTheTopOneSurvives(@TempDir File tmp) throws IOException {
        File low = zip(tmp, "low.zip", "assets/minecraft/sounds.json", "{\"low\":{\"sounds\":[\"l\"]}}");
        File mid = zip(tmp, "mid.zip", "assets/minecraft/sounds.json", "[1, 2, 3]");
        File high = zip(tmp, "high.zip", "assets/minecraft/sounds.json", "{\"high\":{\"sounds\":[\"h\"]}}");
        PackAssembler a = assembler(MergeLimits.UNLIMITED);

        a.addPack("low.zip", low);
        a.addPack("mid.zip", mid);
        a.addPack("high.zip", high);

        JsonObject merged = JsonMerger.parseJson(text(a.finish(), "assets/minecraft/sounds.json"));
        assertTrue(merged.has("high"));
        assertFalse(merged.has("low"), "mid outranked low and dropped it; high then replaces mid's raw bytes");
    }

    @Test
    void strategyThatThrows_doesNotAbortThePack(@TempDir File tmp) throws IOException {
        MergeStrategy exploding = new MergeStrategy() {
            @Override
            public boolean matches(String path) {
                return path.equals("boom.json");
            }

            @Override
            public JsonObject merge(JsonObject high, JsonObject low, sh.pcx.packmerger.merge.strategy.MergeContext ctx) {
                throw new IllegalStateException("Not a JSON Array");
            }

            @Override
            public String name() {
                return "exploding";
            }
        };
        File low = zip(tmp, "low.zip", "boom.json", "{\"from\":\"low\"}");
        File high = zip(tmp, "high.zip", "aaa.txt", "before", "boom.json", "{\"from\":\"high\"}", "zzz.txt", "after");
        PackAssembler a = new PackAssembler(List.of(exploding), MergeLimits.UNLIMITED, true, log);

        a.addPack("low.zip", low);
        PackAssembler.Result r = a.addPack("high.zip", high);
        Map<String, byte[]> out = a.finish();

        assertFalse(r.rejected());
        assertEquals("high", JsonMerger.parseJson(text(out, "boom.json")).get("from").getAsString());
        assertTrue(out.containsKey("aaa.txt") && out.containsKey("zzz.txt"),
                "files after the failing one are still applied");
        assertTrue(warnings.stream().anyMatch(w -> w.contains("could not be merged") && w.contains("wins whole")),
                warnings.toString());
    }

    // ------------------------------------------------------------------ pack.mcmeta

    @Test
    void customMcmeta_keepsMergedOverlaysAndFilter(@TempDir File tmp) throws IOException {
        File pack = zip(tmp, "qa.zip", "pack.mcmeta", """
                {
                  "pack": { "pack_format": 34, "description": "qa" },
                  "overlays": { "entries": [ { "directory": "legacy", "formats": [15, 45] } ] },
                  "filter": { "block": [ { "namespace": "minecraft", "path": "x" } ] }
                }""", "legacy/assets/a/textures/x.png", "x");
        PackAssembler a = assembler(MergeLimits.UNLIMITED);
        a.addPack("qa.zip", pack);

        a.applyCustomMcmeta("{\"pack\":{\"pack_format\":46,\"description\":\"Server\"}}"
                .getBytes(StandardCharsets.UTF_8), "<custom:pack.mcmeta>");
        JsonObject out = JsonMerger.parseJson(text(a.finish(), "pack.mcmeta"));

        assertEquals("Server", out.getAsJsonObject("pack").get("description").getAsString());
        assertEquals(46, out.getAsJsonObject("pack").get("pack_format").getAsInt());
        assertEquals("legacy", out.getAsJsonObject("overlays").getAsJsonArray("entries")
                .get(0).getAsJsonObject().get("directory").getAsString());
        assertEquals(1, out.getAsJsonObject("filter").getAsJsonArray("block").size());
        MergeProvenance.FileRecord rec = a.provenance().build(List.of(), java.time.Instant.now())
                .files().get("pack.mcmeta");
        assertEquals("<custom:pack.mcmeta>", rec.winner());
        assertFalse(rec.notes().isEmpty());
    }

    @Test
    void customMcmeta_withoutMergedOverlays_isUsedByteForByte(@TempDir File tmp) throws IOException {
        File pack = zip(tmp, "plain.zip", "pack.mcmeta", MCMETA);
        PackAssembler a = assembler(MergeLimits.UNLIMITED);
        a.addPack("plain.zip", pack);
        String custom = "{ \"pack\": {\"pack_format\": 46,   \"description\": \"spacing kept\"} }";

        a.applyCustomMcmeta(custom.getBytes(StandardCharsets.UTF_8), "<custom:pack.mcmeta>");

        assertEquals(custom, text(a.finish(), "pack.mcmeta"));
    }

    @Test
    void defaultMcmeta_usesTheServersFormat() {
        PackAssembler legacy = assembler(MergeLimits.UNLIMITED);
        assertTrue(legacy.ensurePackMcmeta(46));
        JsonObject old = JsonMerger.parseJson(text(legacy.finish(), "pack.mcmeta")).getAsJsonObject("pack");
        assertEquals(46, old.get("pack_format").getAsInt());
        assertFalse(old.has("min_format"));

        PackAssembler modern = assembler(MergeLimits.UNLIMITED);
        assertTrue(modern.ensurePackMcmeta(97));
        JsonObject now = JsonMerger.parseJson(text(modern.finish(), "pack.mcmeta")).getAsJsonObject("pack");
        assertEquals(97, now.get("min_format").getAsInt());
        assertEquals(97, now.get("max_format").getAsInt());
        assertFalse(now.has("pack_format"), "formats above 64 are declared with min_format/max_format");
        assertNotNull(PackValidator.resolveFormatDeclaration(now));
    }

    @Test
    void defaultMcmeta_isNotGeneratedWhenAPackHasOne(@TempDir File tmp) throws IOException {
        PackAssembler a = assembler(MergeLimits.UNLIMITED);
        a.addPack("p.zip", zip(tmp, "p.zip", "pack.mcmeta", MCMETA));

        assertFalse(a.ensurePackMcmeta(97));
        assertEquals(46, JsonMerger.parseJson(text(a.finish(), "pack.mcmeta"))
                .getAsJsonObject("pack").get("pack_format").getAsInt());
    }

    @Test
    void outputIsDeterministicAcrossRuns(@TempDir File tmp) throws Exception {
        File low = zip(tmp, "low.zip", "pack.mcmeta", MCMETA, "assets/a/textures/x.png", "low",
                "assets/minecraft/sounds.json", "{\"e\":{\"sounds\":[\"low:e\"]}}");
        File high = zip(tmp, "high.zip", "assets/minecraft/sounds.json", "{\"e\":{\"sounds\":[\"high:e\"]}}");
        Map<String, byte[]> first = new LinkedHashMap<>();
        Map<String, byte[]> second = new LinkedHashMap<>();
        for (Map<String, byte[]> target : List.of(first, second)) {
            PackAssembler a = assembler(MergeLimits.DEFAULT);
            a.addPack("low.zip", low);
            a.addPack("high.zip", high);
            target.putAll(a.finish());
        }
        File z1 = new File(tmp, "out1.zip");
        File z2 = new File(tmp, "out2.zip");
        DeterministicZip.write(z1, first, 6);
        DeterministicZip.write(z2, second, 6);

        assertArrayEquals(Files.readAllBytes(z1.toPath()), Files.readAllBytes(z2.toPath()));
    }
}
