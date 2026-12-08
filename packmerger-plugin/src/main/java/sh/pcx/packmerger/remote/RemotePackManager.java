package sh.pcx.packmerger.remote;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonSyntaxException;
import sh.pcx.packmerger.PackMergerBootstrap;
import sh.pcx.packmerger.merge.MergeLimits;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/**
 * Fetches {@link RemoteSpec remote packs} over HTTP(S) into the local
 * {@code packs/.remote-cache/} directory so the existing merge pipeline can
 * consume them by their alias.
 *
 * <p>Caching uses {@code ETag} / {@code Last-Modified} headers stored in a
 * sidecar JSON next to each cached zip, so repeat fetches against unchanged
 * origins return {@code 304 Not Modified} and skip the download. If the origin
 * is unreachable but a cached copy exists, the cache is preserved and used
 * for this merge — a transient network blip doesn't take the pack offline.</p>
 *
 * <p>Uses the JDK's {@link HttpClient}; no new runtime dependencies. All fetches
 * run synchronously off the main thread (the caller decides scheduling).</p>
 */
public class RemotePackManager {

    private static final Pattern ENV_VAR = Pattern.compile("\\$\\{([A-Z_][A-Z0-9_]*)\\}");

    /** The messages the fetcher logs; the plugin routes them to its {@link PluginLogger}. */
    public interface Log {
        void remote(String message);
        void warning(String message);
        void debug(String message);
    }

    /**
     * How long a download may take: {@code idle} without a byte arriving (a stalled
     * origin), {@code total} from sending the request to the last byte. Without these a
     * response that stops mid-body blocked its caller (a reload, the scheduled refresh)
     * for good: {@link HttpRequest#timeout} only covers the wait for the headers.
     */
    public record Timeouts(Duration idle, Duration total) {
        /** 60 s without data, 10 minutes overall. */
        public static final Timeouts DEFAULT = new Timeouts(Duration.ofSeconds(60), Duration.ofMinutes(10));
    }

    private final Log logger;
    private final HttpClient client;
    private final File cacheDir;
    private final Supplier<MergeLimits> limits;
    private final Timeouts timeouts;

    public RemotePackManager(PackMergerBootstrap plugin) {
        this(pluginLog(plugin),
                HttpClient.newBuilder()
                        .connectTimeout(Duration.ofSeconds(30))
                        .followRedirects(HttpClient.Redirect.NORMAL)
                        .build(),
                new File(plugin.getPacksFolder(), ".remote-cache"),
                () -> plugin.getConfigManager() == null ? MergeLimits.DEFAULT
                        : plugin.getConfigManager().getMergeLimits());
    }

    /** Visible for testing: a fetcher with its own client, cache folder and caps. */
    RemotePackManager(Log logger, HttpClient client, File cacheDir, Supplier<MergeLimits> limits) {
        this(logger, client, cacheDir, limits, Timeouts.DEFAULT);
    }

    /** Visible for testing: as above, with its own download time limits. */
    RemotePackManager(Log logger, HttpClient client, File cacheDir, Supplier<MergeLimits> limits, Timeouts timeouts) {
        this.logger = logger;
        this.client = client;
        this.cacheDir = cacheDir;
        this.limits = limits;
        this.timeouts = timeouts;
    }

    private static Log pluginLog(PackMergerBootstrap plugin) {
        return new Log() {
            @Override public void remote(String message) { plugin.getPluginLogger().remote(message); }
            @Override public void warning(String message) { plugin.getPluginLogger().warning(message); }
            @Override public void debug(String message) { plugin.getPluginLogger().debug(message); }
        };
    }

    /** @return {@code packs/.remote-cache/} — created on demand */
    public File cacheDir() {
        if (!cacheDir.exists()) cacheDir.mkdirs();
        return cacheDir;
    }

    /**
     * @return the canonical cache file for the given alias
     *         ({@code packs/.remote-cache/<alias>.zip})
     */
    public File cacheFile(String alias) {
        return new File(cacheDir(), alias + ".zip");
    }

    /** Why a batch is fetched; {@link #MANUAL} and {@link #SCHEDULED} ignore the refresh policy. */
    public enum Trigger { STARTUP, RELOAD, MANUAL, SCHEDULED }

