package sh.pcx.packmerger.merge;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * Builds, caches and hands out the {@link VanillaAssetIndex} of the running Minecraft
 * version ({@code validation.vanilla-assets}).
 *
 * <p>The index comes from the client jar named by Mojang's version manifest: the manifest
 * gives the version's JSON, which gives the client jar's URL and SHA-1. The jar is streamed
 * (only entry names and the atlas definitions are read, nothing is extracted), its SHA-1 is
 * checked, the version's asset index adds the sound files (not in the jar), and the index is cached as {@code <cache>/<version>.idx.gz}, so the download
 * happens once per Minecraft version.</p>
 *
 * <p>Everything runs on the executor passed to {@link #ensure}. When the download fails
 * (offline server, blocked host) the reason is kept for {@link #describe()} and callers
 * get {@code null}: the checks fall back to assuming every {@code minecraft:} reference is
 * vanilla, as they do with the feature off. A later {@link #ensure} tries again.</p>
 *
 * <p>Bukkit-free; the HTTP transport is injectable for tests.</p>
 */
public final class VanillaAssets {

    /** Opens a URL for reading (the default is {@link java.net.http.HttpClient}). */
    public interface Fetcher {
        InputStream open(URI uri) throws IOException;
    }

    /** Where progress and failures are logged. */
    public interface Log {
        void info(String message);

        void warning(String message);
    }

    private final File cacheDir;
    private final Fetcher fetcher;
    private final Log log;

    private volatile VanillaAssetIndex current;
    private volatile String failure;
    private volatile CompletableFuture<VanillaAssetIndex> inFlight;
    private volatile String inFlightVersion;

    public VanillaAssets(File cacheDir, Fetcher fetcher, Log log) {
        this.cacheDir = cacheDir;
        this.fetcher = fetcher;
        this.log = log;
    }

    /** The default transport: Java's HTTP client with connect and read time-outs. */
    public static Fetcher httpFetcher() {
        HttpClient client = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build();
        return uri -> {
            HttpRequest request = HttpRequest.newBuilder(uri).timeout(Duration.ofMinutes(5))
                    .header("User-Agent", "PackMerger").GET().build();
            try {
                HttpResponse<InputStream> response = client.send(request, HttpResponse.BodyHandlers.ofInputStream());
                if (response.statusCode() != 200) {
                    response.body().close();
                    throw new IOException("HTTP " + response.statusCode() + " from " + uri.getHost());
                }
                return response.body();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("interrupted", e);
            }
        };
    }

    /**
     * @return the index for {@code version} if it is loaded, else {@code null} (never blocks)
     */
    public VanillaAssetIndex current(String version) {
        VanillaAssetIndex index = current;
        return index != null && index.version().equals(version) ? index : null;
    }

    /** @return the reason the last attempt failed, or {@code null} */
    public String failure() {
        return failure;
    }

    /** @return one line for {@code /pm lint} and {@code /pm status} */
    public String describe(String version) {
        VanillaAssetIndex index = current(version);
        if (index != null) return "vanilla asset index for " + version + " (" + index.size() + " files)";
        CompletableFuture<VanillaAssetIndex> f = inFlight;
        if (f != null && !f.isDone() && version.equals(inFlightVersion)) return "vanilla asset index for " + version + " is being built";
        if (failure != null) return "no vanilla asset index (" + failure + ")";
        return "no vanilla asset index yet";
    }

    /**
     * Loads the index for {@code version} from the cache, or builds it, on {@code executor}.
     * Concurrent calls for the same version share one attempt.
     *
     * @return a future with the index, or {@code null} when it could not be built
     */
    public synchronized CompletableFuture<VanillaAssetIndex> ensure(String version, String manifestUrl, Executor executor) {
        VanillaAssetIndex loaded = current(version);
        if (loaded != null) return CompletableFuture.completedFuture(loaded);
        CompletableFuture<VanillaAssetIndex> running = inFlight;
        if (running != null && !running.isDone() && version.equals(inFlightVersion)) return running;
        CompletableFuture<VanillaAssetIndex> f = CompletableFuture.supplyAsync(() -> load(version, manifestUrl), executor);
        inFlight = f;
        inFlightVersion = version;
        return f;
    }

    /** Synchronous body of {@link #ensure}. */
    VanillaAssetIndex load(String version, String manifestUrl) {
        File cached = cacheFile(version);
        if (cached.isFile()) {
            try (InputStream in = new GZIPInputStream(Files.newInputStream(cached.toPath()))) {
                VanillaAssetIndex index = VanillaAssetIndex.read(in);
                if (index.version().equals(version) && !index.hasAssetObjects()) {
                    // Cached before sounds were indexed: add them if Mojang is reachable.
                    try {
                        index = index.withAssetObjects(assetObjects(versionJson(version, manifestUrl)));
                        save(index, cached);
                    } catch (IOException | RuntimeException e) {
                        log.warning("Could not add the sounds to the vanilla asset index (" + e.getMessage()
                                + "); minecraft: sound references are not checked");
                    }
                }
                if (index.version().equals(version)) {
                    current = index;
                    failure = null;
                    return index;
                }
            } catch (IOException e) {
                log.warning("The cached vanilla asset index " + cached.getName() + " is unreadable ("
                        + e.getMessage() + "); building it again");
            }
        }
        try {
            log.info("Building the vanilla asset index for Minecraft " + version
                    + " from Mojang's client jar (one download per version; validation.vanilla-assets)");
            long start = System.currentTimeMillis();
            VanillaAssetIndex index = download(version, manifestUrl);
            save(index, cached);
            current = index;
            failure = null;
            log.info("Vanilla asset index for " + version + " ready: " + index.size() + " files ("
                    + (System.currentTimeMillis() - start) + " ms)");
            return index;
        } catch (IOException | RuntimeException e) {
            failure = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            log.warning("Could not build the vanilla asset index for Minecraft " + version + " (" + failure
                    + "). minecraft: references are not checked until it can be built (next /pm lint or "
                    + "/pm reload tries again).");
            return null;
        }
    }

    private VanillaAssetIndex download(String version, String manifestUrl) throws IOException {
        JsonObject versionJson = versionJson(version, manifestUrl);
        VanillaAssetIndex index = clientJarIndex(version, versionJson);
        try {
            return index.withAssetObjects(assetObjects(versionJson));
        } catch (IOException | RuntimeException e) {
            log.warning("Could not read the asset index of Minecraft " + version + " (" + e.getMessage()
                    + "); minecraft: sound references are not checked");
            return index;
        }
    }

    /**
     * The keys of the version's asset index {@code objects} (sounds and other launcher
     * assets that are not in the client jar), SHA-1 checked.
     */
    private java.util.Set<String> assetObjects(JsonObject versionJson) throws IOException {
        JsonObject assetIndex = versionJson.has("assetIndex") && versionJson.get("assetIndex").isJsonObject()
                ? versionJson.getAsJsonObject("assetIndex") : null;
        if (assetIndex == null || !assetIndex.has("url")) throw new IOException("the version JSON names no asset index");
        String expectedSha1 = assetIndex.has("sha1") ? assetIndex.get("sha1").getAsString() : null;
        MessageDigest sha1 = sha1();
        java.util.Set<String> keys;
        try (InputStream raw = fetcher.open(URI.create(assetIndex.get("url").getAsString()));
             DigestInputStream in = new DigestInputStream(raw, sha1)) {
            byte[] json = in.readAllBytes();
            keys = VanillaAssetIndex.assetObjectKeys(new java.io.ByteArrayInputStream(json));
        }
        String actual = HexFormat.of().formatHex(sha1.digest());
        if (expectedSha1 != null && !expectedSha1.equalsIgnoreCase(actual)) {
            throw new IOException("asset index SHA-1 mismatch (expected " + expectedSha1 + ", got " + actual + ")");
        }
        return keys;
    }

    /** The version JSON of {@code version}, found through the manifest. */
    private JsonObject versionJson(String version, String manifestUrl) throws IOException {
        JsonObject manifest = readJson(URI.create(manifestUrl));
        String versionUrl = null;
        JsonElement versions = manifest.get("versions");
        if (versions != null && versions.isJsonArray()) {
            for (JsonElement v : versions.getAsJsonArray()) {
                if (!v.isJsonObject()) continue;
                JsonObject o = v.getAsJsonObject();
                if (o.has("id") && version.equals(o.get("id").getAsString()) && o.has("url")) {
                    versionUrl = o.get("url").getAsString();
                    break;
                }
            }
        }
        if (versionUrl == null) throw new IOException("Minecraft " + version + " is not in the version manifest");
        return readJson(URI.create(versionUrl));
    }

    /** The index of the client jar's {@code assets/minecraft/} files, SHA-1 checked. */
    private VanillaAssetIndex clientJarIndex(String version, JsonObject versionJson) throws IOException {
        JsonObject client = versionJson.has("downloads") && versionJson.get("downloads").isJsonObject()
                && versionJson.getAsJsonObject("downloads").has("client")
                ? versionJson.getAsJsonObject("downloads").getAsJsonObject("client") : null;
        if (client == null || !client.has("url")) throw new IOException("the version JSON names no client jar");
        String expectedSha1 = client.has("sha1") ? client.get("sha1").getAsString() : null;

        MessageDigest sha1 = sha1();
        VanillaAssetIndex index;
        try (InputStream raw = fetcher.open(URI.create(client.get("url").getAsString()));
             DigestInputStream in = new DigestInputStream(raw, sha1)) {
            index = VanillaAssetIndex.fromClientJar(in, version);
            in.transferTo(OutputStream.nullOutputStream()); // the digest covers the whole file
        }
        String actual = HexFormat.of().formatHex(sha1.digest());
        if (expectedSha1 != null && !expectedSha1.equalsIgnoreCase(actual)) {
            throw new IOException("client jar SHA-1 mismatch (expected " + expectedSha1 + ", got " + actual + ")");
        }
        return index;
    }

    private JsonObject readJson(URI uri) throws IOException {
        try (InputStream in = fetcher.open(uri)) {
            JsonElement el = JsonParser.parseString(new String(in.readAllBytes(), StandardCharsets.UTF_8));
            if (!el.isJsonObject()) throw new IOException("unexpected JSON from " + uri.getHost());
            return el.getAsJsonObject();
        } catch (com.google.gson.JsonParseException e) {
            throw new IOException("invalid JSON from " + uri.getHost(), e);
        }
    }

    private void save(VanillaAssetIndex index, File target) {
        try {
            Files.createDirectories(cacheDir.toPath());
            File tmp = new File(cacheDir, target.getName() + ".tmp");
            try (OutputStream out = new GZIPOutputStream(Files.newOutputStream(tmp.toPath()))) {
                index.write(out);
            }
            try {
                Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            // Still usable in memory; it is downloaded again after a restart.
            log.warning("Could not cache the vanilla asset index (" + e.getMessage() + ")");
        }
    }

    /** @return the cache file for a version (the name keeps only safe characters) */
    File cacheFile(String version) {
        return new File(cacheDir, version.replaceAll("[^A-Za-z0-9._-]", "_") + ".idx.gz");
    }

    private static MessageDigest sha1() {
        try {
            return MessageDigest.getInstance("SHA-1");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
