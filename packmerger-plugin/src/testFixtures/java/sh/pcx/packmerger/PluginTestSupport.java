package sh.pcx.packmerger;

import static org.junit.jupiter.api.Assertions.fail;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.UnaryOperator;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.command.ConsoleCommandSenderMock;
import org.mockbukkit.mockbukkit.entity.PlayerMock;
import sh.pcx.packmerger.testkit.BukkitYaml;

/**
 * Test kit: a MockBukkit server with PackMerger enabled in a temporary data folder, through
 * {@link KitPlugin}. Helpers tick the server while waiting. Extend it for every test that needs
 * the whole plugin.
 *
 * <p>PackMerger has no database: "loaded" is enabled, and "saved" is no merge running.
 */
public abstract class PluginTestSupport {

    protected ServerMock server;
    protected KitPlugin plugin;

    @BeforeEach
    void startServer() throws Exception {
        server = MockBukkit.mock();
        server.addSimpleWorld("world");
        String descriptor = BukkitYaml.resource("plugin.yml")
                .replaceFirst("(?m)^main: .*$", "main: " + KitPlugin.class.getName());
        plugin = MockBukkit.loadWith(KitPlugin.class,
                new ByteArrayInputStream(descriptor.getBytes(StandardCharsets.UTF_8)));
        awaitLoaded();
    }

    @AfterEach
    void stopServer() {
        MockBukkit.unmock();
    }

    protected void awaitLoaded() {
        await("the plugin to enable", () -> plugin.isEnabled());
    }

    /** Ticks the server until {@code condition} holds; fails after 10 s. */
    protected void await(String what, BooleanSupplier condition) {
        long deadline = System.nanoTime() + 10_000_000_000L;
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > deadline) {
                fail("Timed out waiting for " + what);
            }
            server.getScheduler().performOneTick();
            try {
                Thread.sleep(5);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                fail(e);
            }
        }
    }

    /** Waits until no merge is running. */
    protected void awaitSaved() {
        await("the running merge to finish", () -> !plugin.bootstrap().isMerging());
    }

    /** Disables the plugin, rewrites config.yml, and enables it again. */
    protected void restartWithConfig(UnaryOperator<String> edit) throws IOException {
        server.getPluginManager().disablePlugin(plugin);
        Path config = plugin.getDataFolder().toPath().resolve("config.yml");
        Files.writeString(config, edit.apply(Files.readString(config, StandardCharsets.UTF_8)), StandardCharsets.UTF_8);
        server.getPluginManager().enablePlugin(plugin);
        awaitLoaded();
    }

    private final List<String> consoleBuffer = new ArrayList<>();

    /** Runs a command as the console. */
    protected void console(String commandLine) {
        server.dispatchCommand(server.getConsoleSender(), commandLine);
    }

    private void drainConsole() {
        ConsoleCommandSenderMock console = server.getConsoleSender();
        Component message;
        while ((message = console.nextComponentMessage()) != null) {
            consoleBuffer.add(plain(message));
        }
    }

    /** Everything the console was sent since the last call, as plain text. */
    protected List<String> consoleLines() {
        drainConsole();
        List<String> lines = List.copyOf(consoleBuffer);
        consoleBuffer.clear();
        return lines;
    }

    /** Ticks until the console was sent a line containing {@code fragment}; keeps the lines. */
    protected void awaitConsole(String fragment) {
        await("a console message containing '" + fragment + "'", () -> {
            drainConsole();
            return consoleBuffer.stream().anyMatch(line -> line.contains(fragment));
        });
    }

    /** Everything {@code player} was sent since the last call, as plain text. */
    protected static List<String> lines(PlayerMock player) {
        List<String> lines = new ArrayList<>();
        Component message;
        while ((message = player.nextComponentMessage()) != null) {
            lines.add(plain(message));
        }
        return lines;
    }

    protected static String plain(Component component) {
        return PlainTextComponentSerializer.plainText().serialize(component);
    }
}
