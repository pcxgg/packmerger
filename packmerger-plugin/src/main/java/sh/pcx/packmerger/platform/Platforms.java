package sh.pcx.packmerger.platform;

import org.bukkit.plugin.java.JavaPlugin;
import sh.pcx.packmerger.platform.spigot.SpigotPlatform;

/** Picks the {@link Platform} for the running server by class detection. */
public final class Platforms {

    /** Paper (1.20+) and Folia have the region-aware schedulers; Spigot does not. */
    static final String PAPER_MARKER = "io.papermc.paper.threadedregions.scheduler.AsyncScheduler";
    /** Only Folia has the region-ised server internals. */
    static final String FOLIA_MARKER = "io.papermc.paper.threadedregions.RegionizedServer";
    /** Native Adventure (Paper) makes every CommandSender an Audience. */
    static final String ADVENTURE_MARKER = "net.kyori.adventure.audience.Audience";

    private static final String PAPER_PLATFORM = "sh.pcx.packmerger.platform.paper.PaperPlatform";

    private Platforms() {}

    /** The server families PackMerger supports. */
    public enum Kind { PAPER, FOLIA, SPIGOT }

    /**
     * @param classes looks a class name up the way the server's plugin classloader would
     * @return which platform layer the server needs
     */
    public static Kind detect(ClassPresence classes) {
        if (classes.has(PAPER_MARKER) && classes.has(ADVENTURE_MARKER)) {
            return classes.has(FOLIA_MARKER) ? Kind.FOLIA : Kind.PAPER;
        }
        return Kind.SPIGOT;
    }

    /** Creates the platform layer for the running server. */
    public static Platform create(JavaPlugin plugin) {
        ClassLoader serverSide = plugin.getClass().getClassLoader();
        Kind kind = detect(name -> {
            try {
                Class.forName(name, false, serverSide);
                return true;
            } catch (ClassNotFoundException | LinkageError | RuntimeException e) {
                // A class loader that cannot look the class up at all (MockBukkit's throws a
                // NullPointerException for a class it has no jar for) does not have it either.
                return false;
            }
        });
        if (kind == Kind.SPIGOT) return new SpigotPlatform(plugin);
        try {
            // Loaded by name: the Paper layer is compiled separately, against the Paper API.
            return (Platform) Class.forName(PAPER_PLATFORM, true, Platforms.class.getClassLoader())
                    .getConstructor(JavaPlugin.class, boolean.class)
                    .newInstance(plugin, kind == Kind.FOLIA);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("could not start the Paper platform layer", e);
        }
    }

    /** Whether a class exists, as seen from the server. */
    @FunctionalInterface
    public interface ClassPresence {
        boolean has(String className);
    }
}
