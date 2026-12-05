package sh.pcx.packmerger.common.proxy;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

/**
 * The proxy plugins' admin command, {@code /pmproxy status|reload}, shared by Velocity and
 * BungeeCord. The adapters only register it and print the lines it returns.
 *
 * <p>It is not called {@code /pm}: a proxy command shadows the backend command of the same
 * name, and {@code /pm} belongs to the backend plugin.</p>
 */
public final class ProxyCommand {

    /** Command name. */
    public static final String NAME = "pmproxy";

    /** Aliases. */
    public static final String[] ALIASES = {"packmergerproxy"};

    /** Permission needed to run it (players; the console always may). */
    public static final String PERMISSION = "packmerger.proxy.admin";

    private static final List<String> SUBCOMMANDS = List.of("status", "reload");

    private ProxyCommand() {}

    /** What the adapter does for the subcommands. */
    public interface Actions {
        /** @return the {@code status} lines */
        List<String> status();

        /** Re-offers the (changed) pack to online players, as after an update. */
        void reofferToOnlinePlayers();
    }

    /**
     * Runs the command.
     *
     * @param args    the arguments after the command name
     * @param c       the coordinator
     * @param dataDir the proxy plugin's data folder (for {@code reload})
     * @param log     where reload warnings are also logged
     * @return the lines to send back
     */
    public static List<String> run(String[] args, ProxyCoordinator c, Path dataDir, Consumer<String> log,
                                   Actions actions) {
        String sub = args.length == 0 ? "" : args[0].toLowerCase(Locale.ROOT);
        return switch (sub) {
            case "status" -> actions.status();
            case "reload" -> reload(c, dataDir, log, actions);
            default -> List.of("Usage: /" + NAME + " <status|reload>",
                    "  status  the pack(s) this proxy offers, the backends that published one, the secret",
                    "  reload  re-read " + ProxySettings.FILE_NAME);
        };
    }

    /** Re-reads config.properties into the running coordinator. */
    static List<String> reload(ProxyCoordinator c, Path dataDir, Consumer<String> log, Actions actions) {
        List<String> lines = new ArrayList<>();
        ProxySettings settings = ProxySettings.load(dataDir, w -> {
            lines.add("Warning: " + w);
            log.accept(w);
        });
        boolean changed = c.reload(settings);
        lines.add(0, "Reloaded " + ProxySettings.FILE_NAME + ".");
        if (!settings.hasSecret()) {
            lines.add("Warning: no secret is set: pack messages are not authenticated and no handshake "
                    + "acknowledgements are sent.");
        }
        if (changed && settings.resendOnUpdate()) {
            actions.reofferToOnlinePlayers();
            lines.add("The offered pack changed; online players were offered it.");
        } else if (changed) {
            lines.add("The offered pack changed; players get it on their next login (resend-on-update=false).");
        }
        return lines;
    }

    /** @return tab completions for {@code args} */
    public static List<String> complete(String[] args) {
        if (args.length > 1) return List.of();
        String prefix = args.length == 0 ? "" : args[0].toLowerCase(Locale.ROOT);
        List<String> out = new ArrayList<>();
        for (String s : SUBCOMMANDS) if (s.startsWith(prefix)) out.add(s);
        return out;
    }
}
