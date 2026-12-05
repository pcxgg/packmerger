package sh.pcx.packmerger.merge.strategy;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.Map;

/**
 * Merges {@code assets/<namespace>/sounds.json} files.
 *
 * <p>Minecraft's sounds.json maps event names (e.g. {@code "entity.player.hurt"}) to
 * objects containing a {@code sounds} array. When two packs define sounds for the
 * same event, the desired behaviour is concat — both packs' sound variants should
 * be available for random selection at runtime rather than one replacing the other.</p>
 *
 * <p>{@code "replace": true} is honoured the way the client stacks packs: an event
 * whose higher-priority definition sets it discards the lower-priority pack's sounds
 * (the client would do the same with the two packs loaded separately). The merged
 * event keeps {@code replace: true} when either side set it, because a lower-priority
 * pack that replaced the vanilla sounds must keep replacing them after the merge.</p>
 *
 * <p>Other properties ({@code subtitle}) follow standard high-priority-wins
 * semantics. A malformed side (an event that is not an object, or a {@code sounds}
 * value that is not an array) is never merged: the well-formed side is used whole and
 * a warning names the event, so one broken entry cannot abort the pack's merge.</p>
 */
public class SoundsMergeStrategy implements MergeStrategy {

    private static final String SOUNDS_KEY = "sounds";
    private static final String REPLACE_KEY = "replace";

    @Override
    public boolean matches(String path) {
        return path.toLowerCase().matches(OVERLAY_PREFIX + "assets/[^/]+/sounds\\.json");
    }

    @Override
    public JsonObject merge(JsonObject high, JsonObject low, MergeContext ctx) {
        JsonObject result = low.deepCopy();
        for (Map.Entry<String, JsonElement> entry : high.entrySet()) {
            String soundEvent = entry.getKey();
            JsonElement highValue = entry.getValue();
            JsonElement lowValue = result.get(soundEvent);

            if (lowValue == null) {
                result.add(soundEvent, highValue.deepCopy());
                continue;
            }
            boolean highOk = isWellFormedEvent(highValue);
            boolean lowOk = isWellFormedEvent(lowValue);
            if (!highOk && lowOk) {
                ctx.warn("sound event '" + soundEvent + "' in " + ctx.highLabel() + " is malformed (it must be an "
                        + "object whose 'sounds' is an array); kept the definition from " + ctx.lowLabel());
                continue;
            }
            if (!lowOk) {
                if (highOk) {
                    ctx.warn("sound event '" + soundEvent + "' in " + ctx.lowLabel() + " is malformed (it must be an "
                            + "object whose 'sounds' is an array); used the definition from " + ctx.highLabel());
                }
                result.add(soundEvent, highValue.deepCopy());
                continue;
            }

            JsonObject highObj = highValue.getAsJsonObject();
            JsonObject lowObj = lowValue.getAsJsonObject();
            if (isReplace(highObj)) {
                // The higher-priority pack replaces the event: the lower pack's sounds are dropped.
                result.add(soundEvent, highObj.deepCopy());
                ctx.note("sound event '" + soundEvent + "': " + ctx.highLabel() + " sets \"replace\": true, so the "
                        + "sounds from " + ctx.lowLabel() + " were dropped");
                continue;
            }

            JsonObject merged = lowObj.deepCopy();
            // Concat the sounds arrays (high-priority variants first)
            if (highObj.has(SOUNDS_KEY) && lowObj.has(SOUNDS_KEY)) {
                JsonArray concat = new JsonArray();
                for (JsonElement e : highObj.getAsJsonArray(SOUNDS_KEY)) concat.add(e.deepCopy());
                for (JsonElement e : lowObj.getAsJsonArray(SOUNDS_KEY)) concat.add(e.deepCopy());
                merged.add(SOUNDS_KEY, concat);
            } else if (highObj.has(SOUNDS_KEY)) {
                merged.add(SOUNDS_KEY, highObj.getAsJsonArray(SOUNDS_KEY).deepCopy());
            }

            // Other metadata (subtitle) — high-priority wins
            for (Map.Entry<String, JsonElement> prop : highObj.entrySet()) {
                if (!prop.getKey().equals(SOUNDS_KEY)) {
                    merged.add(prop.getKey(), prop.getValue().deepCopy());
                }
            }
            // The lower pack replaced the sounds below it (vanilla); the merged event still must.
            if (isReplace(lowObj)) merged.addProperty(REPLACE_KEY, true);

            result.add(soundEvent, merged);
        }
        return result;
    }

    /** An event the client can read: an object whose {@code sounds}, if present, is an array. */
    private static boolean isWellFormedEvent(JsonElement event) {
        if (!event.isJsonObject()) return false;
        JsonElement sounds = event.getAsJsonObject().get(SOUNDS_KEY);
        return sounds == null || sounds.isJsonArray();
    }

    private static boolean isReplace(JsonObject event) {
        JsonElement replace = event.get(REPLACE_KEY);
        return replace != null && replace.isJsonPrimitive() && replace.getAsJsonPrimitive().isBoolean()
                && replace.getAsBoolean();
    }

    @Override
    public String name() {
        return "sounds";
    }
}