    /**
     * Fetches every remote spec whose refresh policy matches the given trigger.
     */
    public List<FetchResult> fetchAll(List<RemoteSpec> specs, Trigger trigger) {
        List<FetchResult> out = new ArrayList<>();
        for (RemoteSpec spec : specs) {
            boolean eligible = switch (trigger) {
                // on-reload packs are fetched on startup too; on-startup packs only then.
                case STARTUP -> spec.shouldFetchOnStartup() || spec.shouldFetchOnReload();
                case RELOAD -> spec.shouldFetchOnReload();
                case MANUAL, SCHEDULED -> true;
            };
            if (!eligible) {
                out.add(new FetchResult(spec.alias(), FetchResult.Status.SKIPPED_BY_POLICY,
                        "refresh policy " + spec.refresh() + " does not apply on " + trigger));
                continue;
            }
            out.add(fetch(spec));
        }
        return out;
    }

    /**
     * Fetches a single remote spec, honoring cached ETag/Last-Modified so we
     * return early when the origin hasn't changed.
     */
    public FetchResult fetch(RemoteSpec spec) {
        return fetchInto(spec, cacheDir());
    }

    /**
     * Same as {@link #fetch(RemoteSpec)} but downloads into {@code dir/<alias>.zip}
     * (with its {@code <alias>.meta.json} sidecar). Used by plugin-pack discovery to
     * stage URL-published plugin packs into {@code packs/.plugin-packs/}.
     */
    public FetchResult fetchInto(RemoteSpec spec, File dir) {
        dir.mkdirs();
        String resolvedUrl = substituteEnv(spec.url());
        // Log the configured URL, never the resolved one: ${VAR} may hold a token,
        // and query strings / user-info often carry credentials too.
        String shownUrl = redactUrl(spec.url());
        File cacheFile = new File(dir, spec.alias() + ".zip");
        File metaFile = new File(dir, spec.alias() + ".meta.json");

        // HTTPS guard — overridden only when allow-http is explicitly set
        if (resolvedUrl.startsWith("http://") && !spec.allowHttp()) {
            String msg = "refusing plain-HTTP URL (set allow-http: true to opt in): " + shownUrl;
            logger.warning("[remote] " + msg);
            return failure(spec, cacheFile, msg);
        }

        // A cached copy that failed an earlier pin waits next to the cache, out of the merge.
        // If the pin now accepts it (the pin was corrected, or removed), it is used again.
        File setAside = new File(dir, spec.alias() + UNPINNED_SUFFIX);
        if (setAside.isFile() && !cacheFile.isFile()) {
            boolean accepted = !spec.isPinned() || spec.sha256().equals(sha256OrNull(setAside));
            if (accepted) {
                try {
                    Files.move(setAside.toPath(), cacheFile.toPath(), StandardCopyOption.REPLACE_EXISTING);
                    logger.remote(spec.alias() + ": the cached copy set aside for not matching the previous pin "
                            + "is used again (" + (spec.isPinned() ? "it matches the pin" : "no pin") + ")");
                } catch (IOException e) {
                    logger.debug("[remote] " + spec.alias() + ": could not restore " + setAside.getName() + ": "
                            + e.getMessage());
                }
            }
        }

        // A pinned pack whose cached copy already has the pinned hash needs no download.
        // A cached copy with another hash is not the pinned pack: it is moved aside (out of
        // the merge, not deleted) and replaced only by a download that matches the pin, so a
        // mistyped pin or an unreachable origin does not lose it.
        if (spec.isPinned() && cacheFile.isFile()) {
            String cached = sha256OrNull(cacheFile);
            if (spec.sha256().equals(cached)) {
                logger.debug("[remote] " + spec.alias() + ": cached copy matches the pinned SHA-256; not downloading");
                return new FetchResult(spec.alias(), FetchResult.Status.NOT_MODIFIED,
                        "pinned SHA-256 matches the cached copy");
            }
            try {
                Files.move(cacheFile.toPath(), setAside.toPath(), StandardCopyOption.REPLACE_EXISTING);
                Files.deleteIfExists(metaFile.toPath());
            } catch (IOException e) {
                String msg = "the cached copy does not match the pinned SHA-256 and could not be moved aside ("
                        + e.getMessage() + "); left out of the merge";
                logger.warning("[remote] " + spec.alias() + ": " + msg);
                return new FetchResult(spec.alias(), FetchResult.Status.ERROR_NO_CACHE, msg);
            }
            logger.warning("[remote] " + spec.alias() + ": the cached copy does not match the pinned SHA-256; "
                    + "downloading the pinned pack (the old copy is kept as " + setAside.getName() + ")");
        }

        // Conditional headers only make sense while the cached zip is still there: if
        // someone deleted it, a 304 would leave nothing to merge.
        CachedMeta meta = cacheFile.isFile() ? loadMeta(metaFile) : null;

        HttpRequest.Builder req;
        try {
            req = HttpRequest.newBuilder()
                    .uri(URI.create(resolvedUrl))
                    .timeout(timeouts.total())
                    .GET();
        } catch (IllegalArgumentException e) {
            String msg = "invalid URL " + shownUrl;
            logger.warning("[remote] " + spec.alias() + ": " + msg);
            return failure(spec, cacheFile, msg);
        }
        applyAuth(req, spec.auth());
        if (meta != null && meta.etag() != null) req.header("If-None-Match", meta.etag());
        if (meta != null && meta.lastModified() != null) req.header("If-Modified-Since", meta.lastModified());

        File tmp = new File(dir, spec.alias() + ".zip.part");
        try {
            long deadline = System.nanoTime() + timeouts.total().toNanos();
            HttpResponse<java.util.concurrent.Flow.Publisher<List<java.nio.ByteBuffer>>> resp =
                    client.send(req.build(), HttpResponse.BodyHandlers.ofPublisher());
            int code = resp.statusCode();
            TimedBody timedBody = new TimedBody(timeouts.idle(), timeouts.total(), deadline);
            resp.body().subscribe(timedBody);
            try (InputStream body = timedBody) {
                if (code == 304) {
                    if (!cacheFile.isFile()) {
                        String msg = "304 Not Modified but no cached copy to use";
                        logger.warning("[remote] " + spec.alias() + ": " + msg);
                        return failure(spec, cacheFile, msg);
                    }
                    logger.remote("not modified: " + spec.alias() + " (using cache)");
                    return new FetchResult(spec.alias(), FetchResult.Status.NOT_MODIFIED, "304 Not Modified");
                }
                if (code < 200 || code >= 300) {
                    String msg = "HTTP " + code + " from " + shownUrl;
                    logger.warning("[remote] " + spec.alias() + ": " + msg);
                    return failure(spec, cacheFile, msg);
                }

                MergeLimits caps = limits.get();
                long declared = resp.headers().firstValueAsLong("Content-Length").orElse(-1);
                if (declared >= 0 && caps.downloadTooLarge(declared)) {
                    String msg = tooLargeMessage(declared, caps);
                    logger.warning("[remote] " + spec.alias() + ": " + msg);
                    return failure(spec, cacheFile, msg);
                }

                // Stream to a temp file, then atomic-rename so a torn or oversized
                // download never replaces a good cached copy.
                MessageDigest digest = sha256();
                long written = copyCapped(body, tmp.toPath(), caps.maxRemoteDownloadBytes(), digest);
                if (written < 0) {
                    Files.deleteIfExists(tmp.toPath());
                    String msg = tooLargeMessage(-1, caps);
                    logger.warning("[remote] " + spec.alias() + ": " + msg);
                    return failure(spec, cacheFile, msg);
                }
                String downloadedSha256 = HexFormat.of().formatHex(digest.digest());
                if (spec.isPinned() && !spec.sha256().equals(downloadedSha256)) {
                    Files.deleteIfExists(tmp.toPath());
                    String msg = "SHA-256 mismatch (pinned " + spec.sha256().substring(0, 12) + "…, downloaded "
                            + downloadedSha256.substring(0, 12) + "…); download discarded";
                    logger.warning("[remote] " + spec.alias() + ": " + msg);
                    return failure(spec, cacheFile, msg);
                }
                // An origin without ETag/Last-Modified answers 200 with the same bytes: compare
                // with what was cached so an unchanged pack does not count as a change.
                String previousSha256 = previousSha256(cacheFile, meta);
                boolean changed = !downloadedSha256.equals(previousSha256);
                Files.move(tmp.toPath(), cacheFile.toPath(), StandardCopyOption.REPLACE_EXISTING);
                if (setAside.isFile() && !setAside.delete()) {
                    logger.debug("[remote] " + spec.alias() + ": could not delete " + setAside.getName());
                }

                // Capture conditional-request headers for next time
                CachedMeta newMeta = new CachedMeta(
                        resp.headers().firstValue("ETag").orElse(null),
                        resp.headers().firstValue("Last-Modified").orElse(null),
                        Instant.now().toString(), downloadedSha256);
                saveMeta(metaFile, newMeta);

                String detail = written + " bytes" + (changed ? "" : ", unchanged");
                logger.remote("fetched " + spec.alias() + ": " + detail);
                return new FetchResult(spec.alias(), FetchResult.Status.FETCHED, detail, changed);
            }
        } catch (IOException | InterruptedException e) {
            if (e instanceof InterruptedException) Thread.currentThread().interrupt();
            try { Files.deleteIfExists(tmp.toPath()); } catch (IOException ignored) { }
            String msg = e.getClass().getSimpleName() + ": " + redactMessage(e.getMessage(), resolvedUrl, shownUrl);
            logger.warning("[remote] " + spec.alias() + ": " + msg);
            return failure(spec, cacheFile, msg);
        }
    }

