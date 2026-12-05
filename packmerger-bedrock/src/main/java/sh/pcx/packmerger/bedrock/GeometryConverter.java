package sh.pcx.packmerger.bedrock;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Converts a Java model's {@code elements} (cuboids) into Bedrock geometry
 * ({@code minecraft:geometry}, format 1.16.0) for an item attachable.
 *
 * <p>Only conversions that keep the model's look are made. A model is refused, with the
 * reason, when:</p>
 * <ul>
 *   <li>its faces use more than one texture (a Bedrock attachable takes one texture;
 *       PackMerger does not stitch atlases);</li>
 *   <li>a face has a UV {@code rotation} (geometry 1.16.0 has no per-face UV rotation);</li>
 *   <li>an element rotation uses {@code rescale}, or rotates about more than one axis;</li>
 *   <li>the texture is animated ({@code .png.mcmeta} with {@code animation}), missing or not a PNG.</li>
 * </ul>
 * Java {@code display} transforms (hand, head, GUI placement) are not converted: the
 * item sits where Bedrock puts an attachable by default.
 */
final class GeometryConverter {

    private static final List<String> FACES = List.of("north", "south", "east", "west", "up", "down");

    /**
     * Outcome of a conversion.
     *
     * @param geometry   the {@code .geo.json} document, or {@code null} when refused
     * @param textureRef the one texture the geometry uses, or {@code null} when refused
     * @param failure    why it was refused, or {@code null}
     */
    record Result(JsonObject geometry, String textureRef, String failure) {
        static Result refused(String why) {
            return new Result(null, null, why);
        }
    }

    private GeometryConverter() {}

    static Result convert(JavaModels.Resolved model, String geometryId, Map<String, byte[]> entries) {
        JsonArray elements = model.elements();
        if (elements == null || elements.isEmpty()) return Result.refused("no elements");

        Set<String> textures = new LinkedHashSet<>();
        for (JsonElement el : elements) {
            if (!el.isJsonObject()) return Result.refused("an element is not an object");
            JsonObject faces = obj(el.getAsJsonObject(), "faces");
            if (faces == null) continue;
            for (Map.Entry<String, JsonElement> f : faces.entrySet()) {
                if (!f.getValue().isJsonObject()) continue;
                JsonObject face = f.getValue().getAsJsonObject();
                String tex = textureOf(face, model.textures());
                if (tex == null) return Result.refused("a face's texture does not resolve");
                textures.add(tex);
                JsonElement rot = face.get("rotation");
                if (rot != null && rot.isJsonPrimitive() && rot.getAsDouble() % 360 != 0) {
                    return Result.refused("a face has a UV rotation, which Bedrock geometry cannot express");
                }
            }
        }
        if (textures.isEmpty()) return Result.refused("no face has a texture");
        if (textures.size() > 1) {
            return Result.refused("faces use " + textures.size() + " textures; a Bedrock attachable takes one");
        }
        String textureRef = textures.iterator().next();
        String texPath = "assets/" + BedrockConverter.namespaceOf(textureRef) + "/textures/"
                + BedrockConverter.pathOf(textureRef) + ".png";
        int[] size = pngSize(entries.get(texPath));
        if (size == null) return Result.refused("texture " + texPath + " is missing or not a PNG");
        if (isAnimated(entries.get(texPath + ".mcmeta"))) {
            return Result.refused("texture " + texPath + " is animated");
        }
        double sx = size[0] / 16.0;
        double sy = size[1] / 16.0;

        JsonArray cubes = new JsonArray();
        for (JsonElement el : elements) {
            JsonObject element = el.getAsJsonObject();
            double[] from = vec(element.get("from"));
            double[] to = vec(element.get("to"));
            if (from == null || to == null) return Result.refused("an element has no from/to");
            JsonObject cube = new JsonObject();
            cube.add("origin", arr(-to[0] + 8, from[1], from[2] - 8));
            cube.add("size", arr(to[0] - from[0], to[1] - from[1], to[2] - from[2]));
            String rotationProblem = rotation(obj(element, "rotation"), cube);
            if (rotationProblem != null) return Result.refused(rotationProblem);

            JsonObject uv = new JsonObject();
            JsonObject faces = obj(element, "faces");
            if (faces != null) {
                for (String name : FACES) {
                    JsonObject face = obj(faces, name);
                    if (face == null) continue;
                    double[] u = vec4(face.get("uv"));
                    if (u == null) u = defaultUv(name, from, to);
                    JsonObject f = new JsonObject();
                    if (name.equals("up") || name.equals("down")) {
                        f.add("uv", arr(u[2] * sx, u[3] * sy));
                        f.add("uv_size", arr((u[0] - u[2]) * sx, (u[1] - u[3]) * sy));
                    } else {
                        f.add("uv", arr(u[0] * sx, u[1] * sy));
                        f.add("uv_size", arr((u[2] - u[0]) * sx, (u[3] - u[1]) * sy));
                    }
                    uv.add(name, f);
                }
            }
            cube.add("uv", uv);
            cubes.add(cube);
        }

        JsonObject bone = new JsonObject();
        bone.addProperty("name", "packmerger_root");
        bone.add("pivot", arr(0, 8, 0));
        bone.add("cubes", cubes);
        JsonArray bones = new JsonArray();
        bones.add(bone);

        JsonObject description = new JsonObject();
        description.addProperty("identifier", geometryId);
        description.addProperty("texture_width", size[0]);
        description.addProperty("texture_height", size[1]);
        description.addProperty("visible_bounds_width", 4);
        description.addProperty("visible_bounds_height", 4);
        description.add("visible_bounds_offset", arr(0, 0.75, 0));

        JsonObject geo = new JsonObject();
        geo.add("description", description);
        geo.add("bones", bones);
        JsonArray geos = new JsonArray();
        geos.add(geo);
        JsonObject root = new JsonObject();
        root.addProperty("format_version", "1.16.0");
        root.add("minecraft:geometry", geos);
        return new Result(root, textureRef, null);
    }

