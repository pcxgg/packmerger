package sh.pcx.packmerger.bedrock;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/**
 * Converts the custom items in a merged <em>Java</em> resource pack into a Bedrock
 * resource pack plus a <a href="https://geysermc.org/wiki/geyser/custom-items/">Geyser
 * custom-item mappings</a> file (format version 2), so Bedrock players see the same
 * custom items as Java players.
 *
 * <h2>What is converted</h2>
 * <ul>
 *   <li><strong>1.21.4+ item definitions</strong> ({@code assets/<ns>/items/<id>.json}):
 *       the model tree is flattened by {@link ItemModelWalker} into Geyser v2 definitions
 *       with {@code range_dispatch}, {@code match} ({@code select}) and {@code condition}
 *       predicates. A {@code minecraft} definition belongs to that vanilla item; one in
 *       another namespace is an {@code item_model} and is mapped under the Java items in
 *       {@link BedrockConverterOptions#baseItemsFor(String)}.</li>
 *   <li><strong>Legacy {@code overrides}</strong> in {@code assets/minecraft/models/item/<id>.json}
 *       on {@code custom_model_data} (with {@code damage}/{@code damaged}), when the pack
 *       has no item definition for that item.</li>
 *   <li>Models are resolved along their {@code parent} chain ({@link JavaModels}); the
 *       icon is the {@code layer0} texture.</li>
 *   <li>Models with {@code elements} and no {@code layer0} become Bedrock geometry plus an
 *       attachable when {@link GeometryConverter} can do so faithfully (one texture, no UV
 *       rotation, single-axis element rotation; see there), with the particle texture as icon.</li>
 * </ul>
 * Everything skipped is recorded as a warning.
 *
 * <p>Pure file/JSON logic — no Bukkit/Geyser API — so it is unit-testable. The plugin
 * layer handles config, deploying outputs into Geyser's folders, and firing events.</p>
 */
public final class BedrockConverter {

    /** Namespace of the generated Bedrock item identifiers. */
    static final String BEDROCK_NAMESPACE = "packmerger";

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    private final BedrockConverterOptions options;

    public BedrockConverter(BedrockConverterOptions options) {
        this.options = options;
    }

    /**
     * Converts the given merged Java pack.
     *
     * @param mergedPackZip the merged Java resource pack ({@code .zip})
     * @param outputDir     directory to write the {@code .mcpack} and mappings JSON into
     * @return the conversion result (with {@code mcpackFile == null} when no convertible items were found)
     * @throws IOException on read/write failure
     */
    public BedrockConversionResult convert(Path mergedPackZip, Path outputDir) throws IOException {
        Map<String, byte[]> entries = readZip(mergedPackZip);
        Run run = new Run(entries);

        Set<String> itemDefinitions = new HashSet<>();
        for (Map.Entry<String, byte[]> e : entries.entrySet()) {
            String[] nsId = parseItemDefPath(e.getKey());
            if (nsId == null) continue;
            itemDefinitions.add(nsId[0] + ":" + nsId[1]);
            run.itemDefinition(nsId[0], nsId[1], e.getKey(), e.getValue());
        }
        for (Map.Entry<String, byte[]> e : entries.entrySet()) {
            String id = parseLegacyItemModelPath(e.getKey());
            if (id == null || itemDefinitions.contains("minecraft:" + id)) continue;
            run.legacyOverrides(id, e.getKey(), e.getValue());
        }

        if (run.items == 0) {
            return new BedrockConversionResult(null, null, 0, 0, run.warnings, null);
        }

        Files.createDirectories(outputDir);
        String base = sanitizeFile(options.packName());
        Path mcpack = outputDir.resolve(base + ".mcpack");
        byte[] itemTextureJson = itemTextureJson(run.textureData);
        byte[] mappingsJson = mappingsJson(run.mappingsByItem);
        int[] version = contentVersion(itemTextureJson, run.packFiles, entries.get("pack.png"), mappingsJson);
        writeMcpack(mcpack, itemTextureJson, run.packFiles, entries.get("pack.png"), version);
        Path mappings = outputDir.resolve(base + ".geyser.json");
        Files.write(mappings, mappingsJson);

        return new BedrockConversionResult(mcpack, mappings, run.items, run.textures, run.warnings,
                version[0] + "." + version[1] + "." + version[2], run.geometriesConverted);
    }

