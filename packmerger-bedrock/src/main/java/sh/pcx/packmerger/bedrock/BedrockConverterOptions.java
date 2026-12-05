package sh.pcx.packmerger.bedrock;

import java.util.List;
import java.util.Map;

/**
 * Options for a {@link BedrockConverter} run.
 *
 * @param packName               the human-readable name embedded in the Bedrock pack manifest;
 *                               also seeds the deterministic manifest UUIDs
 * @param debug                  when {@code true}, the converter records a warning for every
 *                               item/model it skips (useful for diagnosing coverage gaps)
 * @param itemModelBaseItems     Java items (e.g. {@code minecraft:paper}) that carry custom
 *                               {@code item_model} components. A definition in a non-{@code minecraft}
 *                               namespace ({@code assets/nexo/items/ruby.json}) is an item model, not
 *                               an item, and Geyser maps item models per Java item, so it is mapped
 *                               under each of these items
 * @param itemModelBaseItemOverrides per item model ({@code nexo:ruby}), the Java items to map it under
 *                               instead of {@link #itemModelBaseItems}
 * @param convert3d              convert 3D models (elements, no {@code layer0}) to Bedrock geometry
 *                               and attachables where that is faithful; otherwise they are skipped
 */
public record BedrockConverterOptions(String packName, boolean debug, List<String> itemModelBaseItems,
                                      Map<String, List<String>> itemModelBaseItemOverrides, boolean convert3d) {

    /** The Java item custom item models are mapped under when nothing else is configured. */
    public static final List<String> DEFAULT_ITEM_MODEL_BASE_ITEMS = List.of("minecraft:paper");

    public BedrockConverterOptions {
        if (packName == null || packName.isBlank()) packName = "PackMerger";
        itemModelBaseItems = itemModelBaseItems == null ? DEFAULT_ITEM_MODEL_BASE_ITEMS
                : List.copyOf(itemModelBaseItems.stream().map(JavaModels::normalize).toList());
        itemModelBaseItemOverrides = itemModelBaseItemOverrides == null ? Map.of()
                : Map.copyOf(itemModelBaseItemOverrides);
    }

    public BedrockConverterOptions(String packName, boolean debug) {
        this(packName, debug, null, null, true);
    }

    public BedrockConverterOptions(String packName, boolean debug, List<String> itemModelBaseItems,
                                   Map<String, List<String>> itemModelBaseItemOverrides) {
        this(packName, debug, itemModelBaseItems, itemModelBaseItemOverrides, true);
    }

    /** @return the Java items to map the item model {@code modelId} under */
    public List<String> baseItemsFor(String modelId) {
        List<String> override = itemModelBaseItemOverrides.get(modelId);
        return override != null
                ? override.stream().map(JavaModels::normalize).toList()
                : itemModelBaseItems;
    }
}
