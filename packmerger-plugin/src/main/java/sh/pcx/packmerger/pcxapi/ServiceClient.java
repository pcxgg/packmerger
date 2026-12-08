package sh.pcx.packmerger.pcxapi;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;

/**
 * The plugin's one client for the PCX service at {@value #BASE_URL} (contract: pcx-api's
 * docs/API.md, version 1). Everything the service says is advisory, so this class never blocks
 * a caller and never lets a failure out where it could affect the plugin:
 *
 * <ul>
 *   <li>{@link #fetch} ({@code GET /v1/plugins/packmerger}) is what runs at start-up and every few
 *   hours. Any failure (offline, DNS, TLS, timeout, an unexpected status, a body that does not
 *   parse) is one debug line and an empty result; the last good answer stays.</li>
 *   <li>{@link #translation} and {@link #report} only run when an admin asks, so their failures
 *   are a {@link ServiceException} the command shows that admin.</li>
 * </ul>
 *
 * <p>Requests carry no information about the server: the GETs say nothing but the plugin's
 * name and version in the User-Agent, and only {@link #report}, which an admin confirms, sends
 * anything else. All calls are asynchronous on the HTTP client's own threads (5 second connect
 * and answer timeouts); the futures complete there. {@link #close} on disable.
 */
public final class ServiceClient implements AutoCloseable {

    /** The service. Tests and the e2e servers point the plugin elsewhere with a system property. */
    public static final String BASE_URL = "https://api.pcx.sh";
    /** The plugin's id on the service. */
    public static final String PLUGIN_ID = "packmerger";
    /** The documentation, for links in messages. */
    public static final String DOCS_URL = "https://docs.pcx.sh/packmerger/";
    /** The download page (GitHub Releases or SpigotMC), when an update has no link of its own. */
    public static final String DOWNLOAD_URL = "https://get.pcx.sh/packmerger";
    /** A language code as the service names translations: {@code de}, {@code pt_br}. */
    public static final Pattern LANGUAGE_CODE = Pattern.compile("[a-z]{2,3}([_-][a-z0-9]{2,8})?");
    /** The largest translation file the service serves. */
    static final int MAX_TRANSLATION_BYTES = 131_072;
    /** A plugin answer larger than this is not what the service sends. */
    private static final int MAX_INFO_BYTES = 1 << 20;
    private static final Duration TIMEOUT = Duration.ofSeconds(5);
    private static final Duration ADMIN_TIMEOUT = Duration.ofSeconds(15);

    /** A downloaded language file, already checked against its SHA-256. */
    public record Translation(String code, String text, String sha256, String pluginVersion) {
    }

    /** A stored report: {@code url} is the only way back to it. */
    public record Submitted(String id, String url, String expires) {
    }

    private record Cached(PluginInfo info, String etag) {
    }

    private final PluginLog log;
    private final String baseUrl;
    private final String userAgent;
    private final HttpClient http;
    private final AtomicReference<Cached> last = new AtomicReference<>();

