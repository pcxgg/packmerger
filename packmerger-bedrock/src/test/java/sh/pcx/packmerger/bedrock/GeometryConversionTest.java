package sh.pcx.packmerger.bedrock;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class GeometryConversionTest {

    /** A minimal PNG header (signature + IHDR) of the given size; enough for the size probe. */
    static byte[] png(int w, int h) {
        byte[] b = new byte[33];
        byte[] sig = {(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1a, '\n', 0, 0, 0, 13, 'I', 'H', 'D', 'R'};
        System.arraycopy(sig, 0, b, 0, sig.length);
        b[16] = (byte) (w >>> 24); b[17] = (byte) (w >>> 16); b[18] = (byte) (w >>> 8); b[19] = (byte) w;
        b[20] = (byte) (h >>> 24); b[21] = (byte) (h >>> 16); b[22] = (byte) (h >>> 8); b[23] = (byte) h;
        return b;
    }

    private static final String SWORD_ITEMS = """
            {"model":{"type":"minecraft:model","model":"t:item/hammer"}}""";

    private static final String HAMMER = """
            {"parent":"t:item/hammer_base",
             "textures":{"0":"t:item/hammer_skin","particle":"t:item/hammer_icon"}}""";

    private static final String HAMMER_BASE = """
            {"elements":[
              {"from":[7,0,7],"to":[9,12,9],"faces":{
                 "north":{"uv":[0,0,2,12],"texture":"#0"},"up":{"uv":[2,0,4,2],"texture":"#0"},
                 "south":{"texture":"#0"}}},
              {"from":[4,12,6],"to":[12,16,10],"rotation":{"angle":22.5,"axis":"y","origin":[8,14,8]},
               "faces":{"east":{"uv":[0,0,4,4],"texture":"#0"}}}],
             "display":{"thirdperson_righthand":{"rotation":[0,90,0]}}}""";

    @Test
    void elementsModel_becomesGeometryAttachableAndDefinition(@TempDir Path tmp) throws IOException {
        TestPacks pack = new TestPacks()
                .json("assets/t/items/hammer.json", SWORD_ITEMS)
                .json("assets/t/models/item/hammer.json", HAMMER)
                .json("assets/t/models/item/hammer_base.json", HAMMER_BASE)
                .bytes("assets/t/textures/item/hammer_skin.png", png(32, 32))
                .bytes("assets/t/textures/item/hammer_icon.png", png(16, 16));

        BedrockConversionResult result = pack.convert(tmp, new BedrockConverterOptions("T", false));

        assertEquals(1, result.itemsConverted(), result.warnings().toString());
        assertEquals(1, result.geometriesConverted());
        assertTrue(result.warnings().stream().anyMatch(w -> w.contains("display transforms")));
        Map<String, byte[]> mc = TestPacks.readZip(result.mcpackFile());

        JsonObject geoFile = json(mc.get("models/entity/packmerger/t_item_hammer.geo.json"));
        assertEquals("1.16.0", geoFile.get("format_version").getAsString());
        JsonObject geo = geoFile.getAsJsonArray("minecraft:geometry").get(0).getAsJsonObject();
        assertEquals("geometry.packmerger.t_item_hammer",
                geo.getAsJsonObject("description").get("identifier").getAsString());
        assertEquals(32, geo.getAsJsonObject("description").get("texture_width").getAsInt());
        JsonArray cubes = geo.getAsJsonArray("bones").get(0).getAsJsonObject().getAsJsonArray("cubes");
        assertEquals(2, cubes.size());
        JsonObject handle = cubes.get(0).getAsJsonObject();
        assertEquals("[-1,0,-1]", handle.get("origin").toString());
        assertEquals("[2,12,2]", handle.get("size").toString());
        JsonObject uv = handle.getAsJsonObject("uv");
        // Java UV units are 1/16 of the texture: a 32 px texture doubles them.
        assertEquals("[0,0]", uv.getAsJsonObject("north").get("uv").toString());
        assertEquals("[4,24]", uv.getAsJsonObject("north").get("uv_size").toString());
        // up/down faces are flipped on Bedrock.
        assertEquals("[8,4]", uv.getAsJsonObject("up").get("uv").toString());
        assertEquals("[-4,-4]", uv.getAsJsonObject("up").get("uv_size").toString());
        // A face without uv gets the one Java derives from the element bounds (south: x 7-9, y 4-16).
        assertEquals("[14,8]", uv.getAsJsonObject("south").get("uv").toString());
        JsonObject head = cubes.get(1).getAsJsonObject();
        assertEquals("[0,-22.5,0]", head.get("rotation").toString());
        assertEquals("[0,14,0]", head.get("pivot").toString());

        JsonObject attachable = json(mc.get("attachables/packmerger/t_hammer.json"))
                .getAsJsonObject("minecraft:attachable").getAsJsonObject("description");
        assertEquals("packmerger:t_hammer", attachable.get("identifier").getAsString());
        assertEquals("geometry.packmerger.t_item_hammer",
                attachable.getAsJsonObject("geometry").get("default").getAsString());
        assertEquals("textures/items/t_item_hammer_skin",
                attachable.getAsJsonObject("textures").get("default").getAsString());
        assertTrue(mc.containsKey("textures/items/t_item_hammer_skin.png"));

        JsonObject def = TestPacks.definitions(result, "minecraft:paper").get(0).getAsJsonObject();
        assertEquals("packmerger:t_hammer", def.get("bedrock_identifier").getAsString());
        assertEquals("t_item_hammer_icon", def.getAsJsonObject("bedrock_options").get("icon").getAsString());
    }

    @Test
    void unfaithfulModels_areRefusedWithTheReason(@TempDir Path tmp) throws IOException {
        TestPacks pack = new TestPacks()
                .json("assets/t/items/two.json", "{\"model\":{\"type\":\"model\",\"model\":\"t:item/two\"}}")
                .json("assets/t/models/item/two.json", """
                        {"textures":{"a":"t:item/a","b":"t:item/b"},"elements":[{"from":[0,0,0],"to":[1,1,1],
                         "faces":{"north":{"texture":"#a"},"south":{"texture":"#b"}}}]}""")
                .json("assets/t/items/rot.json", "{\"model\":{\"type\":\"model\",\"model\":\"t:item/rot\"}}")
                .json("assets/t/models/item/rot.json", """
                        {"textures":{"a":"t:item/a"},"elements":[{"from":[0,0,0],"to":[1,1,1],
                         "faces":{"north":{"texture":"#a","rotation":90}}}]}""")
                .json("assets/t/items/anim.json", "{\"model\":{\"type\":\"model\",\"model\":\"t:item/anim\"}}")
                .json("assets/t/models/item/anim.json", """
                        {"textures":{"a":"t:item/b"},"elements":[{"from":[0,0,0],"to":[1,1,1],
                         "faces":{"north":{"texture":"#a"}}}]}""")
                .bytes("assets/t/textures/item/a.png", png(16, 16))
                .bytes("assets/t/textures/item/b.png", png(16, 64))
                .json("assets/t/textures/item/b.png.mcmeta", "{\"animation\":{}}");

        BedrockConversionResult result = pack.convert(tmp, new BedrockConverterOptions("T", false));

        assertFalse(result.producedAnything());
        String all = String.join("\n", result.warnings());
        assertTrue(all.contains("2 textures"), all);
        assertTrue(all.contains("UV rotation"), all);
        assertTrue(all.contains("animated"), all);
    }

    @Test
    void convert3dOff_skipsElementModels(@TempDir Path tmp) throws IOException {
        TestPacks pack = new TestPacks()
                .json("assets/t/items/hammer.json", SWORD_ITEMS)
                .json("assets/t/models/item/hammer.json", HAMMER)
                .json("assets/t/models/item/hammer_base.json", HAMMER_BASE)
                .bytes("assets/t/textures/item/hammer_skin.png", png(32, 32));

        BedrockConversionResult result = pack.convert(tmp,
                new BedrockConverterOptions("T", false, null, null, false));

        assertFalse(result.producedAnything());
    }

    @Test
    void multiAxisRotation_isRefused() {
        JsonObject model = JsonParser.parseString("""
                {"elements":[{"from":[0,0,0],"to":[1,1,1],"rotation":{"x":10,"y":20,"origin":[0,0,0]},
                 "faces":{"north":{"texture":"t:a"}}}]}""").getAsJsonObject();
        JavaModels.Resolved resolved = new JavaModels.Resolved("t:m", Map.of(),
                model.getAsJsonArray("elements"), false, false, null);

        GeometryConverter.Result r = GeometryConverter.convert(resolved, "geometry.x",
                Map.of("assets/t/textures/a.png", png(16, 16)));

        assertNotNull(r.failure());
        assertTrue(r.failure().contains("more than one axis"), r.failure());
        assertNull(GeometryConverter.pngSize(new byte[]{1, 2, 3}));
        assertArrayEquals(new int[]{16, 64}, GeometryConverter.pngSize(png(16, 64)));
    }

    private static JsonObject json(byte[] bytes) {
        assertNotNull(bytes);
        return JsonParser.parseString(new String(bytes, StandardCharsets.UTF_8)).getAsJsonObject();
    }
}
