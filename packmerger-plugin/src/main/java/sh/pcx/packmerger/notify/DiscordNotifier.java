package sh.pcx.packmerger.notify;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.EnumMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Executor;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Posts operator notices to a Discord webhook ({@code notifications.discord}): rollbacks,
 * upload failures, hosting problems (and their recovery) and, optionally, every publish.
 *
 * <p>Callable from any thread. Nothing is sent from the caller's thread: each message is
 * rendered from its template, rate-limited, then posted on {@code executor}. Two limits
 * apply: the same event at most once per {@code per-event-seconds} (later ones are counted
 * and the count is added to the next message of that event), and at most
 * {@code max-per-minute} messages overall. A Discord 429 pauses sending for its
 * {@code retry_after}; messages in that pause are dropped and counted the same way.
 * Mentions are disabled ({@code allowed_mentions}), so an error text cannot ping anyone.</p>
 */
public final class DiscordNotifier {

    /** What happened. */
    public enum Event {
        ROLLBACK("rollback", "rollback"),
        UPLOAD_FAILURE("upload-failure", "upload-failure"),
        HOSTING_PROBLEM("hosting-health", "hosting-problem"),
        HOSTING_RECOVERED("hosting-health", "hosting-recovered"),
        PUBLISH("publish", "publish");

        private final String toggle;
        private final String template;

        Event(String toggle, String template) {
            this.toggle = toggle;
            this.template = template;
        }

        /** @return the {@code events.<key>} that switches this event on */
        public String toggleKey() { return toggle; }

        /** @return the {@code templates.<key>} that renders this event */
        public String templateKey() { return template; }
    }

    /** Default templates; placeholders are written {@code {name}}. */
    public static final Map<Event, String> DEFAULT_TEMPLATES = Map.of(
            Event.ROLLBACK, ":warning: **{server}**: the merged pack failed validation ({errors} errors, "
                    + "{warnings} warnings); the previous pack stays live.",
            Event.UPLOAD_FAILURE, ":x: **{server}**: pack upload failed; players keep the previous pack. {error}",
            Event.HOSTING_PROBLEM, ":warning: **{server}**: {detail}",
            Event.HOSTING_RECOVERED, ":white_check_mark: **{server}**: pack hosting is healthy again ({provider}).",
            Event.PUBLISH, ":package: **{server}**: published pack `{sha1}` through {provider}.");

    /**
     * Resolved {@code notifications.discord} settings.
     *
     * @param enabled          master switch
     * @param webhookUrl       the resolved webhook URL ({@code null} = not configured)
     * @param username         name the message is posted as ({@code null} = the webhook's)
     * @param events           which events are on
     * @param templates        template per event
     * @param perEvent         minimum time between two messages of one event
     * @param maxPerMinute     cap on messages across all events per rolling minute
     */
    public record Settings(boolean enabled, String webhookUrl, String username, Map<Event, Boolean> events,
                           Map<Event, String> templates, Duration perEvent, int maxPerMinute) {

        public static final Settings OFF = new Settings(false, null, null, Map.of(), Map.of(), Duration.ZERO, 0);

        public Settings {
            events = events == null ? Map.of() : Map.copyOf(events);
            templates = templates == null ? Map.of() : Map.copyOf(templates);
            if (perEvent == null || perEvent.isNegative()) perEvent = Duration.ZERO;
        }

        /** @return whether {@code event} would be sent (before rate limits) */
        public boolean wants(Event event) {
            return enabled && webhookUrl != null && events.getOrDefault(event, false);
        }

        String template(Event event) {
            String t = templates.get(event);
            return t == null || t.isBlank() ? DEFAULT_TEMPLATES.get(event) : t;
        }
    }

    /** Sends one JSON body; returns the HTTP status and, for a 429, how long to wait. */
    public interface Transport {
        Response post(String url, String json) throws IOException, InterruptedException;
    }

    /** A webhook response: status code and the 429 back-off ({@link Duration#ZERO} if none). */
    public record Response(int status, Duration retryAfter) {}

