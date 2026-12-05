package sh.pcx.packmerger.bedrock;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class GeyserMappingsV2Test {

    private static final BedrockConverterOptions DEFAULTS = new BedrockConverterOptions("T", false);

    @Test
    void itemModelInOtherNamespace_isMappedUnderTheBaseItems_notAsAFakeJavaItem(@TempDir Path tmp) throws IOException {
        TestPacks pack = new TestPacks()
                .json("assets/nexo/items/ruby.json",
                        "{\"model\":{\"type\":\"minecraft:model\",\"model\":\"nexo:item/ruby\"}}")
                .flatItem("nexo", "ruby", (byte) 1);

        BedrockConversionResult result = pack.convert(tmp, DEFAULTS);

        assertEquals(1, result.itemsConverted(), result.warnings().toString());
        JsonObject items = TestPacks.mappings(result).getAsJsonObject("items");
        assertFalse(items.has("nexo:ruby"), "nexo:ruby is not a Java item");
        JsonObject def = items.getAsJsonArray("minecraft:paper").get(0).getAsJsonObject();
        assertEquals("nexo:ruby", def.get("model").getAsString());
        assertEquals("packmerger:nexo_ruby", def.get("bedrock_identifier").getAsString());
        assertFalse(def.has("predicate"), "an item_model match needs no predicate");
    }

    @Test
    void itemModelBaseItems_overridePerModel(@TempDir Path tmp) throws IOException {
        TestPacks pack = new TestPacks()
                .json("assets/nexo/items/ruby.json",
                        "{\"model\":{\"type\":\"minecraft:model\",\"model\":\"nexo:item/ruby\"}}")
                .json("assets/nexo/items/blade.json",
                        "{\"model\":{\"type\":\"minecraft:model\",\"model\":\"nexo:item/blade\"}}")
                .flatItem("nexo", "ruby", (byte) 1)
                .flatItem("nexo", "blade", (byte) 2);
        BedrockConverterOptions options = new BedrockConverterOptions("T", false,
                List.of("minecraft:paper", "stick"),
                Map.of("nexo:blade", List.of("minecraft:diamond_sword")));

        BedrockConversionResult result = pack.convert(tmp, options);

        assertEquals(3, result.itemsConverted(), result.warnings().toString());
        assertEquals(1, TestPacks.definitions(result, "minecraft:paper").size());
        assertEquals(1, TestPacks.definitions(result, "minecraft:stick").size());
        JsonArray sword = TestPacks.definitions(result, "minecraft:diamond_sword");
        assertEquals("packmerger:nexo_blade", sword.get(0).getAsJsonObject().get("bedrock_identifier").getAsString());
        // The same item model under two Java items gets two distinct Bedrock identifiers.
        assertNotEquals(identifiers(result, "minecraft:paper"), identifiers(result, "minecraft:stick"));
    }

    @Test
    void selectAndConditionDispatch_becomeMatchAndConditionPredicates(@TempDir Path tmp) throws IOException {
        TestPacks pack = new TestPacks()
                .json("assets/minecraft/items/paper.json", """
                        {"model":{"type":"minecraft:select","property":"minecraft:custom_model_data","index":1,
                          "cases":[{"when":["ruby","gem"],"model":{"type":"minecraft:model","model":"t:item/ruby"}},
                                   {"when":"blade","model":{"type":"minecraft:condition",
                                      "property":"minecraft:broken",
                                      "on_true":{"type":"minecraft:model","model":"t:item/broken"},
                                      "on_false":{"type":"minecraft:model","model":"t:item/blade"}}}],
                          "fallback":{"type":"minecraft:model","model":"minecraft:item/paper"}}}""")
                .flatItem("t", "ruby", (byte) 1)
                .flatItem("t", "broken", (byte) 2)
                .flatItem("t", "blade", (byte) 3);

        BedrockConversionResult result = pack.convert(tmp, DEFAULTS);

        JsonArray defs = TestPacks.definitions(result, "minecraft:paper");
        assertEquals(4, defs.size(), result.warnings().toString());
        assertEquals(Set.of("packmerger:minecraft_paper_ruby", "packmerger:minecraft_paper_gem",
                        "packmerger:minecraft_paper_blade_broken", "packmerger:minecraft_paper_blade_not_broken"),
                new HashSet<>(identifiers(result, "minecraft:paper")));
        JsonObject ruby = find(defs, "packmerger:minecraft_paper_ruby");
        JsonObject match = ruby.getAsJsonArray("predicate").get(0).getAsJsonObject();
        assertEquals("match", match.get("type").getAsString());
        assertEquals("ruby", match.get("value").getAsString());
        assertEquals(1, match.get("index").getAsInt());
        JsonArray notBroken = find(defs, "packmerger:minecraft_paper_blade_not_broken").getAsJsonArray("predicate");
        assertEquals(2, notBroken.size());
        assertEquals("condition", notBroken.get(1).getAsJsonObject().get("type").getAsString());
        assertFalse(notBroken.get(1).getAsJsonObject().get("expected").getAsBoolean());
    }

    @Test
    void unsupportedNodes_areWarnedAndSkipped(@TempDir Path tmp) throws IOException {
        TestPacks pack = new TestPacks()
                .json("assets/minecraft/items/paper.json", """
                        {"model":{"type":"minecraft:select","property":"minecraft:main_hand",
                          "cases":[{"when":"left","model":{"type":"minecraft:model","model":"t:item/a"}}]}}""")
                .json("assets/minecraft/items/chest.json",
                        "{\"model\":{\"type\":\"minecraft:special\",\"base\":\"minecraft:item/chest\"}}");

        BedrockConversionResult result = pack.convert(tmp, DEFAULTS);

        assertFalse(result.producedAnything());
        assertTrue(result.warnings().stream().anyMatch(w -> w.contains("main_hand")), result.warnings().toString());
        assertTrue(result.warnings().stream().anyMatch(w -> w.contains("'special'")), result.warnings().toString());
    }

    @Test
    void legacyOverrides_onCustomModelData_areConverted(@TempDir Path tmp) throws IOException {
        TestPacks pack = new TestPacks()
                .json("assets/minecraft/models/item/diamond_sword.json", """
                        {"parent":"minecraft:item/handheld","textures":{"layer0":"minecraft:item/diamond_sword"},
                         "overrides":[{"predicate":{"custom_model_data":5},"model":"t:item/katana"},
                                      {"predicate":{"custom_model_data":6,"damaged":1},"model":"t:item/chipped"},
                                      {"predicate":{"custom_model_data":7,"pulling":1},"model":"t:item/bow"},
                                      {"predicate":{"blocking":1},"model":"t:item/ignored"}]}""")
                .json("assets/t/models/item/katana.json",
                        "{\"parent\":\"item/handheld\",\"textures\":{\"layer0\":\"t:item/katana\"}}")
                .bytes("assets/t/textures/item/katana.png", new byte[]{1})
                .flatItem("t", "chipped", (byte) 2);

        BedrockConversionResult result = pack.convert(tmp, DEFAULTS);

        JsonArray defs = TestPacks.definitions(result, "minecraft:diamond_sword");
        assertEquals(2, defs.size(), result.warnings().toString());
        JsonObject katana = find(defs, "packmerger:minecraft_diamond_sword_cmd5");
        assertEquals("minecraft:diamond_sword", katana.get("model").getAsString());
        assertTrue(katana.getAsJsonObject("bedrock_options").get("display_handheld").getAsBoolean());
        JsonObject cmd = katana.getAsJsonArray("predicate").get(0).getAsJsonObject();
        assertEquals(5, cmd.get("threshold").getAsInt());
        JsonArray chipped = defs.get(1).getAsJsonObject().getAsJsonArray("predicate");
        assertEquals("damaged", chipped.get(1).getAsJsonObject().get("property").getAsString());
        assertTrue(result.warnings().stream().anyMatch(w -> w.contains("'pulling'")), result.warnings().toString());
    }

    @Test
    void legacyOverrides_areIgnoredWhenTheItemHasAnItemDefinition(@TempDir Path tmp) throws IOException {
        TestPacks pack = new TestPacks()
                .json("assets/minecraft/items/paper.json", """
                        {"model":{"type":"minecraft:range_dispatch","property":"minecraft:custom_model_data",
                          "entries":[{"threshold":1,"model":{"type":"minecraft:model","model":"t:item/new"}}]}}""")
                .json("assets/minecraft/models/item/paper.json",
                        "{\"overrides\":[{\"predicate\":{\"custom_model_data\":1},\"model\":\"t:item/old\"}]}")
                .flatItem("t", "new", (byte) 1)
                .flatItem("t", "old", (byte) 2);

        BedrockConversionResult result = pack.convert(tmp, DEFAULTS);

        assertEquals(1, result.itemsConverted());
        assertEquals("t_item_new", TestPacks.definitions(result, "minecraft:paper").get(0).getAsJsonObject()
                .getAsJsonObject("bedrock_options").get("icon").getAsString());
    }

    @Test
    void walker_rangeDispatchFallbackOfAnItemModel_isALeafWithoutPredicate() {
        List<String> warnings = new ArrayList<>();
        JsonObject model = com.google.gson.JsonParser.parseString("""
                {"type":"range_dispatch","property":"damage","normalize":false,
                 "entries":[{"threshold":0.5,"model":{"type":"model","model":"t:half"}}],
                 "fallback":{"type":"composite","models":[{"type":"model","model":"t:full"},
                                                         {"type":"model","model":"t:overlay"}]}}""")
                .getAsJsonObject();

        List<ItemModelWalker.Leaf> leaves = ItemModelWalker.walk(model, "x", warnings);

        assertEquals(2, leaves.size());
        assertEquals("damage0.5", leaves.get(0).nameHint());
        assertFalse(leaves.get(0).predicates().get(0).get("normalize").getAsBoolean());
        assertTrue(leaves.get(1).predicates().isEmpty());
        assertEquals("t:full", leaves.get(1).modelRef());
        assertTrue(warnings.stream().anyMatch(w -> w.contains("composite")));
    }

    private static List<String> identifiers(BedrockConversionResult result, String item) throws IOException {
        List<String> out = new ArrayList<>();
        TestPacks.definitions(result, item).forEach(e -> out.add(e.getAsJsonObject().get("bedrock_identifier")
                .getAsString()));
        return out;
    }

    private static JsonObject find(JsonArray defs, String identifier) {
        for (var e : defs) {
            if (identifier.equals(e.getAsJsonObject().get("bedrock_identifier").getAsString())) {
                return e.getAsJsonObject();
            }
        }
        throw new AssertionError(identifier + " not in " + defs);
    }
}
