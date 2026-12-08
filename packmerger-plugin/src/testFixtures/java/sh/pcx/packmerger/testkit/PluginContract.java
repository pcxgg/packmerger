package sh.pcx.packmerger.testkit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.entity.PlayerMock;
import sh.pcx.packmerger.PluginTestSupport;

/**
 * Test kit: the whole plugin on a MockBukkit server. Extend it once and list the commands of the
 * standard flows.
 *
 * <p>The contract: the standard flows (a player logs in, runs each of {@link #playerCommands()},
 * the console runs each of {@link #consoleCommands()}, the player leaves) make no blocking call on
 * the server thread: no JDBC connection, no file or socket I/O, no HTTP request, no waiting on
 * another thread (see {@link ServerThreadGuard}); a config.yml that does not parse, at startup or
 * on reload, leaves the plugin enabled.
 */
public abstract class PluginContract extends PluginTestSupport {

    /** Commands (without the slash) a player with every permission runs. */
    protected abstract List<String> playerCommands();

    /** Commands the console runs. */
    protected abstract List<String> consoleCommands();

    /** The command that reloads the config (without the slash). */
    protected abstract String reloadCommand();

    /**
     * Blocking calls a flow makes on purpose, as substrings of {@link ServerThreadGuard.Call#toString()}
     * (say, a file the plugin reads on reload). Each one needs a reason in a comment.
     */
    protected Set<String> allowedCalls() {
        return Set.of();
    }

    /** How many ticks each flow gets for the replies and tasks it schedules. */
    protected int ticksPerFlow() {
        return 5;
    }

    private final List<String> found = new ArrayList<>();

    private void flow(String name, ServerThreadGuard.Flow flow) throws Exception {
        for (ServerThreadGuard.Call call : ServerThreadGuard.during(() -> {
            flow.run();
            server.getScheduler().performTicks(ticksPerFlow());
        })) {
            String text = call.toString();
            if (allowedCalls().stream().noneMatch(text::contains)) {
                found.add(name + ": " + text);
            }
        }
    }

    @Test
    public void theStandardFlowsMakeNoBlockingCallOnTheServerThread() throws Exception {
        awaitSaved();
        PlayerMock[] player = new PlayerMock[1];
        flow("a player logs in", () -> player[0] = server.addPlayer("KitPlayer"));
        player[0].setOp(true);
        awaitSaved();
        for (String command : playerCommands()) {
            flow("/" + command + " (player)", () -> player[0].performCommand(command));
        }
        for (String command : consoleCommands()) {
            flow(command + " (console)", () -> console(command));
        }
        awaitSaved();
        flow("the player leaves", () -> player[0].disconnect());
        assertEquals(List.of(), found, "blocking calls on the server thread");
    }

    @Test
    public void aConfigThatDoesNotParseAtStartupLeavesThePluginEnabled() throws Exception {
        server.getPluginManager().disablePlugin(plugin);
        Path config = plugin.getDataFolder().toPath().resolve("config.yml");
        Files.writeString(config, "storage: [this is: not yaml\n", StandardCharsets.UTF_8);

        server.getPluginManager().enablePlugin(plugin);

        assertTrue(plugin.isEnabled(), "a broken config.yml disabled the plugin");
    }

    @Test
    public void aConfigThatDoesNotParseOnReloadKeepsThePluginRunning() throws Exception {
        Path config = plugin.getDataFolder().toPath().resolve("config.yml");
        Files.writeString(config, "storage: [this is: not yaml\n", StandardCharsets.UTF_8);

        console(reloadCommand());
        server.getScheduler().performTicks(ticksPerFlow());

        assertTrue(plugin.isEnabled(), "a broken config.yml disabled the plugin on reload");
    }
}