    /** State of one conversion. */
    private final class Run {
        final Map<String, byte[]> entries;
        final List<String> warnings = new ArrayList<>();
        final JavaModels models;
        final Map<String, byte[]> packFiles = new LinkedHashMap<>();   // bedrock path -> bytes
        final JsonObject textureData = new JsonObject();               // item_texture.json texture_data
        final Map<String, JsonArray> mappingsByItem = new LinkedHashMap<>(); // java item -> definitions
        final KeyAllocator textureKeys = new KeyAllocator();
        final KeyAllocator identifiers = new KeyAllocator();
        final KeyAllocator geometryKeys = new KeyAllocator();
        final Map<String, GeometryConverter.Result> geometries = new HashMap<>();
        final Set<String> emitted = new HashSet<>();
        int items;
        int textures;
        int geometriesConverted;

        Run(Map<String, byte[]> entries) {
            this.entries = entries;
            this.models = new JavaModels(entries, warnings);
        }

        void itemDefinition(String ns, String id, String path, byte[] bytes) {
            JsonObject root;
            try {
                root = JsonParser.parseString(new String(bytes, StandardCharsets.UTF_8)).getAsJsonObject();
            } catch (RuntimeException ex) {
                warnings.add("unparseable item definition: " + path);
                return;
            }
            JsonElement modelEl = root.get("model");
            if (modelEl == null || !modelEl.isJsonObject()) return;

            String modelId = ns + ":" + id;
            boolean vanillaItem = "minecraft".equals(ns) && !id.contains("/");
            // A minecraft definition is that item's own model; any other namespace is an
            // item_model component value, which can sit on any Java item.
            List<String> baseItems = vanillaItem ? List.of(modelId) : options.baseItemsFor(modelId);
            if (baseItems.isEmpty()) {
                warnings.add("skipped " + path + ": item model " + modelId + " has no Java base item configured");
                return;
            }
            for (ItemModelWalker.Leaf leaf : ItemModelWalker.walk(modelEl.getAsJsonObject(), path, warnings)) {
                if (vanillaItem && leaf.predicates().isEmpty()) {
                    // The item's default look (or a retexture of every such item): not a custom item.
                    if (!"minecraft".equals(namespaceOf(JavaModels.normalize(leaf.modelRef())))) {
                        warnings.add("skipped " + path + ": a model for every " + modelId
                                + " is a retexture, not a custom item");
                    }
                    continue;
                }
                define(baseItems, modelId, leaf.predicates(), leaf.modelRef(), ns + "_" + id, leaf.nameHint());
            }
        }

        void legacyOverrides(String id, String path, byte[] bytes) {
            JsonObject root;
            try {
                root = JsonParser.parseString(new String(bytes, StandardCharsets.UTF_8)).getAsJsonObject();
            } catch (RuntimeException ex) {
                return; // reported by validation; vanilla-looking files are not our concern here
            }
            JsonElement overrides = root.get("overrides");
            if (overrides == null || !overrides.isJsonArray()) return;
            String modelId = "minecraft:" + id;
            for (JsonElement el : overrides.getAsJsonArray()) {
                if (!el.isJsonObject()) continue;
                JsonObject override = el.getAsJsonObject();
                JsonElement predEl = override.get("predicate");
                String ref = asString(override.get("model"));
                if (predEl == null || !predEl.isJsonObject() || ref == null) continue;
                List<JsonObject> preds = legacyPredicates(predEl.getAsJsonObject(), path);
                if (preds == null) continue;
                String hint = "cmd" + number(predEl.getAsJsonObject().get("custom_model_data"));
                define(List.of(modelId), modelId, preds, ref, "minecraft_" + id, hint);
            }
        }

        /** Legacy override predicates as Geyser v2 predicates, or {@code null} if not convertible. */
        private List<JsonObject> legacyPredicates(JsonObject predicate, String path) {
            JsonElement cmd = predicate.get("custom_model_data");
            if (cmd == null || !cmd.isJsonPrimitive() || !cmd.getAsJsonPrimitive().isNumber()) {
                return null; // vanilla-style override (pulling, cast, ...): not a custom item
            }
            List<JsonObject> preds = new ArrayList<>();
            JsonObject p = new JsonObject();
            p.addProperty("type", "range_dispatch");
            p.addProperty("property", "custom_model_data");
            p.add("threshold", cmd);
            p.addProperty("index", 0);
            preds.add(p);
            for (Map.Entry<String, JsonElement> e : predicate.entrySet()) {
                switch (e.getKey()) {
                    case "custom_model_data" -> { }
                    case "damage" -> {
                        JsonObject d = new JsonObject();
                        d.addProperty("type", "range_dispatch");
                        d.addProperty("property", "damage");
                        d.add("threshold", e.getValue());
                        d.addProperty("normalize", true);
                        preds.add(d);
                    }
                    case "damaged" -> {
                        JsonObject d = new JsonObject();
                        d.addProperty("type", "condition");
                        d.addProperty("property", "damaged");
                        d.addProperty("expected", e.getValue().getAsDouble() >= 1);
                        preds.add(d);
                    }
                    default -> {
                        warnings.add("skipped an override in " + path + ": predicate '" + e.getKey()
                                + "' has no Geyser equivalent");
                        return null;
                    }
                }
            }
            return preds;
        }

