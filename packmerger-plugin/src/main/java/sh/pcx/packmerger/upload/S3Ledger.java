package sh.pcx.packmerger.upload;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * The record of the objects this PackMerger instance uploaded to an S3 bucket, kept in
 * {@code plugins/PackMerger/cache/s3-uploads.json}.
 *
 * <p>Retention used to list the bucket prefix and delete every {@code .zip} beyond the
 * newest N. With the default empty prefix that included other servers' packs (and any
 * unrelated zip), so two backends sharing a bucket deleted each other's live pack.
 * Retention now only ever considers keys recorded here, i.e. objects this instance
 * uploaded itself, and {@link S3UploadProvider} additionally checks the object's
 * uploader metadata before deleting, in case another instance has since uploaded the
 * same content-addressed key.</p>
 *
 * <p>The file also holds this instance's random id. Entries are scoped by endpoint and
 * bucket, so pointing the config at another bucket starts a separate list.</p>
 */
public final class S3Ledger {

    /** One uploaded object. */
    public record Entry(String key, long uploadedAtMillis) {}

    private final Path file;
    private String instanceId;
    /** scope ("endpoint|bucket") -> key -> upload time. */
    private final Map<String, Map<String, Long>> scopes = new LinkedHashMap<>();

    private S3Ledger(Path file) {
        this.file = file;
    }

    /** Loads the ledger, or starts an empty one if the file is missing or unreadable. */
    public static S3Ledger load(Path file) {
        S3Ledger ledger = new S3Ledger(file);
        if (Files.isRegularFile(file)) {
            try {
                JsonObject root = JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8))
                        .getAsJsonObject();
                if (root.has("instance") && root.get("instance").isJsonPrimitive()) {
                    ledger.instanceId = root.get("instance").getAsString();
                }
                JsonObject scopes = root.has("scopes") && root.get("scopes").isJsonObject()
                        ? root.getAsJsonObject("scopes") : new JsonObject();
                for (Map.Entry<String, JsonElement> scope : scopes.entrySet()) {
                    Map<String, Long> keys = new LinkedHashMap<>();
                    for (JsonElement el : scope.getValue().getAsJsonArray()) {
                        JsonObject o = el.getAsJsonObject();
                        keys.put(o.get("key").getAsString(), o.get("uploadedAt").getAsLong());
                    }
                    ledger.scopes.put(scope.getKey(), keys);
                }
            } catch (IOException | RuntimeException e) {
                // Unreadable: start over. Objects recorded before are then simply never
                // deleted by retention, which is the safe direction.
                ledger.scopes.clear();
            }
        }
        if (ledger.instanceId == null || ledger.instanceId.isBlank()) {
            ledger.instanceId = UUID.randomUUID().toString();
        }
        return ledger;
    }

    /** @return this instance's id, stored with every object it uploads */
    public synchronized String instanceId() {
        return instanceId;
    }

    /** Records (or refreshes the time of) an uploaded key. */
    public synchronized void record(String scope, String key, long nowMillis) {
        scopes.computeIfAbsent(scope, s -> new LinkedHashMap<>()).put(key, nowMillis);
    }

    /** Forgets a key (deleted, or found to belong to another instance). */
    public synchronized void forget(String scope, String key) {
        Map<String, Long> keys = scopes.get(scope);
        if (keys != null) keys.remove(key);
    }

    /** @return the keys recorded for {@code scope} */
    public synchronized List<Entry> entries(String scope) {
        List<Entry> out = new ArrayList<>();
        Map<String, Long> keys = scopes.get(scope);
        if (keys != null) keys.forEach((k, t) -> out.add(new Entry(k, t)));
        return out;
    }

    /**
     * Chooses what retention may delete: everything this instance uploaded beyond the
     * {@code keepLatest} most recent uploads, never a protected key.
     *
     * @param uploaded      the keys this instance uploaded (any order)
     * @param keepLatest    how many of the most recent uploads to keep; {@code <= 0} keeps all
     * @param protectedKeys keys that must survive whatever their age: the object just
     *                      uploaded and the one the published record points at
     * @return the keys to delete, oldest first
     */
    public static List<String> selectForDeletion(List<Entry> uploaded, int keepLatest, Set<String> protectedKeys) {
        if (keepLatest <= 0 || uploaded.size() <= keepLatest) return List.of();
        List<Entry> newestFirst = new ArrayList<>(uploaded);
        newestFirst.sort(Comparator.comparingLong(Entry::uploadedAtMillis).reversed()
                .thenComparing(Entry::key));
        List<String> stale = new ArrayList<>();
        for (int i = newestFirst.size() - 1; i >= keepLatest; i--) {
            String key = newestFirst.get(i).key();
            if (!protectedKeys.contains(key)) stale.add(key);
        }
        return stale;
    }

    /** Writes the ledger (temp file, then move). */
    public synchronized void save() throws IOException {
        JsonObject root = new JsonObject();
        root.addProperty("instance", instanceId);
        JsonObject scopesJson = new JsonObject();
        for (Map.Entry<String, Map<String, Long>> scope : scopes.entrySet()) {
            JsonArray arr = new JsonArray();
            scope.getValue().forEach((k, t) -> {
                JsonObject o = new JsonObject();
                o.addProperty("key", k);
                o.addProperty("uploadedAt", t);
                arr.add(o);
            });
            scopesJson.add(scope.getKey(), arr);
        }
        root.add("scopes", scopesJson);
        if (file.getParent() != null) Files.createDirectories(file.getParent());
        Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
        Files.writeString(tmp, root.toString(), StandardCharsets.UTF_8);
        Files.move(tmp, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
    }
}
