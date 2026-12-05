package sh.pcx.packmerger.merge;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class OutputOptimizerTest {

    private static byte[] b(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    private static String s(byte[] b) {
        return new String(b, StandardCharsets.UTF_8);
    }

    private static Map<String, byte[]> pack() {
        Map<String, byte[]> files = new LinkedHashMap<>();
        files.put("pack.mcmeta", b("{\n  \"pack\": {\n    \"pack_format\": 46,\n    \"description\": \"a <b> & c\"\n  }\n}"));
        files.put("assets/x/models/item/sword.json", b("{\n  \"parent\": \"item/generated\",\n  \"textures\": {\n    \"layer0\": \"x:item/sword\"\n  }\n}"));
        files.put("assets/x/textures/item/sword.png", b("used"));
        files.put("assets/x/textures/item/unused.png", b("unused-png"));
        files.put("assets/x/textures/item/unused.png.mcmeta", b("{\"animation\":{}}"));
        files.put("assets/x/textures/entity/thing.png", b("entity textures are addressed by path"));
        files.put("assets/x/textures/gui/sprites/hud.png", b("gui"));
        files.put("assets/minecraft/textures/block/stone.png", b("vanilla override"));
        files.put("assets/x/sounds/unused.ogg", b("ogg"));
        files.put("assets/x/sounds/used.ogg", b("ogg2"));
        files.put("assets/x/sounds.json", b("{\"used\":{\"sounds\":[\"x:used\"]}}"));
        return files;
    }

    @Test
    void offChangesNothing() {
        Map<String, byte[]> files = pack();
        Map<String, byte[]> before = new LinkedHashMap<>(files);
        OutputOptimizer.Result r = OutputOptimizer.optimize(files, OutputOptimizer.Options.NONE);
        assertEquals(0, r.savedBytes());
        assertEquals(before.keySet(), files.keySet());
        for (String k : before.keySet()) assertArrayEquals(before.get(k), files.get(k));
    }

    @Test
    void minifyKeepsTheValueAndHtmlCharacters() {
        Map<String, byte[]> files = pack();
        int before = files.get("pack.mcmeta").length;
        OutputOptimizer.Result r = OutputOptimizer.optimize(files, new OutputOptimizer.Options(true, false, false));
        assertEquals("{\"pack\":{\"pack_format\":46,\"description\":\"a <b> & c\"}}", s(files.get("pack.mcmeta")));
        assertTrue(r.minified() >= 2);
        assertTrue(r.minifySaved() >= before - files.get("pack.mcmeta").length);
        assertTrue(r.pruned().isEmpty());
    }

    @Test
    void minifyLeavesLenientOrBrokenJsonAlone() {
        assertNull(OutputOptimizer.minify(b("{\"a\": 1, // comment\n}")));
        assertNull(OutputOptimizer.minify(b("{'a': 1}")));
        assertNull(OutputOptimizer.minify(b("{\"a\": 1} trailing")));
        // Gson (the client's parser too) skips a leading BOM, so dropping it changes nothing.
        assertEquals("{\"a\":1}", s(OutputOptimizer.minify(b("\uFEFF{\"a\": 1}"))));
        assertEquals("{\"a\":1.50,\"b\":[1,2]}", s(OutputOptimizer.minify(b("{ \"a\" : 1.50 , \"b\" : [ 1 , 2 ] }"))));
        assertEquals("{\"k\":\"\uE000\"}", s(OutputOptimizer.minify(b("{\"k\": \"\\uE000\"}"))));
    }

    @Test
    void pruneRemovesOnlyUnreferencedNamespacedTexturesAndSounds() {
        Map<String, byte[]> files = pack();
        OutputOptimizer.Result r = OutputOptimizer.optimize(files, new OutputOptimizer.Options(false, true, false));
        assertEquals(List.of("assets/x/sounds/unused.ogg", "assets/x/textures/item/unused.png",
                "assets/x/textures/item/unused.png.mcmeta"), r.pruned());
        assertEquals("unused-png".length() + "{\"animation\":{}}".length() + "ogg".length(), r.prunedBytes());
        assertTrue(files.containsKey("assets/x/textures/item/sword.png"));
        assertTrue(files.containsKey("assets/x/textures/entity/thing.png"));
        assertTrue(files.containsKey("assets/x/textures/gui/sprites/hud.png"));
        assertTrue(files.containsKey("assets/minecraft/textures/block/stone.png"));
        assertTrue(files.containsKey("assets/x/sounds/used.ogg"));
    }

    @Test
    void pruneCountsReferencesFromOverlayModels() {
        Map<String, byte[]> files = new LinkedHashMap<>();
        files.put("pack.mcmeta", b("{\"pack\":{\"pack_format\":46,\"description\":\"\"},"
                + "\"overlays\":{\"entries\":[{\"formats\":[46,99],\"directory\":\"ov\"}]}}"));
        files.put("ov/assets/x/models/item/a.json", b("{\"textures\":{\"layer0\":\"x:item/only_overlay\"}}"));
        files.put("assets/x/textures/item/only_overlay.png", b("png"));
        files.put("ov/assets/x/textures/item/inside_overlay.png", b("png"));
        OutputOptimizer.Result r = OutputOptimizer.optimize(files, new OutputOptimizer.Options(false, true, false));
        assertTrue(r.pruned().isEmpty(), r.pruned().toString());
    }

    @Test
    void prunableRules() {
        assertTrue(OutputOptimizer.prunable("assets/x/textures/item/a.png"));
        assertTrue(OutputOptimizer.prunable("assets/x/textures/custom/deep/a.png"));
        assertTrue(OutputOptimizer.prunable("assets/x/sounds/a.ogg"));
        assertFalse(OutputOptimizer.prunable("assets/minecraft/textures/item/a.png"));
        assertFalse(OutputOptimizer.prunable("assets/x/textures/a.png"));
        assertFalse(OutputOptimizer.prunable("assets/x/textures/painting/a.png"));
        assertFalse(OutputOptimizer.prunable("ov/assets/x/textures/item/a.png"));
        assertFalse(OutputOptimizer.prunable("assets/x/models/item/a.json"));
    }

    @Test
    void sameInputGivesSameOutput() {
        Map<String, byte[]> a = pack();
        Map<String, byte[]> b = pack();
        OutputOptimizer.Options all = new OutputOptimizer.Options(true, true, true);
        assertEquals(OutputOptimizer.optimize(a, all), OutputOptimizer.optimize(b, all));
        assertEquals(a.keySet(), b.keySet());
        for (String k : a.keySet()) assertArrayEquals(a.get(k), b.get(k));
    }
}
