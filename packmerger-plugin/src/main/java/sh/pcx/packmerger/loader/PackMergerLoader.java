package sh.pcx.packmerger.loader;

import org.bukkit.plugin.java.JavaPlugin;

import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Constructor;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.logging.Level;

/**
 * Bootstrap loader for PackMerger.
 *
 * <p>The shipped jar contains this class (plus the small generated
 * {@link RuntimeDependencies} manifest) and the main plugin code. The loader runs the
 * plugin code ({@code PackMergerBootstrap}) in an isolated {@link URLClassLoader} and
 * reflectively invokes its lifecycle methods.</p>
 *
 * <p>The runtime dependencies — the MinIO SDK and its OkHttp / Jackson / BouncyCastle
 * transitives, about 13 MB — are needed only by the S3 upload provider. They are
 * <em>not</em> fetched when the plugin loads: {@link #ensureRuntimeLibraries()}
 * downloads them from Maven Central into {@code plugins/PackMerger/libraries/} the
 * first time an S3 provider is actually used, verifies each against its SHA-256 and
 * adds them to the isolated classloader. A server without S3 configured never contacts
 * Maven Central, and a server that cannot reach it still loads the plugin; only the
 * S3 provider is then unavailable.</p>
 *
 * <p>Jars are cached per-plugin: downloads happen once, then subsequent starts reuse
 * {@code plugins/PackMerger/libraries/} after verifying the cached file's
 * checksum still matches.</p>
 *
 * <p>On Spigot, which has no Adventure, the loader also adds the Adventure jars bundled in
 * the plugin jar ({@code META-INF/packmerger/spigot-libs/}, extracted to
 * {@code plugins/PackMerger/libraries/spigot/} and checked against their SHA-256) and loads
 * {@code net.kyori} from them. On Paper and Folia it never does: Adventure is the server's
 * own there, so no second copy can leak into native Paper calls.</p>
 */
public class PackMergerLoader extends JavaPlugin {

    /** Fully qualified name of the real plugin entry class, loaded via the isolated classloader. */
    private static final String BOOTSTRAP_CLASS = "sh.pcx.packmerger.PackMergerBootstrap";

    /** Maven repositories tried in order until a download succeeds. */
    private static final String[] MAVEN_REPOS = {
            "https://repo1.maven.org/maven2",
            "https://repo.maven.apache.org/maven2"
    };

    private static final int CONNECT_TIMEOUT_MS = 15_000;
    private static final int READ_TIMEOUT_MS = 60_000;

    /** The resolved Bootstrap instance, held as Object since it lives in a different classloader. */
    private Object bootstrap;

    /** Classloader holding the plugin jar and, once loaded, the downloaded dependency jars. */
    private IsolatedURLClassLoader isolatedClassLoader;

    /** Whether {@link #ensureRuntimeLibraries()} has added the dependency jars. */
    private boolean runtimeLibrariesLoaded;

    /** Present on Paper (1.20+) and Folia, absent on Spigot: same check as the platform layer. */
    static final String PAPER_MARKER = "io.papermc.paper.threadedregions.scheduler.AsyncScheduler";

    /** Where the Spigot-only Adventure jars sit inside the plugin jar, with their index. */
    static final String SPIGOT_LIBS = "META-INF/packmerger/spigot-libs/";

    @Override
    public void onLoad() {
        try {
            loadBootstrap();
            if (bootstrap != null) {
                bootstrap.getClass()
                        .getMethod("onLoad", JavaPlugin.class)
                        .invoke(bootstrap, this);
            }
        } catch (Exception e) {
            getLogger().log(Level.SEVERE, "Failed to load PackMerger", e);
            throw new RuntimeException("Failed to load PackMerger", e);
        }
    }