    /**
     * @param baseUrl usually {@link #BASE_URL}; tests point it at a local server
     * @param running the version of this jar
     */
    public ServiceClient(PluginLog log, String baseUrl, String running) {
        this.log = log;
        this.baseUrl = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        this.userAgent = "PackMerger/" + running;
        this.http = HttpClient.newBuilder()
                .connectTimeout(TIMEOUT)
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    // ------------------------------------------------------------------ plugin information

    /**
     * Asks for the plugin's record. Never completes exceptionally: a failure is a debug line and
     * an empty result. Sends the last ETag, so an unchanged record costs no body.
     */
    public CompletableFuture<Optional<PluginInfo>> fetch() {
        Cached cached = last.get();
        HttpRequest.Builder request = get("/v1/plugins/" + PLUGIN_ID, TIMEOUT);
        if (cached != null && cached.etag() != null) {
            request.header("If-None-Match", cached.etag());
        }
        CompletableFuture<HttpResponse<byte[]>> sent;
        try {
            sent = http.sendAsync(request.build(), HttpResponse.BodyHandlers.ofByteArray());
        } catch (RuntimeException e) {
            log.debug("PCX service: " + e);
            return CompletableFuture.completedFuture(Optional.empty());
        }
        return sent.handle((response, error) -> {
            if (error != null) {
                log.debug("PCX service unreachable: " + unwrap(error));
                return Optional.<PluginInfo>empty();
            }
            if (response.statusCode() == 304 && cached != null) {
                return Optional.of(cached.info());
            }
            if (response.statusCode() != 200) {
                log.debug("PCX service answered HTTP " + response.statusCode() + " for the plugin record");
                return Optional.<PluginInfo>empty();
            }
            if (response.body().length > MAX_INFO_BYTES) {
                log.debug("PCX service: the plugin record is too large");
                return Optional.<PluginInfo>empty();
            }
            try {
                PluginInfo info = PluginInfo.parse(new String(response.body(), StandardCharsets.UTF_8));
                last.set(new Cached(info, response.headers().firstValue("ETag").orElse(null)));
                return Optional.of(info);
            } catch (RuntimeException e) {
                log.debug("PCX service: the plugin record cannot be read: " + e.getMessage());
                return Optional.<PluginInfo>empty();
            }
        });
    }

    /** The last record the service sent, if any. Any thread. */
    public Optional<PluginInfo> info() {
        Cached cached = last.get();
        return cached == null ? Optional.empty() : Optional.of(cached.info());
    }

    // ------------------------------------------------------------------ admin actions

    /**
     * Downloads the language file {@code code} and checks it against the SHA-256 the service
     * sends. Completes exceptionally with a {@link ServiceException} the admin can read.
     */
    public CompletableFuture<Translation> translation(String code) {
        String lower = code == null ? "" : code.toLowerCase(Locale.ROOT);
        if (!LANGUAGE_CODE.matcher(lower).matches()) {
            return CompletableFuture.failedFuture(new ServiceException(ServiceException.Kind.INVALID,
                    "'" + code + "' is not a language code"));
        }
        HttpRequest request = get("/v1/plugins/" + PLUGIN_ID + "/translations/" + lower, ADMIN_TIMEOUT).build();
        return send(request).thenApply(response -> {
            int status = response.statusCode();
            if (status == 404) {
                throw new CompletionException(new ServiceException(ServiceException.Kind.NOT_FOUND,
                        "there is no '" + lower + "' translation"));
            }
            if (status != 200) {
                throw new CompletionException(unexpected(status, response));
            }
            byte[] body = response.body();
            if (body.length > MAX_TRANSLATION_BYTES) {
                throw new CompletionException(new ServiceException(ServiceException.Kind.BAD_ANSWER,
                        "the file is larger than a translation can be"));
            }
            String expected = response.headers().firstValue("X-Pcx-Sha256").orElse("").trim()
                    .toLowerCase(Locale.ROOT);
            String actual = sha256(body);
            if (!actual.equals(expected)) {
                throw new CompletionException(new ServiceException(ServiceException.Kind.BAD_ANSWER,
                        "the file does not match its checksum; nothing was saved"));
            }
            return new Translation(lower, new String(body, StandardCharsets.UTF_8), actual,
                    response.headers().firstValue("X-Pcx-Plugin-Version").orElse(""));
        });
    }

    /**
     * Sends a report the admin has read and confirmed. Completes exceptionally with a
     * {@link ServiceException}; on {@code 429} it carries the seconds to wait. Never retried.
     */
    public CompletableFuture<Submitted> report(ErrorReport report) {
        HttpRequest request = HttpRequest.newBuilder(URI.create(baseUrl + "/v1/reports"))
                .timeout(ADMIN_TIMEOUT)
                .header("User-Agent", userAgent)
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(report.toJson(), StandardCharsets.UTF_8))
                .build();
        return send(request).thenApply(response -> {
            int status = response.statusCode();
            if (status == 429) {
                long wait = response.headers().firstValue("Retry-After").map(ServiceClient::seconds).orElse(60L);
                throw new CompletionException(new ServiceException(ServiceException.Kind.RATE_LIMITED,
                        "too many reports right now", wait));
            }
            if (status != 201 && status != 200) {
                throw new CompletionException(unexpected(status, response));
            }
            try {
                if (Json.parse(new String(response.body(), StandardCharsets.UTF_8)) instanceof Map<?, ?> answer
                        && answer.get("url") instanceof String url) {
                    return new Submitted(answer.get("id") instanceof String id ? id : "", url,
                            answer.get("expires") instanceof String expires ? expires : "");
                }
            } catch (IllegalArgumentException e) {
                // Falls through to the error below.
            }
            throw new CompletionException(new ServiceException(ServiceException.Kind.BAD_ANSWER,
                    "the service did not say where the report is"));
        });
    }

    /** Stops the HTTP client; calls still running end empty or with an error. Any thread. */
    @Override
    public void close() {
        http.shutdownNow();
    }

    /** The shared client. Visible for tests. */
    HttpClient client() {
        return http;
    }

    // ------------------------------------------------------------------ helpers

    private HttpRequest.Builder get(String path, Duration timeout) {
        return HttpRequest.newBuilder(URI.create(baseUrl + path))
                .timeout(timeout)
                .header("User-Agent", userAgent)
                .GET();
    }

    /** Sends an admin's request; a failure to connect becomes an UNREACHABLE ServiceException. */
    private CompletableFuture<HttpResponse<byte[]>> send(HttpRequest request) {
        try {
            return http.sendAsync(request, HttpResponse.BodyHandlers.ofByteArray())
                    .exceptionallyCompose(error -> CompletableFuture.failedFuture(
                            new ServiceException(ServiceException.Kind.UNREACHABLE,
                                    "the PCX service cannot be reached (" + unwrap(error) + ")")));
        } catch (RuntimeException e) {
            return CompletableFuture.failedFuture(new ServiceException(ServiceException.Kind.UNREACHABLE,
                    "the PCX service cannot be reached (" + e + ")"));
        }
    }

    private static ServiceException unexpected(int status, HttpResponse<byte[]> response) {
        String requestId = response.headers().firstValue("X-Request-Id").orElse("");
        return new ServiceException(status >= 500 ? ServiceException.Kind.UNREACHABLE : ServiceException.Kind.REFUSED,
                "the PCX service answered HTTP " + status + (requestId.isEmpty() ? "" : " (" + requestId + ")"));
    }

    private static long seconds(String text) {
        try {
            return Math.max(1, Long.parseLong(text.trim()));
        } catch (NumberFormatException e) {
            return 60;
        }
    }

    private static String unwrap(Throwable error) {
        Throwable cause = error;
        while (cause instanceof CompletionException && cause.getCause() != null) {
            cause = cause.getCause();
        }
        if (cause.getMessage() != null) {
            return cause.getMessage();
        }
        // A refused connection has no message; say it in words, so a console filter looking for
        // "Exception" does not mistake an offline service for a fault.
        return cause instanceof java.net.ConnectException ? "connection refused" : cause.getClass().getSimpleName();
    }

    /** Lowercase hex SHA-256 of {@code bytes}. */
    public static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("every JVM has SHA-256", e);
        }
    }
}
