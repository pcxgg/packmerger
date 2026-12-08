package sh.pcx.packmerger.platform.spigot;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.command.CommandSender;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.entity.PlayerMock;
import sh.pcx.packmerger.platform.command.CommandNode;
import sh.pcx.packmerger.platform.command.CommandSpec;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/** The Spigot command: its replies come from the spec (the messages file), not from the code. */
class SpigotCommandTest {

    private ServerMock server;
    private final List<Component> sent = new ArrayList<>();
    private final AtomicInteger ran = new AtomicInteger();

    @BeforeEach
    void setUp() {
        server = MockBukkit.mock();
    }

    @AfterEach
    void tearDown() {
        MockBukkit.unmock();
    }

    private SpigotCommand command(Component noPermission) {
        CommandNode root = CommandNode.literal("packmerger")
                .then(CommandNode.literal("status").executes(ctx -> ran.incrementAndGet()));
        CommandSpec spec = new CommandSpec(root, List.of("pm"), "packmerger.admin", "test", () -> noPermission);
        return new SpigotCommand(spec, (CommandSender to, Component message) -> sent.add(message));
    }

    @Test
    void aSenderWithoutThePermissionGetsTheConfiguredMessage() {
        Component configured = Component.text("Keine Berechtigung.", NamedTextColor.DARK_RED); // test-kit: not player text
        PlayerMock player = server.addPlayer();
        player.setOp(false);

        command(configured).execute(player, "pm", new String[] {"status"});

        assertEquals(List.of(configured), sent);
        assertEquals(0, ran.get(), "the subcommand did not run");
    }

    @Test
    void aSenderWithThePermissionRunsTheCommand() {
        PlayerMock player = server.addPlayer();
        player.setOp(true);

        command(Component.text("unused")).execute(player, "pm", new String[] {"status"});

        assertEquals(List.of(), sent);
        assertEquals(1, ran.get());
    }
}