        private void define(List<String> baseItems, String modelId, List<JsonObject> predicates, String modelRef,
                            String name, String hint) {
            String source = modelId + "|" + predicates;
            if (!emitted.add(source)) return;

            JavaModels.Resolved model = models.resolve(modelRef);
            if (model == null) return;
            String geometryId = null;
            String geometryTexture = null;
            String icon;
            if (model.layer0() == null && model.elements() != null && options.convert3d()) {
                String geoKey = geometryKeys.allocate(model.ref());
                geometryId = "geometry." + BEDROCK_NAMESPACE + "." + geoKey;
                String geoPath = "models/entity/" + BEDROCK_NAMESPACE + "/" + geoKey + ".geo.json";
                GeometryConverter.Result geo = packFiles.containsKey(geoPath) ? geometries.get(geoPath)
                        : GeometryConverter.convert(model, geometryId, entries);
                geometries.put(geoPath, geo);
                if (geo.failure() != null) {
                    warnings.add("3D model " + model.ref() + " not converted: " + geo.failure());
                    return;
                }
                if (!packFiles.containsKey(geoPath)) {
                    packFiles.put(geoPath, GSON.toJson(geo.geometry()).getBytes(StandardCharsets.UTF_8));
                    geometriesConverted++;
                    warnings.add("3D model " + model.ref() + " converted; Java display transforms are not,"
                            + " so its in-hand placement follows Bedrock defaults");
                }
                String geoTexPath = texturePath(geo.textureRef());
                geometryTexture = "textures/items/" + texture(geoTexPath, geo.textureRef(), entries.get(geoTexPath));
                // Inventory icon: the particle texture if the model has one, else the geometry's texture.
                String particle = model.textures().get("particle");
                byte[] particleBytes = particle == null ? null : entries.get(texturePath(particle));
                icon = particleBytes != null ? texture(texturePath(particle), particle, particleBytes)
                        : geometryTexture.substring("textures/items/".length());
            } else {
                String texRef = layer0(model, warnings);
                if (texRef == null) return;
                String texPath = texturePath(texRef);
                byte[] texBytes = entries.get(texPath);
                if (texBytes == null) {
                    warnings.add("texture not found: " + texPath + " (model " + modelRef + " of " + modelId + ")");
                    return;
                }
                icon = texture(texPath, texRef, texBytes);
            }

            String desired = hint.isEmpty() ? name : name + "_" + hint;
            for (String baseItem : baseItems) {
                String key = baseItems.size() == 1 ? identifiers.allocate(source, desired)
                        : identifiers.allocate(source + "|" + baseItem, desired + "_" + pathOf(baseItem));
                JsonObject def = new JsonObject();
                def.addProperty("type", "definition");
                def.addProperty("model", modelId);
                def.addProperty("bedrock_identifier", BEDROCK_NAMESPACE + ":" + key);
                JsonObject bedrockOptions = new JsonObject();
                bedrockOptions.addProperty("icon", icon);
                bedrockOptions.addProperty("allow_offhand", true);
                if (model.handheld()) bedrockOptions.addProperty("display_handheld", true);
                def.add("bedrock_options", bedrockOptions);
                if (geometryId != null) {
                    String attachable = "attachables/" + BEDROCK_NAMESPACE + "/" + key + ".json";
                    packFiles.put(attachable, GSON.toJson(attachable(BEDROCK_NAMESPACE + ":" + key, geometryId,
                            geometryTexture)).getBytes(StandardCharsets.UTF_8));
                }
                if (!predicates.isEmpty()) {
                    JsonArray arr = new JsonArray();
                    predicates.forEach(arr::add);
                    def.add("predicate", arr);
                }
                mappingsByItem.computeIfAbsent(baseItem, k -> new JsonArray()).add(def);
                items++;
            }
        }

        /** Adds a texture to the pack (once) and returns its {@code item_texture.json} key. */
        private String texture(String texPath, String texRef, byte[] bytes) {
            // Distinct textures must never share a key: a collision used to drop the second texture.
            String key = textureKeys.allocate(texPath, texRef);
            String bedrockPath = "textures/items/" + key + ".png";
            if (!packFiles.containsKey(bedrockPath)) {
                packFiles.put(bedrockPath, bytes);
                JsonObject td = new JsonObject();
                td.addProperty("textures", "textures/items/" + key);
                textureData.add(key, td);
                textures++;
            }
            return key;
        }
    }

