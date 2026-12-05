package sh.pcx.packmerger.merge.strategy;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;
import sh.pcx.packmerger.merge.JsonMerger;

import static org.junit.jupiter.api.Assertions.*;

class FontMergeStrategyTest {

    private final FontMergeStrategy strategy = new FontMergeStrategy();
    private static final MergeContext CTX = new MergeContext("assets/minecraft/font/default.json", null);

    @Test
    void matches_fontPath() {
        assertTrue(strategy.matches("assets/minecraft/font/default.json"));
    }

    @Test
    void providers_concat_highPriorityFirst() {
        JsonObject high = JsonMerger.parseJson("""
                {
                  "providers": [
                    { "type": "bitmap", "file": "high:icon.png", "chars": ["\uE000"] }
                  ]
                }""");
        JsonObject low = JsonMerger.parseJson("""
                {
                  "providers": [
                    { "type": "bitmap", "file": "low:icon.png", "chars": ["\uE001"] }
                  ]
                }""");

        JsonArray providers = strategy.merge(high, low, CTX).getAsJsonArray("providers");
        assertEquals(2, providers.size());
        assertEquals("high:icon.png", providers.get(0).getAsJsonObject().get("file").getAsString());
    }

    @Test
    void sameCodePointInBothPacks_warnsWithPacksAndCodePoint() {
        JsonObject high = JsonMerger.parseJson("""
                {
                  "providers": [
                    { "type": "bitmap", "file": "high:icon.png", "chars": ["\uE000\uE001"] }
                  ]
                }""");
        JsonObject low = JsonMerger.parseJson("""
                {
                  "providers": [
                    { "type": "bitmap", "file": "low:icon.png", "chars": ["\uE001\uE002"] },
                    { "type": "space", "advances": { "\uE000": 4, " ": 4 } }
                  ]
                }""");
        java.util.List<String> warnings = new java.util.ArrayList<>();

        JsonArray providers = strategy.merge(high, low, new MergeContext(
                "assets/minecraft/font/default.json", "high.zip", "low.zip", warnings::add, null))
                .getAsJsonArray("providers");

        assertEquals(3, providers.size(), "all providers are still kept");
        assertEquals(1, warnings.size(), warnings.toString());
        String w = warnings.get(0);
        assertTrue(w.contains("2 character(s)") && w.contains("U+E000") && w.contains("U+E001"), w);
        assertFalse(w.contains("U+E002"), w);
        assertTrue(w.contains("high.zip") && w.contains("low.zip"), w);
    }

    @Test
    void identicalProviderInBothPacks_isNotACollision() {
        String font = """
                { "providers": [ { "type": "bitmap", "file": "shared:icon.png", "chars": ["\uE000"] } ] }""";
        java.util.List<String> warnings = new java.util.ArrayList<>();

        JsonArray providers = strategy.merge(JsonMerger.parseJson(font), JsonMerger.parseJson(font),
                new MergeContext("assets/minecraft/font/default.json", warnings::add)).getAsJsonArray("providers");

        assertEquals(1, providers.size());
        assertTrue(warnings.isEmpty(), warnings.toString());
    }

    @Test
    void glyphsOf_ignoresPaddingAndMalformedProviders() {
        assertEquals(java.util.Set.of(0xE000), FontMergeStrategy.glyphsOf(JsonMerger.parseJson("""
                { "type": "bitmap", "chars": ["\u0000\uE000 ", 7] }""")));
        assertTrue(FontMergeStrategy.glyphsOf(JsonMerger.parseJson("""
                { "type": "ttf", "file": "x.ttf", "chars": "nope" }""")).isEmpty());
        assertTrue(FontMergeStrategy.glyphsOf(new com.google.gson.JsonPrimitive("x")).isEmpty());
    }
}