    /** A download that stalled or ran past its overall time limit. */
    static final class DownloadTimeoutException extends IOException {
        DownloadTimeoutException(String message) {
            super(message);
        }
    }

    /**
     * A response body read with time limits: each read waits at most {@code idle} for the
     * next chunk, and none past {@code deadline}. On a timeout the response is cancelled
     * (closing the connection) and the read throws {@link DownloadTimeoutException}, so the
     * caller always gets control back.
     */
    static final class TimedBody extends InputStream
            implements java.util.concurrent.Flow.Subscriber<List<java.nio.ByteBuffer>> {

        private static final Object END = new Object();

        private final java.util.concurrent.BlockingQueue<Object> queue = new java.util.concurrent.LinkedBlockingQueue<>();
        private final long idleNanos;
        private final Duration idle;
        private final Duration total;
        private final long deadline;
        private volatile java.util.concurrent.Flow.Subscription subscription;
        private java.util.Iterator<java.nio.ByteBuffer> chunks;
        private java.nio.ByteBuffer current;
        private boolean finished;

        TimedBody(Duration idle, Duration total, long deadlineNanoTime) {
            this.idle = idle;
            this.total = total;
            this.idleNanos = idle.toNanos();
            this.deadline = deadlineNanoTime;
        }

        @Override
        public void onSubscribe(java.util.concurrent.Flow.Subscription s) {
            subscription = s;
            s.request(1);
        }

        @Override
        public void onNext(List<java.nio.ByteBuffer> item) {
            queue.offer(item);
        }

        @Override
        public void onError(Throwable t) {
            queue.offer(t);
        }

        @Override
        public void onComplete() {
            queue.offer(END);
        }

        @Override
        public int read() throws IOException {
            byte[] one = new byte[1];
            int n = read(one, 0, 1);
            return n < 0 ? -1 : one[0] & 0xff;
        }

        @Override
        @SuppressWarnings("unchecked")
        public int read(byte[] b, int off, int len) throws IOException {
            if (len == 0) return 0;
            while (current == null || !current.hasRemaining()) {
                if (chunks != null && chunks.hasNext()) {
                    current = chunks.next();
                    continue;
                }
                if (finished) return -1;
                if (chunks != null) {
                    chunks = null;
                    subscription.request(1); // this list is consumed: ask for the next one
                }
                Object next = poll();
                if (next == END) {
                    finished = true;
                    return -1;
                }
                if (next instanceof Throwable t) {
                    finished = true;
                    throw t instanceof IOException io ? io : new IOException(t.getMessage(), t);
                }
                chunks = ((List<java.nio.ByteBuffer>) next).iterator();
            }
            int n = Math.min(len, current.remaining());
            current.get(b, off, n);
            return n;
        }

        private Object poll() throws IOException {
            long left = deadline - System.nanoTime();
            try {
                Object next = left <= 0 ? queue.poll() : queue.poll(Math.min(idleNanos, left),
                        java.util.concurrent.TimeUnit.NANOSECONDS);
                if (next != null) return next;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                close();
                throw new java.io.InterruptedIOException("download interrupted");
            }
            close();
            if (deadline - System.nanoTime() <= 0) {
                throw new DownloadTimeoutException("download did not finish within " + describe(total) + "; aborted");
            }
            throw new DownloadTimeoutException("no data received for " + describe(idle) + " (stalled download); aborted");
        }

        @Override
        public void close() {
            finished = true;
            java.util.concurrent.Flow.Subscription s = subscription;
            if (s != null) s.cancel();
        }

        private static String describe(Duration d) {
            long seconds = d.toSeconds();
            if (seconds >= 60 && seconds % 60 == 0) return (seconds / 60) + " min";
            if (seconds > 0) return seconds + " s";
            return d.toMillis() + " ms";
        }
    }

