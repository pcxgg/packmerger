package sh.pcx.packmerger.testkit;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordedFrame;
import jdk.jfr.consumer.RecordingStream;

/**
 * Test kit: finds blocking calls made on the server thread while a piece of a test runs. Uses Java
 * Flight Recorder in the test JVM (JDK 25): file reads and writes, socket reads and writes, and
 * traced calls of the methods that block on a database, the network or another thread
 * ({@link #TRACED}). Only calls on the thread that runs the flow count, which in a MockBukkit test
 * is the server's main thread, and only those the plugin's own code asked for (one of its classes
 * is on the stack): class loading, the system's random source, MockBukkit's own waiting and the
 * test's console output are left out.
 *
 * <pre>
 *   List&lt;ServerThreadGuard.Call&gt; calls = ServerThreadGuard.during(() -&gt; server.addPlayer());
 * </pre>
 */
public final class ServerThreadGuard {

    /**
     * Methods that block (JFR method tracing filter): a JDBC connection from the pool or the
     * driver manager, an HTTP request, and parking the thread (waiting on a future, a lock, a
     * queue).
     */
    public static final String TRACED = String.join(";",
            "com.zaxxer.hikari.HikariDataSource::getConnection",
            "java.sql.DriverManager::getConnection",
            "jdk.internal.net.http.HttpClientFacade::send",
            "sun.net.www.protocol.http.HttpURLConnection::connect",
            "sun.net.www.protocol.http.HttpURLConnection::getInputStream",
            "java.util.concurrent.locks.LockSupport::park",
            "java.util.concurrent.locks.LockSupport::parkNanos",
            "java.util.concurrent.locks.LockSupport::parkUntil");

    private static final Set<String> IO_EVENTS = Set.of("jdk.FileRead", "jdk.FileWrite", "jdk.FileForce",
            "jdk.SocketRead", "jdk.SocketWrite");

    /** The I/O classes themselves; the first frame below them is the code that asked. */
    private static final List<String> IO_FRAMES = List.of("java.io.", "java.nio.", "sun.nio.", "jdk.internal.event.",
            "jdk.internal.misc.", "jdk.internal.io.", "java.net.", "sun.net.", "java.lang.invoke.");

    /**
     * Code whose I/O is harmless: loading classes and resources from the classpath, the system's
     * random source (random UUIDs), the recorder itself, and the test runner's own output.
     */
    private static final List<String> IGNORED_CALLERS = List.of("java.util.zip.", "java.util.jar.", "sun.security.",
            "jdk.internal.loader.", "java.lang.ClassLoader", "java.lang.Class.", "jdk.internal.jimage.", "jdk.jfr.",
            "org.gradle.", "worker.org.gradle.", "org.junit.");

    /** One blocking call: what kind, on what (a file, a method), and where it came from. */
    public record Call(String kind, String what, List<String> stack) {

        @Override
        public String toString() {
            return kind + " " + what + "\n        at " + String.join("\n        at ", stack);
        }
    }

    /** A piece of a test that may throw. */
    @FunctionalInterface
    public interface Flow {
        void run() throws Exception;
    }

    /** The plugin's package, {@code sh.pcx.<id>.}, taken from this class's. */
    private static final String PLUGIN_PACKAGE = ServerThreadGuard.class.getPackageName()
            .replaceFirst("^(sh\\.pcx\\.[^.]+\\.).*$", "$1");

    private ServerThreadGuard() {
    }

    /** The plugin's own classes, not the test kit's or a test's. */
    static boolean isPluginCode(String className) {
        String simple = className.substring(className.lastIndexOf('.') + 1);
        return className.startsWith(PLUGIN_PACKAGE)
                && !className.startsWith(ServerThreadGuard.class.getPackageName() + ".")
                && !simple.matches(".*Test(\\$.*)?|.*TestSupport(\\$.*)?");
    }

    /** Runs {@code flow} on this thread and returns the blocking calls it made on it. */
    public static List<Call> during(Flow flow) throws Exception {
        long thread = Thread.currentThread().threadId();
        List<Call> calls = new CopyOnWriteArrayList<>();
        try (RecordingStream stream = new RecordingStream()) {
            for (String event : IO_EVENTS) {
                stream.enable(event).withThreshold(Duration.ZERO).withStackTrace();
            }
            stream.enable("jdk.MethodTrace").with("filter", TRACED).withStackTrace();
            stream.onEvent(event -> {
                if (event.getThread() != null && event.getThread().getJavaThreadId() == thread) {
                    Call call = call(event);
                    if (call != null) {
                        calls.add(call);
                    }
                }
            });
            stream.startAsync();
            try {
                flow.run();
            } finally {
                // Delivers every event recorded so far before it returns.
                stream.stop();
            }
        }
        return List.copyOf(calls);
    }

    private static Call call(RecordedEvent event) {
        String type = event.getEventType().getName();
        List<String> stack = new ArrayList<>();
        boolean callerFound = type.equals("jdk.MethodTrace");
        boolean pluginCode = false;
        if (event.getStackTrace() != null) {
            for (RecordedFrame frame : event.getStackTrace().getFrames()) {
                String where = frame.getMethod().getType().getName() + "." + frame.getMethod().getName();
                if (!callerFound && IO_FRAMES.stream().noneMatch(where::startsWith)) {
                    callerFound = true;
                    if (IGNORED_CALLERS.stream().anyMatch(where::startsWith)) {
                        return null;
                    }
                }
                pluginCode |= isPluginCode(frame.getMethod().getType().getName());
                if (stack.size() < 12) {
                    stack.add(where + ":" + frame.getLineNumber());
                }
            }
        }
        if (!pluginCode) {
            // The test harness's own waiting and I/O (MockBukkit runs a login's async part on
            // another thread and waits for it), with none of the plugin's code asking for it.
            return null;
        }
        if (type.equals("jdk.MethodTrace")) {
            String method = event.getValue("method.type.name") + "::" + event.getValue("method.name");
            return new Call("blocking call", method.replace('/', '.'), stack);
        }
        if (type.startsWith("jdk.File")) {
            String path = event.hasField("path") ? event.getString("path") : null;
            if (path == null || path.isEmpty()) {
                // stdout and stderr: the console.
                return null;
            }
            return new Call(type.substring(4), path, stack);
        }
        String host = event.hasField("host") ? event.getString("host") : "";
        String port = event.hasField("port") ? String.valueOf(event.getValue("port")) : "";
        return new Call(type.substring(4), host + ":" + port, stack);
    }
}