    /** The longest message Discord accepts. */
    static final int MAX_CONTENT = 2000;

    private static final Pattern PLACEHOLDER = Pattern.compile("\\{([a-z0-9_-]+)}");
    private static final Pattern RETRY_AFTER = Pattern.compile("\"retry_after\"\\s*:\\s*([0-9.]+)");

    private final Transport transport;
    private final Executor executor;
    private final Clock clock;
    private final Consumer<String> warn;

    private volatile Settings settings = Settings.OFF;

    private final Map<Event, Instant> lastSent = new EnumMap<>(Event.class);
    private final Map<Event, Integer> suppressed = new EnumMap<>(Event.class);
    private final Deque<Instant> recent = new ArrayDeque<>();
    private Instant pausedUntil = Instant.MIN;
    private boolean warnedFailure;

    /** Hosting problem last reported ({@code null} = healthy or never checked). */
    private String hostingProblem;

    public DiscordNotifier(Transport transport, Executor executor, Clock clock, Consumer<String> warn) {
        this.transport = transport;
        this.executor = executor;
        this.clock = clock;
        this.warn = warn;
    }

    /** A notifier that posts with the JDK HTTP client on {@code executor}. */
    public static DiscordNotifier http(Executor executor, Consumer<String> warn) {
        return new DiscordNotifier(httpTransport(), executor, Clock.systemUTC(), warn);
    }

    /** Applies new settings (enable, reload). Rate-limit history is kept. */
    public void configure(Settings settings) {
        this.settings = settings == null ? Settings.OFF : settings;
    }

    /** @return the current settings */
    public Settings settings() { return settings; }

    /**
     * Queues {@code event} if it is on and not rate-limited.
     *
     * @param values placeholder values ({@code {server}}, {@code {error}}, ...)
     * @return {@code true} if a message was queued
     */
    public boolean notify(Event event, Map<String, String> values) {
        Settings s = settings;
        if (!s.wants(event)) return false;
        String content;
        synchronized (this) {
            Instant now = clock.instant();
            Instant last = lastSent.get(event);
            boolean tooSoon = last != null && now.isBefore(last.plus(s.perEvent()));
            while (!recent.isEmpty() && !recent.peekFirst().isAfter(now.minus(Duration.ofMinutes(1)))) {
                recent.pollFirst();
            }
            boolean overCap = s.maxPerMinute() > 0 && recent.size() >= s.maxPerMinute();
            if (tooSoon || overCap || now.isBefore(pausedUntil)) {
                suppressed.merge(event, 1, Integer::sum);
                return false;
            }
            lastSent.put(event, now);
            recent.addLast(now);
            int dropped = suppressed.getOrDefault(event, 0);
            suppressed.remove(event);
            content = render(s.template(event), values);
            if (dropped > 0) content += " (+" + dropped + " earlier, not sent: rate limit)";
        }
        String json = body(truncate(content), s.username());
        String url = s.webhookUrl();
        executor.execute(() -> post(url, json));
        return true;
    }

    /**
     * Reports the current hosting state; sends {@link Event#HOSTING_PROBLEM} when a problem
     * appears or changes and {@link Event#HOSTING_RECOVERED} once it clears.
     *
     * @param problem the problem text, or {@code null} when hosting is healthy
     * @param values  placeholders ({@code {detail}} is set to {@code problem})
     */
    public void hostingState(String problem, Map<String, String> values) {
        Event event;
        synchronized (this) {
            if (java.util.Objects.equals(problem, hostingProblem)) return;
            boolean recovered = problem == null;
            hostingProblem = problem;
            event = recovered ? Event.HOSTING_RECOVERED : Event.HOSTING_PROBLEM;
        }
        Map<String, String> all = new java.util.HashMap<>(values);
        all.put("detail", problem == null ? "" : problem);
        notify(event, all);
    }