    private static FetchResult failure(RemoteSpec spec, File cacheFile, String msg) {
        if (!cacheFile.isFile() && new File(cacheFile.getParentFile(), spec.alias() + UNPINNED_SUFFIX).isFile()) {
            msg += "; the cached copy does not match the pinned SHA-256, so '" + spec.alias()
                    + "' is left out of the merge (kept as " + spec.alias() + UNPINNED_SUFFIX
                    + ", used again if the pin is changed to match it)";
        }
        return new FetchResult(spec.alias(),
                cacheFile.isFile() ? FetchResult.Status.ERROR_USING_CACHE : FetchResult.Status.ERROR_NO_CACHE, msg);
    }

    /** Suffix of a cached copy set aside because it does not match the pin; never merged. */
    public static final String UNPINNED_SUFFIX = ".zip.unpinned";

    private static String sha256OrNull(File file) {
        try {
            return sha256Hex(file);
        } catch (IOException e) {
            return null;
        }
    }

    private static String tooLargeMessage(long size, MergeLimits caps) {
        return "download " + (size >= 0 ? "of " + MergeLimits.describe(size) + " " : "")
                + "exceeds merge.limits.max-remote-download-mb ("
                + MergeLimits.describe(caps.maxRemoteDownloadBytes()) + "); aborted";
    }

