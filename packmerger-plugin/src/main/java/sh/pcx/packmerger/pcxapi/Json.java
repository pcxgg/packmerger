package sh.pcx.packmerger.pcxapi;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonPrimitive;
import com.google.gson.TypeAdapter;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;

import java.io.IOException;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * JSON for the PCX service client, on the Gson the server already ships: answers are read into
 * plain Java values ({@code Map}, {@code List}, {@code String}, {@code Double}, {@code Boolean},
 * {@code null}), so the readers never touch Gson types. Stateless; any thread.
 */
public final class Json {

    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();
    private static final TypeAdapter<JsonElement> ELEMENTS = GSON.getAdapter(JsonElement.class);
    /** Deeper than anything the service sends. */
    private static final int MAX_DEPTH = 64;

    private Json() {
    }

    /**
     * Reads one JSON value.
     *
     * @throws IllegalArgumentException when {@code text} is not strict JSON
     */
    @SuppressWarnings("deprecation") // setLenient: the one strictness switch every server's Gson has
    public static Object parse(String text) {
        if (text == null) {
            throw new IllegalArgumentException("not JSON: nothing");
        }
        try (JsonReader reader = new JsonReader(new StringReader(text))) {
            reader.setLenient(false);
            JsonElement element = ELEMENTS.read(reader);
            if (reader.peek() != JsonToken.END_DOCUMENT) {
                throw new IllegalArgumentException("not JSON: text after the value");
            }
            return toJava(element, 0);
        } catch (IOException | JsonParseException | IllegalStateException | StackOverflowError e) {
            throw new IllegalArgumentException("not JSON: " + e.getMessage(), e);
        }
    }

    /** {@code text} as a JSON string literal, quotes included. */
    public static String quote(String text) {
        return GSON.toJson(text == null ? "" : text);
    }

    private static Object toJava(JsonElement element, int depth) {
        if (depth > MAX_DEPTH) {
            throw new IllegalArgumentException("not JSON the service sends: nested too deeply");
        }
        if (element == null || element.isJsonNull()) {
            return null;
        }
        if (element instanceof JsonObject object) {
            Map<String, Object> out = new LinkedHashMap<>();
            object.entrySet().forEach(entry -> out.put(entry.getKey(), toJava(entry.getValue(), depth + 1)));
            return out;
        }
        if (element instanceof JsonArray array) {
            List<Object> out = new ArrayList<>(array.size());
            array.forEach(item -> out.add(toJava(item, depth + 1)));
            return out;
        }
        JsonPrimitive primitive = element.getAsJsonPrimitive();
        if (primitive.isBoolean()) {
            return primitive.getAsBoolean();
        }
        if (primitive.isNumber()) {
            return primitive.getAsDouble();
        }
        return primitive.getAsString();
    }
}