    /** Sets the cube's pivot and rotation; returns why it cannot, or {@code null}. */
    private static String rotation(JsonObject rotation, JsonObject cube) {
        if (rotation == null) return null;
        JsonElement rescale = rotation.get("rescale");
        if (rescale != null && rescale.isJsonPrimitive() && rescale.getAsBoolean()) {
            return "an element rotation uses rescale";
        }
        double[] origin = vec(rotation.get("origin"));
        if (origin == null) origin = new double[]{8, 8, 8};
        double rx = 0, ry = 0, rz = 0;
        String axis = rotation.has("axis") && rotation.get("axis").isJsonPrimitive()
                ? rotation.get("axis").getAsString() : null;
        if (axis != null) {
            double angle = rotation.has("angle") ? rotation.get("angle").getAsDouble() : 0;
            switch (axis) {
                case "x" -> rx = angle;
                case "y" -> ry = angle;
                case "z" -> rz = angle;
                default -> { return "an element rotates about unknown axis '" + axis + "'"; }
            }
        } else {
            rx = num(rotation.get("x"));
            ry = num(rotation.get("y"));
            rz = num(rotation.get("z"));
            int axes = (rx != 0 ? 1 : 0) + (ry != 0 ? 1 : 0) + (rz != 0 ? 1 : 0);
            if (axes > 1) return "an element rotates about more than one axis";
        }
        cube.add("pivot", arr(-origin[0] + 8, origin[1], origin[2] - 8));
        if (rx != 0 || ry != 0 || rz != 0) cube.add("rotation", arr(-rx, -ry, rz));
        return null;
    }

    /** The UV Java derives for a face that declares none (in 0-16 model units). */
    static double[] defaultUv(String face, double[] from, double[] to) {
        return switch (face) {
            case "north" -> new double[]{16 - to[0], 16 - to[1], 16 - from[0], 16 - from[1]};
            case "south" -> new double[]{from[0], 16 - to[1], to[0], 16 - from[1]};
            case "west" -> new double[]{from[2], 16 - to[1], to[2], 16 - from[1]};
            case "east" -> new double[]{16 - to[2], 16 - to[1], 16 - from[2], 16 - from[1]};
            case "up" -> new double[]{from[0], from[2], to[0], to[2]};
            default -> new double[]{from[0], 16 - to[2], to[0], 16 - from[2]};
        };
    }

    private static String textureOf(JsonObject face, Map<String, String> textures) {
        JsonElement t = face.get("texture");
        if (t == null || !t.isJsonPrimitive()) return null;
        String s = t.getAsString();
        return s.startsWith("#") ? textures.get(s.substring(1)) : s;
    }

    /** @return {@code [width, height]} from a PNG's IHDR, or {@code null} */
    static int[] pngSize(byte[] png) {
        if (png == null || png.length < 24) return null;
        byte[] sig = {(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1a, '\n'};
        for (int i = 0; i < sig.length; i++) if (png[i] != sig[i]) return null;
        int w = ((png[16] & 0xff) << 24) | ((png[17] & 0xff) << 16) | ((png[18] & 0xff) << 8) | (png[19] & 0xff);
        int h = ((png[20] & 0xff) << 24) | ((png[21] & 0xff) << 16) | ((png[22] & 0xff) << 8) | (png[23] & 0xff);
        return w > 0 && h > 0 ? new int[]{w, h} : null;
    }

    private static boolean isAnimated(byte[] mcmeta) {
        if (mcmeta == null) return false;
        try {
            return JsonParser.parseString(new String(mcmeta, StandardCharsets.UTF_8)).getAsJsonObject()
                    .has("animation");
        } catch (RuntimeException e) {
            return false;
        }
    }

    private static JsonObject obj(JsonObject o, String key) {
        JsonElement e = o.get(key);
        return e != null && e.isJsonObject() ? e.getAsJsonObject() : null;
    }

    private static double num(JsonElement e) {
        return e != null && e.isJsonPrimitive() && e.getAsJsonPrimitive().isNumber() ? e.getAsDouble() : 0;
    }

    private static double[] vec(JsonElement e) {
        if (e == null || !e.isJsonArray() || e.getAsJsonArray().size() != 3) return null;
        JsonArray a = e.getAsJsonArray();
        try {
            return new double[]{a.get(0).getAsDouble(), a.get(1).getAsDouble(), a.get(2).getAsDouble()};
        } catch (RuntimeException ex) {
            return null;
        }
    }

    private static double[] vec4(JsonElement e) {
        if (e == null || !e.isJsonArray() || e.getAsJsonArray().size() != 4) return null;
        JsonArray a = e.getAsJsonArray();
        try {
            return new double[]{a.get(0).getAsDouble(), a.get(1).getAsDouble(),
                    a.get(2).getAsDouble(), a.get(3).getAsDouble()};
        } catch (RuntimeException ex) {
            return null;
        }
    }

    private static JsonArray arr(double... values) {
        JsonArray a = new JsonArray();
        for (double v : values) {
            double r = Math.round(v * 10000) / 10000.0;
            if (r == Math.rint(r) && Math.abs(r) < 1e9) a.add((long) r);
            else a.add(r);
        }
        return a;
    }
}
