package sh.pcx.packmerger.merge;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.*;

class PackLinterTest {

    private static final String MCMETA = "{\"pack\":{\"pack_format\":46,\"description\":\"x\"}}";

    /** A PNG header (signature + IHDR) of the given size; enough for the size check. */
    private static byte[] png(int w, int h) {
        ByteBuffer b = ByteBuffer.allocate(33);
        b.put(new byte[] {(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1a, '\n'});
        b.putInt(13).put("IHDR".getBytes(StandardCharsets.US_ASCII)).putInt(w).putInt(h);
        return b.array();
    }

    private static File zip(File dir, Map<String, byte[]> files) throws IOException {
        File f = new File(dir, "pack-" + System.nanoTime() + ".zip");
        try (ZipOutputStream zos = new ZipOutputStream(new FileOutputStream(f))) {
            for (Map.Entry<String, byte[]> e : files.entrySet()) {
                zos.putNextEntry(new ZipEntry(e.getKey()));
                zos.write(e.getValue());
                zos.closeEntry();
            }
        }
        return f;
    }

    private static byte[] b(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    private static List<String> lines(PackLinter.Report r, PackLinter.Category c) {
        return r.findings().stream().filter(f -> f.category() == c).map(PackLinter.Finding::line).toList();
    }

    @Test
    void cleanPackHasNoFindings(@TempDir File tmp) throws IOException {
        Map<String, byte[]> files = new LinkedHashMap<>();
        files.put("pack.mcmeta", b(MCMETA));
        files.put("assets/x/models/item/sword.json", b("{\"parent\":\"minecraft:item/generated\",\"textures\":{\"layer0\":\"x:item/sword\"}}"));
        files.put("assets/x/textures/item/sword.png", png(16, 16));
        files.put("assets/x/items/sword.json", b("{\"model\":{\"type\":\"minecraft:model\",\"model\":\"x:item/sword\"}}"));
        PackLinter.Report r = new PackLinter(1024, null).lint(zip(tmp, files));
        assertEquals(List.of(), r.findings());
        assertEquals(1, r.notes().size(), "no index: the note says what is assumed");
    }

    @Test
    void reportsEachCategory(@TempDir File tmp) throws IOException {
        Map<String, byte[]> files = new LinkedHashMap<>();
        files.put("pack.mcmeta", b(MCMETA));
        files.put("assets/x/font/default.json", b("{\"providers\":["
                + "{\"type\":\"bitmap\",\"file\":\"x:font/a.png\",\"chars\":[\"\\uE000\"]},"
                + "{\"type\":\"bitmap\",\"file\":\"x:font/gone.png\",\"chars\":[\"\\uE000\"]}]}"));
        files.put("assets/x/textures/font/a.png", png(16, 16));
        files.put("assets/x/textures/item/Bad Name.png", png(16, 16));
        files.put("assets/X/textures/item/a.png", png(16, 16));
        files.put("assets/x/models/item/a.json", b("{\"parent\":\"x:item/nope\",\"textures\":{"
                + "\"layer0\":\"x:item/missing\",\"layer1\":\"x:custom/unstitched\",\"layer2\":\"#layer0\"}}"));
        files.put("assets/x/textures/custom/unstitched.png", png(16, 16));
        files.put("assets/x/blockstates/b.json", b("{\"variants\":{\"\":{\"model\":\"x:block/none\"}}}"));
        files.put("assets/x/items/c.json", b("{\"model\":{\"type\":\"minecraft:special\",\"base\":\"x:item/no_base\","
                + "\"model\":{\"type\":\"minecraft:head\"}}}"));
        files.put("assets/x/textures/block/huge.png", png(2048, 16));
        files.put("assets/x/textures/block/anim.png", png(16, 4096));
        files.put("assets/x/textures/block/anim.png.mcmeta", b("{\"animation\":{}}"));
        files.put("assets/x/textures/block/tall.png", png(16, 4096));

        PackLinter.Report r = new PackLinter(1024, null).lint(zip(tmp, files));

        assertEquals(1, lines(r, PackLinter.Category.FONT_COLLISION).size());
        assertEquals(2, lines(r, PackLinter.Category.INVALID_PATH).size(), lines(r, PackLinter.Category.INVALID_PATH).toString());
        List<String> models = lines(r, PackLinter.Category.MISSING_MODEL);
        assertEquals(3, models.size(), models.toString());
        assertTrue(models.stream().anyMatch(l -> l.contains("x:item/nope")));
        assertTrue(models.stream().anyMatch(l -> l.contains("x:block/none")));
        assertTrue(models.stream().anyMatch(l -> l.contains("x:item/no_base")));
        List<String> textures = lines(r, PackLinter.Category.MISSING_TEXTURE);
        assertEquals(2, textures.size(), textures.toString());
        assertTrue(textures.stream().anyMatch(l -> l.contains("x:item/missing")));
        assertTrue(textures.stream().anyMatch(l -> l.contains("x:font/gone.png")));
        assertEquals(List.of("[atlas-gap] assets/x/models/item/a.json: texture x:custom/unstitched is in no source of "
                + "the block/item atlas (add it to assets/minecraft/atlases/blocks.json)"),
                lines(r, PackLinter.Category.ATLAS_GAP));
        List<String> oversized = lines(r, PackLinter.Category.OVERSIZED_TEXTURE);
        assertEquals(2, oversized.size(), oversized.toString());
        assertTrue(oversized.stream().noneMatch(l -> l.contains("anim.png")));
        assertEquals(1, r.counts().get(PackLinter.Category.ATLAS_GAP));
        // Category order, then path.
        assertEquals(PackLinter.Category.FONT_COLLISION, r.findings().get(0).category());
    }

    @Test
    void packAtlasSourcesCloseTheGap(@TempDir File tmp) throws IOException {
        Map<String, byte[]> files = new LinkedHashMap<>();
        files.put("pack.mcmeta", b(MCMETA));
        files.put("assets/x/models/item/a.json", b("{\"textures\":{\"a\":\"x:custom/one\",\"b\":\"x:single/two\"}}"));
        files.put("assets/x/textures/custom/one.png", png(16, 16));
        files.put("assets/x/textures/single/two.png", png(16, 16));
        files.put("assets/minecraft/atlases/blocks.json", b("{\"sources\":[{\"type\":\"minecraft:directory\","
                + "\"source\":\"custom\",\"prefix\":\"custom/\"},{\"type\":\"single\",\"resource\":\"x:single/two\"}]}"));
        assertEquals(List.of(), new PackLinter(0, null).lint(zip(tmp, files)).findings());
    }

    @Test
    void vanillaIndexChecksMinecraftReferencesAndAtlases(@TempDir File tmp) throws IOException {
        Map<String, byte[]> files = new LinkedHashMap<>();
        files.put("pack.mcmeta", b(MCMETA));
        files.put("assets/x/models/block/a.json", b("{\"parent\":\"minecraft:block/cube_all\",\"textures\":{"
                + "\"all\":\"minecraft:block/stone\",\"side\":\"minecraft:block/stnoe\",\"bell\":\"minecraft:entity/bell/bell_body\"}}"));
        files.put("assets/x/models/block/b.json", b("{\"parent\":\"minecraft:block/cube_al\"}"));

        PackLinter.Report without = new PackLinter(0, null).lint(zip(tmp, files));
        assertEquals(List.of(), without.findings());

        PackLinter.Report with = new PackLinter(0, VanillaAssetsTest.indexWithSounds()).lint(zip(tmp, files));
        assertTrue(with.notes().isEmpty());
        assertEquals(List.of("[missing-model] assets/x/models/block/b.json: references missing model minecraft:block/cube_al"),
                lines(with, PackLinter.Category.MISSING_MODEL));
        // bell_body is not in the tiny test index, so it is missing, not an atlas gap.
        List<String> textures = lines(with, PackLinter.Category.MISSING_TEXTURE);
        assertEquals(2, textures.size(), textures.toString());
        assertTrue(textures.stream().anyMatch(l -> l.contains("minecraft:block/stnoe")));
        assertEquals(List.of(), lines(with, PackLinter.Category.ATLAS_GAP));
    }

    @Test
    void overlayFilesResolveAgainstRootPaths(@TempDir File tmp) throws IOException {
        Map<String, byte[]> files = new LinkedHashMap<>();
        files.put("pack.mcmeta", b("{\"pack\":{\"pack_format\":46,\"description\":\"\"},"
                + "\"overlays\":{\"entries\":[{\"formats\":[46,99],\"directory\":\"ov\"}]}}"));
        files.put("ov/assets/x/models/item/a.json", b("{\"textures\":{\"layer0\":\"x:item/root\",\"layer1\":\"x:item/ov\"}}"));
        files.put("assets/x/textures/item/root.png", png(16, 16));
        files.put("ov/assets/x/textures/item/ov.png", png(16, 16));
        assertEquals(List.of(), new PackLinter(1024, null).lint(zip(tmp, files)).findings());
    }

    @Test
    void pngSizeNeedsAPngHeader() {
        assertArrayEquals(new int[] {32, 64}, PackLinter.pngSize(png(32, 64)));
        assertNull(PackLinter.pngSize(b("not a png at all, really not")));
        assertNull(PackLinter.pngSize(new byte[5]));
    }

    @Test
    void soundReferencesAreCheckedAgainstThePackAndTheVanillaSoundList(@TempDir File tmp) throws IOException {
        Map<String, byte[]> files = new LinkedHashMap<>();
        files.put("pack.mcmeta", b(MCMETA));
        files.put("assets/x/sounds/gun/shot.ogg", b("ogg"));
        files.put("assets/x/sounds.json", b("{"
                + "\"gun.shot\":{\"sounds\":[\"x:gun/shot\",{\"name\":\"x:gun/shto\",\"volume\":0.5}]},"
                + "\"gun.cave\":{\"sounds\":[\"ambient/cave/cave1\",\"minecraft:ambient/cave/cave99\"]},"
                + "\"gun.alias\":{\"sounds\":[{\"name\":\"x:gun.shot\",\"type\":\"event\"}]}}"));

        PackLinter.Report without = new PackLinter(0, null).lint(zip(tmp, files));
        assertEquals(List.of("[missing-sound] assets/x/sounds.json: event gun.shot references missing sound x:gun/shto"),
                lines(without, PackLinter.Category.MISSING_SOUND), "minecraft sounds are assumed vanilla without the list");

        PackLinter.Report jarOnly = new PackLinter(0, VanillaAssetsTest.index()).lint(zip(tmp, files));
        assertEquals(1, lines(jarOnly, PackLinter.Category.MISSING_SOUND).size(), "an index without sounds checks none");
        assertTrue(jarOnly.notes().stream().anyMatch(n -> n.contains("no sound list")), jarOnly.notes().toString());

        PackLinter.Report with = new PackLinter(0, VanillaAssetsTest.indexWithSounds()).lint(zip(tmp, files));
        assertEquals(List.of(
                "[missing-sound] assets/x/sounds.json: event gun.cave references missing sound minecraft:ambient/cave/cave99",
                "[missing-sound] assets/x/sounds.json: event gun.shot references missing sound x:gun/shto"),
                lines(with, PackLinter.Category.MISSING_SOUND));
    }
}
