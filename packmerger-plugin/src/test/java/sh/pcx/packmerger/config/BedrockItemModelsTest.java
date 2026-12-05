package sh.pcx.packmerger.config;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class BedrockItemModelsTest {

    @Test
    void ids_areNamespacedLowercasedAndDeduplicated() {
        List<String> warnings = new ArrayList<>();
        assertEquals(List.of("minecraft:paper", "minecraft:diamond_sword"),
                BedrockItemModels.ids(List.of("paper", " minecraft:PAPER ", "minecraft:diamond_sword", "bad id!"),
                        "k", warnings::add));
        assertEquals(1, warnings.size());
        assertTrue(warnings.get(0).contains("bad id!"));
        assertEquals(List.of("minecraft:stick"), BedrockItemModels.ids("stick", "k", warnings::add));
        assertEquals(List.of(), BedrockItemModels.ids(null, "k", warnings::add));
    }

    @Test
    void overrides_keepValidEntries() {
        List<String> warnings = new ArrayList<>();
        Map<String, Object> raw = new LinkedHashMap<>();
        raw.put("nexo:ruby", List.of("minecraft:emerald"));
        raw.put("nexo:blade", "diamond_sword");
        raw.put("nexo:empty", List.of());
        raw.put("no good", List.of("paper"));

        Map<String, List<String>> out = BedrockItemModels.overrides(raw, "k", warnings::add);

        assertEquals(Map.of("nexo:ruby", List.of("minecraft:emerald"),
                "nexo:blade", List.of("minecraft:diamond_sword")), out);
        assertEquals(2, warnings.size(), warnings.toString());
    }
}
