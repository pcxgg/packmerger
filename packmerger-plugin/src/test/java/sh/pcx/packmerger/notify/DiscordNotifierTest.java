package sh.pcx.packmerger.notify;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import sh.pcx.packmerger.notify.DiscordNotifier.Event;
import sh.pcx.packmerger.notify.DiscordNotifier.Response;
import sh.pcx.packmerger.notify.DiscordNotifier.Settings;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class DiscordNotifierTest {

    private static final String URL = "https://discord.com/api/webhooks/123/s3cr3t-token";

    /** A clock the test moves by hand. */
    private static final class MutableClock extends Clock {
        Instant now = Instant.parse("2026-01-01T00:00:00Z");
        @Override public ZoneOffset getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(java.time.ZoneId zone) { return this; }
        @Override public Instant instant() { return now; }
        void advance(Duration d) { now = now.plus(d); }
    }

    private final MutableClock clock = new MutableClock();
    private final List<String> posted = new ArrayList<>();
    private final List<String> warnings = new ArrayList<>();
    private final AtomicReference<Response> reply = new AtomicReference<>(new Response(204, Duration.ZERO));

    private DiscordNotifier notifier(Settings settings) {
        DiscordNotifier n = new DiscordNotifier((url, json) -> {
            assertEquals(URL, url);
            posted.add(json);
            return reply.get();
        }, Runnable::run, clock, warnings::add);
        n.configure(settings);
        return n;
    }

    private static Settings settings(Duration perEvent, int perMinute, Map<Event, String> templates) {
        Map<Event, Boolean> events = new EnumMap<>(Event.class);
        for (Event e : Event.values()) events.put(e, true);
        return new Settings(true, URL, "PackMerger", events, templates, perEvent, perMinute);
    }

    private static String content(String json) {
        return JsonParser.parseString(json).getAsJsonObject().get("content").getAsString();
    }

    @Test
    void offByDefaultAndPerEventToggle() {
        DiscordNotifier n = notifier(Settings.OFF);
        assertFalse(n.notify(Event.ROLLBACK, Map.of()));
        Map<Event, Boolean> events = new EnumMap<>(Event.class);
        events.put(Event.ROLLBACK, true);
        n.configure(new Settings(true, URL, null, events, Map.of(), Duration.ZERO, 0));
        assertFalse(n.notify(Event.PUBLISH, Map.of()), "publish not switched on");
        assertTrue(n.notify(Event.ROLLBACK, Map.of("server", "lobby", "errors", "2", "warnings", "1")));
        assertEquals(1, posted.size());
        assertTrue(content(posted.get(0)).contains("**lobby**"));
        assertTrue(content(posted.get(0)).contains("2 errors, 1 warnings"));
        n.configure(new Settings(true, null, null, events, Map.of(), Duration.ZERO, 0));
        assertFalse(n.notify(Event.ROLLBACK, Map.of()), "no URL, nothing sent");
    }

    @Test
    void templatesAndBody() {
        DiscordNotifier n = notifier(settings(Duration.ZERO, 0,
                Map.of(Event.UPLOAD_FAILURE, "{server} failed: {error} {unknown}")));
        n.notify(Event.UPLOAD_FAILURE, Map.of("server", "hub", "error", "@everyone boom $1 \\"));
        JsonObject body = JsonParser.parseString(posted.get(0)).getAsJsonObject();
        assertEquals("hub failed: @everyone boom $1 \\", body.get("content").getAsString());
        assertEquals("PackMerger", body.get("username").getAsString());
        assertEquals(0, body.getAsJsonObject("allowed_mentions").getAsJsonArray("parse").size(),
                "mentions are never parsed");
        assertEquals(DiscordNotifier.MAX_CONTENT, DiscordNotifier.truncate("x".repeat(5000)).length());
    }

    @Test
    void perEventRateLimitCountsWhatWasDropped() {
        DiscordNotifier n = notifier(settings(Duration.ofMinutes(5), 0, Map.of()));
        assertTrue(n.notify(Event.UPLOAD_FAILURE, Map.of("error", "a")));
        assertFalse(n.notify(Event.UPLOAD_FAILURE, Map.of("error", "b")));
        assertFalse(n.notify(Event.UPLOAD_FAILURE, Map.of("error", "c")));
        assertTrue(n.notify(Event.ROLLBACK, Map.of()), "other events are limited separately");
        clock.advance(Duration.ofMinutes(5));
        assertTrue(n.notify(Event.UPLOAD_FAILURE, Map.of("error", "d")));
        String last = content(posted.get(posted.size() - 1));
        assertTrue(last.contains(" d"), last);
        assertTrue(last.contains("+2 earlier"), last);
    }

    @Test
    void globalCapPerMinute() {
        DiscordNotifier n = notifier(settings(Duration.ZERO, 2, Map.of()));
        assertTrue(n.notify(Event.PUBLISH, Map.of()));
        assertTrue(n.notify(Event.PUBLISH, Map.of()));
        assertFalse(n.notify(Event.PUBLISH, Map.of()));
        clock.advance(Duration.ofSeconds(61));
        assertTrue(n.notify(Event.PUBLISH, Map.of()));
    }

    @Test
    void discord429PausesSendingAndWarnsOnce() {
        DiscordNotifier n = notifier(settings(Duration.ZERO, 0, Map.of()));
        reply.set(new Response(429, Duration.ofSeconds(30)));
        assertTrue(n.notify(Event.PUBLISH, Map.of()));
        assertFalse(n.notify(Event.PUBLISH, Map.of()), "paused");
        clock.advance(Duration.ofSeconds(31));
        assertTrue(n.notify(Event.PUBLISH, Map.of()));
        assertEquals(1, warnings.size(), warnings.toString());
        reply.set(new Response(204, Duration.ZERO));
        clock.advance(Duration.ofSeconds(31));
        assertTrue(n.notify(Event.PUBLISH, Map.of()));
        reply.set(new Response(404, Duration.ZERO));
        n.notify(Event.PUBLISH, Map.of());
        assertEquals(2, warnings.size(), "a success re-arms the warning");
        for (String w : warnings) assertFalse(w.contains("s3cr3t"), w);
    }

    @Test
    void transportErrorsDoNotLeakTheToken() {
        DiscordNotifier n = new DiscordNotifier((url, json) -> {
            throw new IOException("connect to " + url + " failed");
        }, Runnable::run, clock, warnings::add);
        n.configure(settings(Duration.ZERO, 0, Map.of()));
        n.notify(Event.PUBLISH, Map.of());
        assertEquals(1, warnings.size());
        assertFalse(warnings.get(0).contains("s3cr3t"), warnings.get(0));
        assertEquals("https://discord.com/api/webhooks/123/…", DiscordNotifier.redactUrl(URL));
        assertEquals("https://example.com/hook?…", DiscordNotifier.redactUrl("https://example.com/hook?key=x"));
    }

    @Test
    void hostingStateSendsOnChangeAndRecovery() {
        DiscordNotifier n = notifier(settings(Duration.ZERO, 0, Map.of()));
        n.hostingState(null, Map.of("server", "s"));
        assertTrue(posted.isEmpty(), "healthy from the start: nothing to say");
        n.hostingState("Self-host verification failed: timeout", Map.of("server", "s"));
        n.hostingState("Self-host verification failed: timeout", Map.of("server", "s"));
        assertEquals(1, posted.size(), "same problem again is not repeated");
        assertTrue(content(posted.get(0)).contains("verification failed"));
        n.hostingState(null, Map.of("server", "s", "provider", "self-host"));
        assertEquals(2, posted.size());
        assertTrue(content(posted.get(1)).contains("healthy again (self-host)"));
    }

    @Test
    void retryAfterParsing() {
        assertEquals(Duration.ofMillis(1500), DiscordNotifier.retryAfter("1.5", null));
        assertEquals(Duration.ofMillis(2250), DiscordNotifier.retryAfter(null, "{\"retry_after\": 2.25, \"global\": false}"));
        assertEquals(Duration.ZERO, DiscordNotifier.retryAfter("soon", null));
        assertEquals(Duration.ZERO, DiscordNotifier.retryAfter(null, null));
    }

    @Test
    void httpTransportPostsJson() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        List<String> bodies = new CopyOnWriteArrayList<>();
        List<String> types = new CopyOnWriteArrayList<>();
        server.createContext("/api/webhooks/1/t", ex -> {
            bodies.add(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            types.add(ex.getRequestHeaders().getFirst("Content-Type"));
            ex.sendResponseHeaders(204, -1);
            ex.close();
        });
        server.start();
        try {
            String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/api/webhooks/1/t";
            DiscordNotifier n = DiscordNotifier.http(Runnable::run, warnings::add);
            Map<Event, Boolean> events = new EnumMap<>(Event.class);
            events.put(Event.PUBLISH, true);
            n.configure(new Settings(true, url, null, events, Map.of(), Duration.ZERO, 0));
            assertTrue(n.notify(Event.PUBLISH, Map.of("server", "x", "sha1", "abc", "provider", "s3")));
            assertEquals(1, bodies.size());
            assertEquals("application/json", types.get(0));
            assertTrue(content(bodies.get(0)).contains("`abc` through s3"), bodies.get(0));
            assertTrue(warnings.isEmpty(), warnings.toString());
        } finally {
            server.stop(0);
        }
    }
}
