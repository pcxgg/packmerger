package sh.pcx.packmerger.merge.strategy;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;
import sh.pcx.packmerger.merge.JsonMerger;

import static org.junit.jupiter.api.Assertions.*;

class SoundsMergeStrategyTest {

    private final SoundsMergeStrategy strategy = new SoundsMergeStrategy();
    private static final MergeContext CTX = new MergeContext("assets/minecraft/sounds.json", null);

    @Test
    void matches_soundsJson() {
        assertTrue(strategy.matches("assets/minecraft/sounds.json"));
        assertFalse(strategy.matches("assets/minecraft/sounds/foo.ogg"));
    }

    @Test
    void sameEvent_soundArraysConcat() {
        JsonObject high = JsonMerger.parseJson("""
                {
                  "entity.player.hurt": {
                    "sounds": ["high:hurt1"]
                  }
                }""");
        JsonObject low = JsonMerger.parseJson("""
                {
                  "entity.player.hurt": {
                    "sounds": ["low:hurt1", "low:hurt2"]
                  }
                }""");

        JsonObject merged = strategy.merge(high, low, CTX);
        JsonArray sounds = merged.getAsJsonObject("entity.player.hurt").getAsJsonArray("sounds");
        assertEquals(3, sounds.size());
        assertEquals("high:hurt1", sounds.get(0).getAsString(), "high-priority sounds first");
    }

    @Test
    void disjointEvents_bothPreserved() {
        JsonObject high = JsonMerger.parseJson("""
                { "a": { "sounds": ["a1"] } }""");
        JsonObject low = JsonMerger.parseJson("""
                { "b": { "sounds": ["b1"] } }""");

        JsonObject merged = strategy.merge(high, low, CTX);
        assertTrue(merged.has("a"));
        assertTrue(merged.has("b"));
    }

    @Test
    void subtitle_highWins() {
        JsonObject high = JsonMerger.parseJson("""
                {
                  "entity.player.hurt": {
                    "subtitle": "high.subtitle",
                    "sounds": ["high:hurt"]
                  }
                }""");
        JsonObject low = JsonMerger.parseJson("""
                {
                  "entity.player.hurt": {
                    "subtitle": "low.subtitle",
                    "sounds": ["low:hurt"]
                  }
                }""");

        JsonObject event = strategy.merge(high, low, CTX).getAsJsonObject("entity.player.hurt");
        assertEquals("high.subtitle", event.get("subtitle").getAsString());
        assertEquals(2, event.getAsJsonArray("sounds").size());
    }

    @Test
    void replaceTrue_inHigh_dropsLowSounds() {
        JsonObject high = JsonMerger.parseJson("""
                { "ambient.cave": { "replace": true, "sounds": ["high:cave"] } }""");
        JsonObject low = JsonMerger.parseJson("""
                { "ambient.cave": { "sounds": ["low:cave1", "low:cave2"], "subtitle": "low" } }""");

        JsonObject event = strategy.merge(high, low, CTX).getAsJsonObject("ambient.cave");

        assertEquals(1, event.getAsJsonArray("sounds").size(), "replace: true must discard the lower pack's sounds");
        assertEquals("high:cave", event.getAsJsonArray("sounds").get(0).getAsString());
        assertTrue(event.get("replace").getAsBoolean());
        assertFalse(event.has("subtitle"), "the replacing event is used whole");
    }

    @Test
    void replaceTrue_inLow_isKeptWhenHighAdds() {
        JsonObject high = JsonMerger.parseJson("""
                { "ambient.cave": { "replace": false, "sounds": ["high:cave"] } }""");
        JsonObject low = JsonMerger.parseJson("""
                { "ambient.cave": { "replace": true, "sounds": ["low:cave"] } }""");

        JsonObject event = strategy.merge(high, low, CTX).getAsJsonObject("ambient.cave");

        assertEquals(2, event.getAsJsonArray("sounds").size());
        assertTrue(event.get("replace").getAsBoolean(),
                "the lower pack replaced the vanilla sounds; the merged event still has to");
    }

    @Test
    void nonArraySounds_inHigh_keepsLowAndWarns() {
        JsonObject high = JsonMerger.parseJson("""
                { "a": { "sounds": "not-an-array" }, "b": { "sounds": ["high:b"] } }""");
        JsonObject low = JsonMerger.parseJson("""
                { "a": { "sounds": ["low:a"] }, "b": { "sounds": ["low:b"] } }""");
        java.util.List<String> warnings = new java.util.ArrayList<>();

        JsonObject merged = strategy.merge(high, low,
                new MergeContext("assets/minecraft/sounds.json", "high.zip", "low.zip", warnings::add, null));

        assertEquals("low:a", merged.getAsJsonObject("a").getAsJsonArray("sounds").get(0).getAsString());
        assertEquals(2, merged.getAsJsonObject("b").getAsJsonArray("sounds").size(),
                "a malformed event must not stop the other events from merging");
        assertEquals(1, warnings.size(), warnings.toString());
        assertTrue(warnings.get(0).contains("'a'") && warnings.get(0).contains("high.zip"), warnings.get(0));
    }

    @Test
    void nonArraySounds_inLow_usesHigh() {
        JsonObject high = JsonMerger.parseJson("""
                { "a": { "sounds": ["high:a"] } }""");
        JsonObject low = JsonMerger.parseJson("""
                { "a": { "sounds": { "oops": 1 } } }""");

        JsonObject merged = strategy.merge(high, low, CTX);

        assertEquals(1, merged.getAsJsonObject("a").getAsJsonArray("sounds").size());
        assertEquals("high:a", merged.getAsJsonObject("a").getAsJsonArray("sounds").get(0).getAsString());
    }

    @Test
    void nonObjectEvent_inEitherPack_doesNotThrow() {
        JsonObject high = JsonMerger.parseJson("""
                { "a": 5, "b": { "sounds": ["high:b"] } }""");
        JsonObject low = JsonMerger.parseJson("""
                { "a": { "sounds": ["low:a"] }, "b": [] }""");

        JsonObject merged = strategy.merge(high, low, CTX);

        assertEquals("low:a", merged.getAsJsonObject("a").getAsJsonArray("sounds").get(0).getAsString());
        assertEquals("high:b", merged.getAsJsonObject("b").getAsJsonArray("sounds").get(0).getAsString());
    }
}