    /**
     * An item attachable: renders {@code geometryId} with {@code texture} when the item
     * {@code identifier} is held. Geyser pairs it with the custom item by identifier.
     */
    static JsonObject attachable(String identifier, String geometryId, String texture) {
        JsonObject materials = new JsonObject();
        materials.addProperty("default", "entity_alphatest");
        materials.addProperty("enchanted", "entity_alphatest_glint");
        JsonObject textures = new JsonObject();
        textures.addProperty("default", texture);
        textures.addProperty("enchanted", "textures/misc/enchanted_item_glint");
        JsonObject geometry = new JsonObject();
        geometry.addProperty("default", geometryId);
        JsonArray controllers = new JsonArray();
        controllers.add("controller.render.item_default");
        JsonObject description = new JsonObject();
        description.addProperty("identifier", identifier);
        description.add("materials", materials);
        description.add("textures", textures);
        description.add("geometry", geometry);
        description.add("render_controllers", controllers);
        JsonObject body = new JsonObject();
        body.add("description", description);
        JsonObject root = new JsonObject();
        root.addProperty("format_version", "1.10.0");
        root.add("minecraft:attachable", body);
        return root;
    }

    static String texturePath(String texRef) {
        return "assets/" + namespaceOf(texRef) + "/textures/" + pathOf(texRef) + ".png";
    }

    // ------------------------------------------------------------------ parsing

    /** @return {@code [namespace, id]} for an {@code assets/<ns>/items/<id>.json}, else {@code null} */
    static String[] parseItemDefPath(String path) {
        String[] p = path.split("/");
        if (p.length < 4) return null;
        if (!p[0].equals("assets") || !p[2].equals("items")) return null;
        if (!path.endsWith(".json")) return null;
        String id = String.join("/", java.util.Arrays.copyOfRange(p, 3, p.length));
        return new String[]{p[1], id.substring(0, id.length() - ".json".length())};
    }

    /** @return the item id for an {@code assets/minecraft/models/item/<id>.json}, else {@code null} */
    static String parseLegacyItemModelPath(String path) {
        String prefix = "assets/minecraft/models/item/";
        if (!path.startsWith(prefix) || !path.endsWith(".json")) return null;
        String id = path.substring(prefix.length(), path.length() - ".json".length());
        return id.isEmpty() || id.contains("/") ? null : id;
    }

    /**
     * The icon texture of a resolved model: its {@code layer0}, or for a model without one
     * and without elements its first texture (best-effort).
     */
    static String layer0(JavaModels.Resolved model, List<String> warnings) {
        if (model == null) return null;
        String layer0 = model.layer0();
        if (layer0 != null) return layer0;
        if (model.elements() != null) {
            warnings.add("model has elements but no layer0 (3D not converted): " + model.ref());
            return null;
        }
        for (String t : model.textures().values()) return t;
        warnings.add("model has no textures" + (model.vanillaParent() != null
                ? " (parent " + model.vanillaParent() + " is vanilla)" : "") + ": " + model.ref());
        return null;
    }

    // ------------------------------------------------------------------ writing

    private byte[] itemTextureJson(JsonObject textureData) {
        JsonObject itemTexture = new JsonObject();
        itemTexture.addProperty("resource_pack_name", options.packName());
        itemTexture.addProperty("texture_name", "atlas.items");
        itemTexture.add("texture_data", textureData);
        return GSON.toJson(itemTexture).getBytes(StandardCharsets.UTF_8);
    }