    private void post(String url, String json) {
        try {
            Response r = transport.post(url, json);
            if (r.status() == 429) {
                Duration wait = r.retryAfter().isZero() ? Duration.ofSeconds(5) : r.retryAfter();
                synchronized (this) {
                    pausedUntil = clock.instant().plus(wait);
                }
                warnOnce("Discord webhook is rate-limited; pausing notifications for " + wait.toSeconds() + "s");
                return;
            }
            if (r.status() < 200 || r.status() >= 300) {
                warnOnce("Discord webhook answered HTTP " + r.status()
                        + " (check notifications.discord.webhook-url)");
                return;
            }
            synchronized (this) {
                warnedFailure = false;
            }
        } catch (IOException e) {
            warnOnce("Discord webhook post failed: " + e.getClass().getSimpleName()
                    + (e.getMessage() == null ? "" : " " + redact(e.getMessage(), url)));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** Logs the first failure of a run of failures; a success re-arms it. */
    private void warnOnce(String message) {
        synchronized (this) {
            if (warnedFailure) return;
            warnedFailure = true;
        }
        warn.accept(message);
    }

    /** Keeps the webhook token out of logs. */
    private static String redact(String message, String url) {
        return url == null ? message : message.replace(url, redactUrl(url));
    }

    /** @return {@code url} without the webhook token (the path after {@code /webhooks/<id>/}) */
    public static String redactUrl(String url) {
        if (url == null) return null;
        int i = url.indexOf("/webhooks/");
        if (i < 0) {
            int q = url.indexOf('?');
            return q < 0 ? url : url.substring(0, q) + "?…";
        }
        int idEnd = url.indexOf('/', i + "/webhooks/".length());
        return idEnd < 0 ? url : url.substring(0, idEnd) + "/…";
    }

    /** Replaces {@code {name}} with {@code values.get(name)}; unknown names become empty. */
    static String render(String template, Map<String, String> values) {
        Matcher m = PLACEHOLDER.matcher(template);
        StringBuilder out = new StringBuilder();
        while (m.find()) {
            String v = values.get(m.group(1).toLowerCase(Locale.ROOT));
            m.appendReplacement(out, Matcher.quoteReplacement(v == null ? "" : v));
        }
        m.appendTail(out);
        return out.toString().trim();
    }

    static String truncate(String content) {
        if (content.length() <= MAX_CONTENT) return content;
        return content.substring(0, MAX_CONTENT - 1) + "…";
    }

    /** The webhook body: content, optional username, and no mentions parsed. */
    static String body(String content, String username) {
        JsonObject o = new JsonObject();
        o.addProperty("content", content);
        if (username != null && !username.isBlank()) o.addProperty("username", username);
        JsonObject mentions = new JsonObject();
        mentions.add("parse", new JsonArray());
        o.add("allowed_mentions", mentions);
        return o.toString();
    }

    /** Parses Discord's 429 back-off: the {@code Retry-After} header (seconds) or the body's {@code retry_after}. */
    static Duration retryAfter(String header, String body) {
        String raw = header;
        if (raw == null && body != null) {
            Matcher m = RETRY_AFTER.matcher(body);
            if (m.find()) raw = m.group(1);
        }
        if (raw == null) return Duration.ZERO;
        try {
            double seconds = Double.parseDouble(raw.trim());
            if (seconds <= 0 || Double.isNaN(seconds)) return Duration.ZERO;
            return Duration.ofMillis((long) Math.ceil(Math.min(seconds, 3600) * 1000));
        } catch (NumberFormatException e) {
            return Duration.ZERO;
        }
    }

    private static Transport httpTransport() {
        HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
        return (url, json) -> {
            HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofSeconds(15))
                    .header("Content-Type", "application/json")
                    .header("User-Agent", "PackMerger")
                    .POST(HttpRequest.BodyPublishers.ofString(json, StandardCharsets.UTF_8))
                    .build();
            HttpResponse<String> resp = client.send(req, HttpResponse.BodyHandlers.ofString());
            Duration wait = resp.statusCode() == 429
                    ? retryAfter(resp.headers().firstValue("Retry-After").orElse(null), resp.body())
                    : Duration.ZERO;
            return new Response(resp.statusCode(), wait);
        };
    }
}