    /**
     * Copies {@code in} to {@code target}, stopping once more than {@code cap} bytes
     * have arrived ({@code cap <= 0}: no cap).
     *
     * @return the bytes written, or {@code -1} if the cap was exceeded
     */
    static long copyCapped(InputStream in, Path target, long cap) throws IOException {
        return copyCapped(in, target, cap, null);
    }

    /** {@link #copyCapped(InputStream, Path, long)} that also feeds every byte to {@code digest} (may be null). */
    static long copyCapped(InputStream in, Path target, long cap, MessageDigest digest) throws IOException {
        long total = 0;
        byte[] buf = new byte[64 * 1024];
        try (OutputStream out = Files.newOutputStream(target)) {
            int n;
            while ((n = in.read(buf)) != -1) {
                total += n;
                if (cap > 0 && total > cap) return -1;
                out.write(buf, 0, n);
                if (digest != null) digest.update(buf, 0, n);
            }
        }
        return total;
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        }
    }

    /** @return the lowercase hex SHA-256 of {@code file} */
    public static String sha256Hex(File file) throws IOException {
        MessageDigest digest = sha256();
        byte[] buf = new byte[64 * 1024];
        try (InputStream in = Files.newInputStream(file.toPath())) {
            int n;
            while ((n = in.read(buf)) != -1) digest.update(buf, 0, n);
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    /**
     * Makes a URL safe to log: drops user-info and replaces the query and fragment
     * with {@code ?…}. {@code ${VAR}} placeholders are kept as written (they name a
     * variable, not its value). Visible for testing.
     */
    public static String redactUrl(String url) {
        if (url == null) return null;
        String out = url;
        int hash = out.indexOf('#');
        if (hash >= 0) out = out.substring(0, hash);
        int q = out.indexOf('?');
        boolean hadQuery = q >= 0;
        if (hadQuery) out = out.substring(0, q);
        int scheme = out.indexOf("://");
        if (scheme >= 0) {
            int hostStart = scheme + 3;
            int pathStart = out.indexOf('/', hostStart);
            int at = out.lastIndexOf('@', pathStart < 0 ? out.length() - 1 : pathStart);
            if (at >= hostStart) out = out.substring(0, hostStart) + out.substring(at + 1);
        }
        return hadQuery ? out + "?…" : out;
    }

    private static String redactMessage(String message, String resolvedUrl, String shownUrl) {
        if (message == null) return null;
        return resolvedUrl == null || resolvedUrl.isEmpty() ? message : message.replace(resolvedUrl, shownUrl);
    }

    /**
     * Deletes cached downloads in {@code packs/.remote-cache/} whose alias is no
     * longer declared under {@code remote-packs:}, so a removed remote pack stops
     * being merged.
     *
     * @return the aliases whose cached zip was deleted
     */
    public List<String> pruneUndeclared(List<RemoteSpec> declared) {
        if (!cacheDir.isDirectory()) return List.of();
        java.util.Set<String> keep = new java.util.HashSet<>();
        for (RemoteSpec spec : declared) keep.add(spec.alias());
        List<String> pruned = sh.pcx.packmerger.discovery.PluginPackStager.prune(cacheDir, keep);
        for (String alias : pruned) {
            logger.remote("removed cached pack '" + alias + "' (no longer declared in remote-packs)");
        }
        return pruned;
    }

    private void applyAuth(HttpRequest.Builder req, RemoteSpec.AuthSpec auth) {
        if (auth == null || auth.isNone()) return;
        switch (auth.type().toLowerCase()) {
            case "bearer" -> {
                String token = substituteEnv(auth.token());
                if (token != null && !token.isEmpty()) req.header("Authorization", "Bearer " + token);
            }
            case "basic" -> {
                String user = substituteEnv(auth.username());
                String pass = substituteEnv(auth.password());
                if (user != null && pass != null) {
                    String credentials = user + ":" + pass;
                    String encoded = Base64.getEncoder().encodeToString(credentials.getBytes(StandardCharsets.UTF_8));
                    req.header("Authorization", "Basic " + encoded);
                }
            }
            default -> logger.warning("[remote] unknown auth type '" + auth.type() + "' — sending unauthenticated");
        }
    }

    /**
     * Replaces {@code ${NAME}} placeholders with the corresponding environment
     * variable, or logs a warning if the variable is unset. Pass-through for
     * strings without placeholders. Visible-for-testing.
     */
    public static String substituteEnv(String raw) {
        if (raw == null) return null;
        Matcher m = ENV_VAR.matcher(raw);
        if (!m.find()) return raw;
        m.reset();
        StringBuilder out = new StringBuilder();
        while (m.find()) {
            String var = m.group(1);
            String value = System.getenv(var);
            m.appendReplacement(out, Matcher.quoteReplacement(value == null ? "" : value));
        }
        m.appendTail(out);
        return out.toString();
    }

    /**
     * Record stored next to each cached zip capturing the conditional-request
     * headers the origin returned last time. Plain Gson JSON, not versioned —
     * we can break the format at any time because it's regenerated on every fetch.
     */
    private record CachedMeta(String etag, String lastModified, String fetchedAt, String sha256) {}

    /** The SHA-256 of the cached zip before this fetch: from the sidecar, else hashed; {@code null} if none. */
    private String previousSha256(File cacheFile, CachedMeta meta) {
        if (!cacheFile.isFile()) return null;
        if (meta != null && meta.sha256() != null) return meta.sha256();
        try {
            return sha256Hex(cacheFile);
        } catch (IOException e) {
            return null;
        }
    }

    private CachedMeta loadMeta(File f) {
        if (!f.isFile()) return null;
        try {
            String json = Files.readString(f.toPath(), StandardCharsets.UTF_8);
            JsonObject obj = JsonParser.parseString(json).getAsJsonObject();
            return new CachedMeta(
                    obj.has("etag") && !obj.get("etag").isJsonNull() ? obj.get("etag").getAsString() : null,
                    obj.has("lastModified") && !obj.get("lastModified").isJsonNull() ? obj.get("lastModified").getAsString() : null,
                    obj.has("fetchedAt") && !obj.get("fetchedAt").isJsonNull() ? obj.get("fetchedAt").getAsString() : null,
                    obj.has("sha256") && !obj.get("sha256").isJsonNull() ? obj.get("sha256").getAsString() : null);
        } catch (IOException | JsonSyntaxException | IllegalStateException e) {
            return null;
        }
    }

    private void saveMeta(File f, CachedMeta meta) {
        JsonObject obj = new JsonObject();
        obj.addProperty("etag", meta.etag());
        obj.addProperty("lastModified", meta.lastModified());
        obj.addProperty("fetchedAt", meta.fetchedAt());
        obj.addProperty("sha256", meta.sha256());
        try {
            Files.writeString(f.toPath(), obj.toString(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            logger.debug("[remote] could not save cache meta for " + f.getName() + ": " + e.getMessage());
        }
    }

    /** Helper for tests. */
    static Map<String, String> parseMeta(Path metaFile) throws IOException {
        Map<String, String> out = new HashMap<>();
        if (!Files.isRegularFile(metaFile)) return out;
        String json = Files.readString(metaFile, StandardCharsets.UTF_8);
        JsonObject obj = JsonParser.parseString(json).getAsJsonObject();
        obj.entrySet().forEach(e -> out.put(e.getKey(),
                e.getValue().isJsonNull() ? null : e.getValue().getAsString()));
        return out;
    }
}