    /**
     * Manifest version derived from the converted content. Bedrock clients (and Geyser)
     * cache a pack by UUID + version, and the UUIDs here are fixed per pack name, so a
     * fixed version would let clients keep stale icons. {@code [1, a, b]} with {@code a}
     * and {@code b} taken from a SHA-256 of everything that ends up in the pack (and the
     * mappings): the same content always gets the same version, changed content a new one.
     */
    static int[] contentVersion(byte[] itemTextureJson, Map<String, byte[]> textures, byte[] packIcon,
                                byte[] mappingsJson) {
        try {
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-256");
            update(md, "item_texture.json", itemTextureJson);
            new java.util.TreeMap<>(textures).forEach((k, v) -> update(md, k, v));
            if (packIcon != null) update(md, "pack_icon.png", packIcon);
            update(md, "mappings", mappingsJson);
            byte[] h = md.digest();
            return new int[]{1, ((h[0] & 0xff) << 8) | (h[1] & 0xff), ((h[2] & 0xff) << 8) | (h[3] & 0xff)};
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    private static void update(java.security.MessageDigest md, String name, byte[] bytes) {
        md.update(name.getBytes(StandardCharsets.UTF_8));
        md.update((byte) 0);
        md.update(java.nio.ByteBuffer.allocate(4).putInt(bytes.length).array());
        md.update(bytes);
    }

    private void writeMcpack(Path mcpack, byte[] itemTextureJson, Map<String, byte[]> textures, byte[] packIcon,
                             int[] version) throws IOException {
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(mcpack))) {
            putEntry(zos, "manifest.json", GSON.toJson(buildManifest(version)).getBytes(StandardCharsets.UTF_8));
            putEntry(zos, "textures/item_texture.json", itemTextureJson);

            for (Map.Entry<String, byte[]> t : textures.entrySet()) {
                putEntry(zos, t.getKey(), t.getValue());
            }
            if (packIcon != null) {
                putEntry(zos, "pack_icon.png", packIcon);
            }
        }
    }

    private JsonObject buildManifest(int[] version) {
        JsonObject manifest = new JsonObject();
        manifest.addProperty("format_version", 2);

        JsonObject header = new JsonObject();
        header.addProperty("name", options.packName());
        header.addProperty("description", "Bedrock pack generated by PackMerger");
        header.addProperty("uuid", deterministicUuid("header"));
        header.add("version", intArray(version[0], version[1], version[2]));
        header.add("min_engine_version", intArray(1, 21, 0));
        manifest.add("header", header);

        JsonObject module = new JsonObject();
        module.addProperty("type", "resources");
        module.addProperty("uuid", deterministicUuid("module"));
        module.add("version", intArray(version[0], version[1], version[2]));
        JsonArray modules = new JsonArray();
        modules.add(module);
        manifest.add("modules", modules);
        return manifest;
    }

    private static byte[] mappingsJson(Map<String, JsonArray> mappingsByItem) {
        JsonObject root = new JsonObject();
        root.addProperty("format_version", 2);
        JsonObject items = new JsonObject();
        mappingsByItem.forEach(items::add);
        root.add("items", items);
        return GSON.toJson(root).getBytes(StandardCharsets.UTF_8);
    }

    // ------------------------------------------------------------------ helpers

    private String deterministicUuid(String role) {
        return UUID.nameUUIDFromBytes((options.packName() + ":" + role).getBytes(StandardCharsets.UTF_8)).toString();
    }

    private static JsonArray intArray(int a, int b, int c) {
        JsonArray arr = new JsonArray();
        arr.add(a);
        arr.add(b);
        arr.add(c);
        return arr;
    }

    private static void putEntry(ZipOutputStream zos, String name, byte[] bytes) throws IOException {
        zos.putNextEntry(new ZipEntry(name));
        zos.write(bytes);
        zos.closeEntry();
    }

    private static Map<String, byte[]> readZip(Path zip) throws IOException {
        Map<String, byte[]> out = new LinkedHashMap<>();
        try (ZipInputStream zis = new ZipInputStream(Files.newInputStream(zip))) {
            ZipEntry entry;
            byte[] buf = new byte[8192];
            while ((entry = zis.getNextEntry()) != null) {
                if (entry.isDirectory()) continue;
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                int read;
                while ((read = zis.read(buf)) != -1) bos.write(buf, 0, read);
                out.put(entry.getName(), bos.toByteArray());
            }
        }
        return out;
    }

    private static String number(JsonElement n) {
        double d = n.getAsDouble();
        return d == Math.rint(d) ? Long.toString((long) d) : Double.toString(d);
    }

    private static String asString(JsonElement el) {
        return el != null && el.isJsonPrimitive() ? el.getAsString() : null;
    }

    /** Strips a {@code minecraft:} (or any) namespace prefix from a type/property id. */
    static String stripNs(String s) {
        if (s == null) return null;
        int i = s.indexOf(':');
        return i >= 0 ? s.substring(i + 1) : s;
    }

    static String namespaceOf(String ref) {
        int i = ref.indexOf(':');
        return i >= 0 ? ref.substring(0, i) : "minecraft";
    }

    static String pathOf(String ref) {
        int i = ref.indexOf(':');
        return i >= 0 ? ref.substring(i + 1) : ref;
    }

    private static String sanitizeFile(String name) {
        String s = name.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_.-]", "_");
        return s.isBlank() ? "packmerger" : s;
    }
}
