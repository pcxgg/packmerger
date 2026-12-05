package sh.pcx.packmerger.upload;

import sh.pcx.packmerger.config.ConfigManager;
import sh.pcx.packmerger.remote.RemotePackManager;

import java.io.File;
import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Upload provider that pushes the merged pack to any S3-compatible object
 * store (AWS S3, Cloudflare R2, Backblaze B2). Uses the MinIO Java SDK so
 * one implementation covers all three — they all speak the same API.
 *
 * <p>Two key strategies are supported:</p>
 * <ul>
 *   <li><b>content-addressed</b> (default) — object key is {@code &lt;prefix&gt;&lt;sha1&gt;.zip}.
 *       Each new merge writes a new key, so clients that have cached the
 *       previous URL keep their cached copy until a hash change forces a
 *       re-download. A retention policy (see {@code keep-latest}) keeps
 *       storage bounded by deleting older keys after each successful upload.
 *       When another PackMerger instance already owns that key (same content on two
 *       servers sharing a bucket), this instance uploads to
 *       {@code &lt;prefix&gt;&lt;sha1&gt;-&lt;instance&gt;.zip} instead, so neither server's
 *       retention can delete the object the other one publishes.</li>
 *   <li><b>stable</b> — object key is {@code &lt;prefix&gt;&lt;server-name&gt;.zip}; every
 *       merge overwrites the same object. Simpler, but breaks client-side
 *       HTTP caching since the URL doesn't change on new merges.</li>
 * </ul>
 *
 * <p>For private buckets, set {@code acl: "private"} and the provider will
 * return a presigned URL instead of a public one, valid for
 * {@code presign-duration-hours} hours (at most seven days). A presigned URL expires,
 * so the plugin re-signs the published one on a timer ({@link #refreshIfDue}) without
 * uploading the object again. Public buckets return a plain URL
 * constructed either from {@code public-url-base} (typically a CDN domain
 * pointing at the bucket) or from endpoint + bucket + key.</p>
 *
 * <p><b>The SDK is loaded lazily.</b> This class has no SDK imports. The SDK-backed
 * {@link S3Backend} is created on the first upload, after the runtime libraries were
 * downloaded and verified ({@code backendFactory}); if that fails (no route to Maven
 * Central), the upload fails with that reason, the rest of the plugin is unaffected,
 * and the next upload tries again.</p>
 *
 * <p><b>Retention only touches this instance's own uploads</b>: see {@link S3Ledger}.</p>
 */
public class S3UploadProvider implements UploadProvider {

    /** Creates the SDK-backed backend; may download libraries, so it can fail and block. */
    public interface BackendFactory {
        S3Backend create() throws Exception;
    }

    /** SigV4 presigned URLs cannot outlive seven days. */
    static final int MAX_PRESIGN_HOURS = 7 * 24;

    private final ConfigManager.S3Config cfg;
    private final String serverName;
    private final BackendFactory backendFactory;
    private final S3Ledger ledger;
    private final Supplier<? extends Collection<String>> publishedUrls;
    private final Consumer<String> info;
    private final Consumer<String> warning;
    private final Consumer<String> debug;

    private S3Backend backend;

    /** An object uploaded, the URL returned for it and when that URL was signed. */
    private record Signed(String key, String url, Instant signedAt) {}

    /** How many recent uploads keep a re-signable URL (a pack and its variants, a few times over). */
    private static final int SIGNED_KEPT = 64;

    /** URL handed out -> the object behind it, for the recent uploads (oldest first). */
    private final Map<String, Signed> signed = new LinkedHashMap<>();

    /**
     * @param cfg            {@code upload.s3}
     * @param serverName     this server's name (stable key strategy)
     * @param backendFactory creates the SDK-backed backend on first use
     * @param ledger         record of this instance's uploads
     * @param publishedUrls  supplies the URLs players are offered now, or being published (the
     *                       pack and its per-client-version variants; never deleted)
     * @throws IllegalStateException if the endpoint, bucket or credentials are missing
     */
    public S3UploadProvider(ConfigManager.S3Config cfg, String serverName, BackendFactory backendFactory,
                            S3Ledger ledger, Supplier<? extends Collection<String>> publishedUrls,
                            Consumer<String> info, Consumer<String> warning, Consumer<String> debug) {
        this.cfg = cfg;
        this.serverName = serverName;
        this.backendFactory = backendFactory;
        this.ledger = ledger;
        this.publishedUrls = publishedUrls;
        this.info = info;
        this.warning = warning;
        this.debug = debug;
        validate(cfg);

        info.accept("S3 provider configured: endpoint=" + cfg.endpoint()
                + " bucket=" + cfg.bucket()
                + " key-strategy=" + (cfg.isContentAddressed() ? "content-addressed" : "stable")
                + " acl=" + cfg.acl());
        if (cfg.isPrivateAcl() && cfg.presignHours() > MAX_PRESIGN_HOURS) {
            warning.accept("upload.s3.presign-duration-hours is " + cfg.presignHours() + ", but presigned URLs "
                    + "cannot be valid for more than " + MAX_PRESIGN_HOURS + " hours (7 days); using "
                    + MAX_PRESIGN_HOURS + ".");
        }
    }

    /** Checks the settings that need no SDK, so a misconfiguration is reported at startup. */
    static void validate(ConfigManager.S3Config cfg) {
        if (cfg.endpoint().isEmpty() || cfg.bucket().isEmpty()) {
            throw new IllegalStateException("S3 upload provider requires upload.s3.endpoint and upload.s3.bucket to be set");
        }
        String access = RemotePackManager.substituteEnv(cfg.accessKey());
        String secret = RemotePackManager.substituteEnv(cfg.secretKey());
        if (access == null || access.isEmpty() || secret == null || secret.isEmpty()) {
            throw new IllegalStateException("S3 upload provider requires upload.s3.access-key and upload.s3.secret-key to be set");
        }
    }

    /** @return the backend, created (and its libraries loaded) on first use */
    private synchronized S3Backend backend() throws Exception {
        if (backend == null) {
            try {
                backend = backendFactory.create();
            } catch (Exception | LinkageError e) {
                throw new IllegalStateException("the S3 provider is unavailable: " + e.getMessage()
                        + ". Uploads to S3 are skipped until this is fixed; everything else keeps working"
                        + " (set upload.fallback, e.g. [\"self-host\"], to keep publishing meanwhile).", e);
            }
        }
        return backend;
    }

    /**
     * Loads the SDK ahead of the first upload so a download problem is reported at
     * startup instead of at the first merge. Blocks on the network: call it off the main
     * thread. A failure is logged and retried by the next upload.
     */
    public void prepare() {
        try {
            backend();
        } catch (Exception e) {
            warning.accept(e.getMessage());
        }
    }

    @Override
    public String upload(File file, String sha1Hex) throws Exception {
        return upload(file, sha1Hex, null);
    }

    /**
     * A variant is content-addressed like the pack; with the stable key strategy it gets a
     * stable key of its own ({@code <server>-merged-pack-<variant>.zip}).
     */
    @Override
    public String uploadVariant(File file, String sha1Hex, String variant) throws Exception {
        return upload(file, sha1Hex, variant);
    }

    private String upload(File file, String sha1Hex, String variant) throws Exception {
        S3Backend s3 = backend();
        String key = resolveKey(sha1Hex, variant);
        String acl = cfg.isPrivateAcl() ? null : cfg.acl();

        long start = System.currentTimeMillis();
        if (cfg.isContentAddressed() && ownedByAnotherInstance(s3, key)) {
            // Another server published the same content under the shared key and its
            // retention will delete that object some day: use a key of our own.
            key = instanceKey(sha1Hex);
        }
        s3.upload(file, key, cfg.cacheControl(), acl, ledger.instanceId());
        if (cfg.isContentAddressed() && key.equals(resolveKey(sha1Hex)) && ownedByAnotherInstance(s3, key)) {
            // Another server uploaded the same content at the same moment and won.
            key = instanceKey(sha1Hex);
            s3.upload(file, key, cfg.cacheControl(), acl, ledger.instanceId());
        }
        long elapsed = System.currentTimeMillis() - start;
        info.accept("S3 uploaded: " + key + " (" + file.length() + " bytes, " + elapsed + "ms)");

        if (cfg.isContentAddressed()) {
            ledger.record(scope(), key, System.currentTimeMillis());
            saveLedger();
            // Retention: trim this instance's older content-addressed objects.
            if (cfg.retainLatest() > 0) {
                try {
                    enforceRetention(s3, key);
                } catch (Exception e) {
                    warning.accept("[s3] retention pass failed (" + e.getMessage() + "); continuing");
                }
            }
        }

        String url = buildPublicUrl(s3, key);
        remember(new Signed(key, url, Instant.now()));
        return url;
    }

    /** Resolves the object key based on the configured strategy. */
    String resolveKey(String sha1Hex) {
        return resolveKey(sha1Hex, null);
    }

    /** Resolves the object key of the pack ({@code variant == null}) or one of its variants. */
    String resolveKey(String sha1Hex, String variant) {
        String prefix = cfg.pathPrefix() == null ? "" : cfg.pathPrefix();
        if (cfg.isContentAddressed()) {
            return prefix + sha1Hex + ".zip";
        }
        String stable = (serverName == null || serverName.isEmpty() || serverName.equalsIgnoreCase("default"))
                ? "merged-pack" : serverName + "-merged-pack";
        return prefix + stable + (variant == null ? "" : "-" + variant) + ".zip";
    }

    private synchronized void remember(Signed s) {
        signed.put(s.url(), s);
        Iterator<String> oldest = signed.keySet().iterator();
        while (signed.size() > SIGNED_KEPT && oldest.hasNext()) {
            oldest.next();
            oldest.remove();
        }
    }

    /**
     * The content-addressed key used when the shared one belongs to another instance:
     * {@code <prefix><sha1>-<first 8 characters of this instance's id>.zip}.
     */
    String instanceKey(String sha1Hex) {
        String prefix = cfg.pathPrefix() == null ? "" : cfg.pathPrefix();
        String id = ledger.instanceId().replace("-", "");
        return prefix + sha1Hex + "-" + id.substring(0, Math.min(8, id.length())) + ".zip";
    }

    /**
     * @return {@code true} if {@code key} exists and its uploader metadata names another
     *         PackMerger instance. An object without that metadata (uploaded by an older
     *         version or another tool) or a failed lookup counts as free to overwrite.
     */
    private boolean ownedByAnotherInstance(S3Backend s3, String key) {
        try {
            String owner = s3.uploaderOf(key);
            return owner != null && !owner.isEmpty() && !owner.equals(ledger.instanceId());
        } catch (Exception e) {
            debug.accept("[s3] could not read the metadata of " + key + ": " + e.getMessage());
            return false;
        }
    }

    /** Public URL construction: presigned for private buckets, else public-url-base or endpoint-style. */
    private String buildPublicUrl(S3Backend s3, String key) throws Exception {
        if (cfg.isPrivateAcl()) {
            return s3.presignGet(key, presignHours());
        }
        return plainUrl(key);
    }

    private String plainUrl(String key) {
        if (cfg.publicUrlBase() != null && !cfg.publicUrlBase().isEmpty()) {
            String base = cfg.publicUrlBase();
            return (base.endsWith("/") ? base : base + "/") + key;
        }
        // Fall back to <endpoint>/<bucket>/<key>
        String ep = cfg.endpoint();
        if (ep.endsWith("/")) ep = ep.substring(0, ep.length() - 1);
        return ep + "/" + cfg.bucket() + "/" + key;
    }

    private int presignHours() {
        return Math.max(1, Math.min(cfg.presignHours(), MAX_PRESIGN_HOURS));
    }

    // ---------------------------------------------------------------------
    // Presigned URL refresh
    // ---------------------------------------------------------------------

    /**
     * @return how often a presigned URL must be re-signed, or {@code null} when URLs
     *         never expire (public buckets)
     */
    public Duration refreshInterval() {
        return cfg.isPrivateAcl() ? refreshInterval(presignHours()) : null;
    }

    /**
     * Half the presigned lifetime, at least one minute: a player handed the URL just
     * before a refresh still has the other half to start the download.
     */
    static Duration refreshInterval(int presignHours) {
        Duration half = Duration.ofHours(Math.max(1, presignHours)).dividedBy(2);
        return half.compareTo(Duration.ofMinutes(1)) < 0 ? Duration.ofMinutes(1) : half;
    }

    /**
     * Re-signs {@code publishedUrl} if it is this provider's latest presigned URL and
     * half its lifetime has passed. The object is not uploaded again.
     *
     * @param publishedUrl the URL players are currently offered
     * @param now          the current time
     * @return the new URL, or {@code null} if nothing is due (public bucket, the published
     *         URL came from another provider or an older upload, or it is still fresh)
     * @throws Exception if signing failed; the next call tries again
     */
    public String refreshIfDue(String publishedUrl, Instant now) throws Exception {
        Duration interval = refreshInterval();
        if (interval == null || publishedUrl == null) return null;
        Signed found;
        synchronized (this) {
            found = signed.get(publishedUrl);
        }
        if (found == null) return null;
        if (now.isBefore(found.signedAt().plus(interval))) return null;
        String url = backend().presignGet(found.key(), presignHours());
        synchronized (this) {
            signed.remove(publishedUrl);
        }
        remember(new Signed(found.key(), url, now));
        return url;
    }

    // ---------------------------------------------------------------------
    // Retention
    // ---------------------------------------------------------------------

    private String scope() {
        return cfg.endpoint() + "|" + cfg.bucket();
    }

    /**
     * Deletes this instance's older content-addressed objects so only the N most
     * recent remain. Never deletes {@code keepKey} (just uploaded) or an object behind
     * a published URL (the pack's or a variant's, also those of a publish in progress), and never an object whose uploader metadata names
     * another instance (it re-uploaded the same content; the key is then dropped from
     * this instance's ledger instead).
     */
    private void enforceRetention(S3Backend s3, String keepKey) throws Exception {
        Set<String> protectedKeys = new HashSet<>();
        protectedKeys.add(keepKey);
        Collection<String> live = publishedUrls.get();
        List<S3Ledger.Entry> uploaded = ledger.entries(scope());
        if (live != null) {
            for (String url : live) {
                if (url == null) continue;
                for (S3Ledger.Entry e : uploaded) {
                    if (urlPointsAt(url, e.key())) protectedKeys.add(e.key());
                }
            }
        }

        int removed = 0;
        for (String key : S3Ledger.selectForDeletion(uploaded, cfg.retainLatest(), protectedKeys)) {
            try {
                String owner = s3.uploaderOf(key);
                if (owner == null) {
                    ledger.forget(scope(), key); // already gone
                } else if (!owner.equals(ledger.instanceId())) {
                    debug.accept("[s3] " + key + " was uploaded again by another PackMerger instance; leaving it");
                    ledger.forget(scope(), key);
                } else {
                    s3.remove(key);
                    ledger.forget(scope(), key);
                    removed++;
                }
            } catch (Exception e) {
                debug.accept("[s3] could not remove " + key + ": " + e.getMessage());
            }
        }
        saveLedger();
        if (removed > 0) {
            info.accept("S3 retention: deleted " + removed + " older object(s) uploaded by this server; kept "
                    + cfg.retainLatest());
        }
    }

    /** @return {@code true} if {@code url} (plain or presigned, i.e. with a query) is the URL of {@code key} */
    static boolean urlPointsAt(String url, String key) {
        int query = url.indexOf('?');
        String path = query >= 0 ? url.substring(0, query) : url;
        return path.endsWith("/" + key);
    }

    private void saveLedger() {
        try {
            ledger.save();
        } catch (Exception e) {
            warning.accept("[s3] could not save the upload ledger (" + e.getMessage()
                    + "); retention may skip objects uploaded in this session");
        }
    }
}