    @Override
    public void onEnable() {
        if (bootstrap == null) {
            getLogger().severe("Bootstrap not initialized; disabling PackMerger.");
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        try {
            bootstrap.getClass()
                    .getMethod("onEnable", JavaPlugin.class)
                    .invoke(bootstrap, this);
        } catch (Exception e) {
            getLogger().log(Level.SEVERE, "Failed to enable PackMerger", e);
            getServer().getPluginManager().disablePlugin(this);
        }
    }

    @Override
    public void onDisable() {
        if (bootstrap != null) {
            try {
                bootstrap.getClass()
                        .getMethod("onDisable", JavaPlugin.class)
                        .invoke(bootstrap, this);
            } catch (Exception e) {
                getLogger().log(Level.SEVERE, "Error during PackMerger shutdown", e);
            }
        }
        if (isolatedClassLoader != null) {
            try {
                isolatedClassLoader.close();
            } catch (IOException e) {
                getLogger().log(Level.WARNING, "Failed to close isolated classloader", e);
            }
        }
    }

    /**
     * Constructs the bootstrap inside an isolated classloader that holds only the
     * plugin jar. No network access: the dependency jars are added on demand by
     * {@link #ensureRuntimeLibraries()}.
     */
    private void loadBootstrap() throws Exception {
        // The plugin jar itself, so the bootstrap class + its package siblings are
        // loaded through the same isolated classloader the dependencies join later.
        URL pluginJar = getClass().getProtectionDomain().getCodeSource().getLocation();

        isolatedClassLoader = new IsolatedURLClassLoader(
                new URL[] { pluginJar },
                getClass().getClassLoader());

        if (!isPaper(getClass().getClassLoader())) {
            // Spigot: PackMerger brings its own Adventure, isolated from other plugins.
            isolatedClassLoader.addJars(extractSpigotLibraries());
            isolatedClassLoader.bundledAdventure = true;
        }

        Class<?> bootstrapClass = isolatedClassLoader.loadClass(BOOTSTRAP_CLASS);
        Constructor<?> constructor = bootstrapClass.getConstructor();
        bootstrap = constructor.newInstance();
    }

    /**
     * Makes the runtime dependencies (the S3 SDK) available to the plugin code:
     * downloads the missing jars, verifies all of them and adds them to the isolated
     * classloader. Idempotent and thread-safe.
     *
     * <p>This can block on the network for a long time. Call it off the main thread.
     * If a jar cannot be downloaded or verified nothing is added, the jars fetched so
     * far stay cached, and a later call tries again.</p>
     *
     * @throws IOException naming the artifact that could not be resolved, and why
     */
    public synchronized void ensureRuntimeLibraries() throws IOException {
        if (runtimeLibrariesLoaded) return;
        if (isolatedClassLoader == null) throw new IOException("PackMerger is not loaded");

        Path librariesDir = getDataFolder().toPath().resolve("libraries");
        Files.createDirectories(librariesDir);
        getLogger().info("Resolving S3 runtime libraries (" + RuntimeDependencies.DEPENDENCIES.length
                + " artifacts) in " + librariesDir + "…");

        List<URL> jarUrls = new ArrayList<>();
        for (String[] dep : RuntimeDependencies.DEPENDENCIES) {
            Path jarPath = resolveDependency(librariesDir, dep[0], dep[1], dep[2], dep[3]);
            jarUrls.add(jarPath.toUri().toURL());
        }
        isolatedClassLoader.addJars(jarUrls);
        runtimeLibrariesLoaded = true;
    }

    /** @return {@code true} on Paper and Folia, {@code false} on Spigot */
    static boolean isPaper(ClassLoader serverSide) {
        try {
            Class.forName(PAPER_MARKER, false, serverSide);
            return true;
        } catch (ClassNotFoundException | LinkageError e) {
            return false;
        }
    }

    /**
     * Copies the bundled Adventure jars to {@code libraries/spigot/} (unless an identical
     * copy is there) and verifies each against the SHA-256 in the bundled index.
     */
    private List<URL> extractSpigotLibraries() throws IOException {
        Path dir = getDataFolder().toPath().resolve("libraries").resolve("spigot");
        Files.createDirectories(dir);
        List<String[]> entries = new ArrayList<>();
        try (InputStream index = getResource(SPIGOT_LIBS + "index.txt")) {
            if (index == null) throw new IOException("the plugin jar has no " + SPIGOT_LIBS + "index.txt");
            entries.addAll(parseIndex(new String(index.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8)));
        }
        List<URL> urls = new ArrayList<>();
        for (String[] entry : entries) {
            Path target = dir.resolve(entry[0]);
            if (!Files.isRegularFile(target) || !verifyChecksum(target, entry[1])) {
                try (InputStream in = getResource(SPIGOT_LIBS + entry[0])) {
                    if (in == null) throw new IOException("the plugin jar has no " + SPIGOT_LIBS + entry[0]);
                    Files.copy(in, target, StandardCopyOption.REPLACE_EXISTING);
                }
                if (!verifyChecksum(target, entry[1])) {
                    throw new IOException("checksum mismatch for the bundled " + entry[0]);
                }
            }
            urls.add(target.toUri().toURL());
        }
        getLogger().info("Spigot detected: using PackMerger's bundled Adventure (" + urls.size() + " jars)");
        return urls;
    }

    /**
     * Parses the bundled index: one {@code <file name> <base64 SHA-256>} per line.
     * A file name with a path separator or {@code ..} is rejected.
     */
    static List<String[]> parseIndex(String text) throws IOException {
        List<String[]> out = new ArrayList<>();
        for (String line : text.split("\\R")) {
            line = line.trim();
            if (line.isEmpty()) continue;
            String[] parts = line.split(" ");
            if (parts.length != 2 || !parts[0].endsWith(".jar") || parts[0].contains("/")
                    || parts[0].contains("\\") || parts[0].contains("..")) {
                throw new IOException("malformed spigot-libs index line: " + line);
            }
            out.add(parts);
        }
        return out;
    }

    /** @return {@code true} once the runtime dependencies are on the plugin's classpath */
    public synchronized boolean runtimeLibrariesLoaded() {
        return runtimeLibrariesLoaded;
    }

    /**
     * Downloads (or reuses a cached copy of) one dependency jar, verifying
     * SHA-256. Tries each Maven mirror in order; failures fall through.
     */
    private Path resolveDependency(Path librariesDir, String groupId, String artifactId,
                                   String version, String expectedSha256) throws IOException {
        String fileName = artifactId + "-" + version + ".jar";
        Path target = librariesDir.resolve(fileName);

        if (Files.exists(target)) {
            if (verifyChecksum(target, expectedSha256)) {
                return target;
            }
            getLogger().warning("Checksum mismatch for cached " + fileName + "; re-downloading");
            Files.delete(target);
        }

        String mavenPath = groupId.replace('.', '/') + "/" + artifactId + "/" + version + "/" + fileName;
        Exception lastException = null;
        for (String repo : MAVEN_REPOS) {
            String url = repo + "/" + mavenPath;
            try {
                getLogger().info("Downloading " + fileName + "…");
                Files.deleteIfExists(target);
                downloadFile(url, target);
                if (verifyChecksum(target, expectedSha256)) {
                    return target;
                }
                getLogger().warning("Checksum verification failed for " + fileName + " from " + repo);
                Files.deleteIfExists(target);
            } catch (Exception e) {
                lastException = e;
                getLogger().fine("Failed to download from " + repo + ": " + e.getMessage());
            }
        }
        throw new IOException("could not download " + fileName + " from Maven Central ("
                + (lastException == null ? "checksum mismatch"
                : lastException.getClass().getSimpleName() + ": " + lastException.getMessage()) + ")", lastException);
    }

    private void downloadFile(String urlString, Path target) throws IOException {
        HttpURLConnection conn = (HttpURLConnection) URI.create(urlString).toURL().openConnection();
        conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
        conn.setReadTimeout(READ_TIMEOUT_MS);
        conn.setRequestProperty("User-Agent", "PackMerger-Loader/1.0");
        try {
            conn.connect();
            if (conn.getResponseCode() != HttpURLConnection.HTTP_OK) {
                throw new IOException("HTTP " + conn.getResponseCode() + " " + conn.getResponseMessage());
            }
            try (InputStream in = conn.getInputStream()) {
                Files.copy(in, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            conn.disconnect();
        }
    }

    /** Base64-encoded SHA-256 match — same format the build-time generator writes. */
    private boolean verifyChecksum(Path path, String expectedBase64) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(Files.readAllBytes(path));
            return Base64.getEncoder().encodeToString(hash).equals(expectedBase64);
        } catch (Exception e) {
            getLogger().log(Level.WARNING, "Failed to verify checksum for " + path.getFileName(), e);
            return false;
        }
    }

    /**
     * Public API types: always loaded by the server's plugin classloader (the parent),
     * never by the isolated one. Other plugins compile against these and resolve them
     * through PackMerger's plugin classloader; if the bootstrap used its own isolated
     * copies, {@code bootstrap instanceof PackMergerApi} would be false for them and the
     * events PackMerger fires would have a different {@code HandlerList} than the one
     * their listeners registered with, so they would never be delivered. Every type that
     * appears in an API signature must be listed here too.
     */
    static final String[] SHARED_API_PREFIXES = {
            "sh.pcx.packmerger.api.",
            "sh.pcx.packmerger.merge.MergeProvenance",          // + nested $FileRecord, $Builder
            "sh.pcx.packmerger.merge.PackValidator$ValidationResult"
    };

    /**
     * @return {@code true} if {@code className} is loaded from the isolated classpath
     *         (dependencies and PackMerger internals), {@code false} if it is delegated to
     *         the server's plugin classloader (the loader itself, the public API, Bukkit,
     *         the JDK and other plugins)
     */
    static boolean loadsFromIsolated(String className) {
        return loadsFromIsolated(className, false);
    }

    /**
     * @param bundledAdventure {@code true} on Spigot, where {@code net.kyori} comes from
     *                         PackMerger's own bundled jars; on Paper it is the server's
     */
    static boolean loadsFromIsolated(String className, boolean bundledAdventure) {
        if (bundledAdventure && className.startsWith("net.kyori.")) return true;
        // Loader classes stay in the parent classloader — they're the entry point.
        if (className.startsWith("sh.pcx.packmerger.loader.")) return false;
        for (String prefix : SHARED_API_PREFIXES) {
            if (className.startsWith(prefix)) return false;
        }
        for (String prefix : IsolatedURLClassLoader.SELF_LOAD_PREFIXES) {
            if (className.startsWith(prefix)) return true;
        }
        return false;
    }

    /**
     * @return PackMerger's API, for plugins that look PackMerger up by name. The usual way
     *         is {@code Bukkit.getServicesManager().load(PackMergerApi.class)} or
     *         {@link sh.pcx.packmerger.api.PackMergerApi#get()}.
     * @throws IllegalStateException if PackMerger failed to load
     */
    public sh.pcx.packmerger.api.PackMergerApi getApi() {
        if (bootstrap instanceof sh.pcx.packmerger.api.PackMergerApi api) return api;
        throw new IllegalStateException("PackMerger is not loaded");
    }

    /**
     * Loads plugin + dependency classes from the isolated classpath before
     * falling back to the parent classloader. Without this, the server's
     * classloader intercepts plugin classes before the isolated jar's
     * versions can be used, and dependency classes leak between plugins.
     */
    private static class IsolatedURLClassLoader extends URLClassLoader {

        /**
         * Prefixes of classes that should be loaded from the isolated jars
         * first. Everything else (Bukkit API, JDK, other plugins) falls
         * through to the parent classloader.
         */
        static final String[] SELF_LOAD_PREFIXES = {
                "io.minio.",
                "okhttp3.",
                "okio.",
                "kotlin.",
                "org.bouncycastle.",
                "com.fasterxml.jackson.",
                "com.google.common.",      // guava used by MinIO
                "com.carrotsearch.",
                "org.xerial.snappy.",
                "sh.pcx.packmerger."       // plugin classes (except loader)
        };

        /** Set on Spigot once the bundled Adventure jars are added. */
        volatile boolean bundledAdventure;

        IsolatedURLClassLoader(URL[] urls, ClassLoader parent) {
            super(urls, parent);
        }

        /** Adds dependency jars after construction (the on-demand runtime libraries). */
        void addJars(List<URL> jars) {
            for (URL jar : jars) addURL(jar);
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            synchronized (getClassLoadingLock(name)) {
                Class<?> c = findLoadedClass(name);
                if (c != null) {
                    if (resolve) resolveClass(c);
                    return c;
                }
                if (shouldLoadFromSelf(name)) {
                    try {
                        c = findClass(name);
                        if (resolve) resolveClass(c);
                        return c;
                    } catch (ClassNotFoundException ignored) {
                        // fall through
                    }
                }
                return super.loadClass(name, resolve);
            }
        }

        private boolean shouldLoadFromSelf(String name) {
            return loadsFromIsolated(name, bundledAdventure);
        }
    }
}
