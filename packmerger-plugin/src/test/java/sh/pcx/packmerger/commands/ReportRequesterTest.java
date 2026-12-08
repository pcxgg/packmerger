package sh.pcx.packmerger.commands;

import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.command.RemoteConsoleCommandSender;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** Each sender has its own pending /pm report: the console and RCON never share one. */
class ReportRequesterTest {

    private static <T extends CommandSender> T sender(Class<T> type, String name, UUID id) {
        Object proxy = Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, (self, method, args) ->
                switch (method.getName()) {
                    case "getName" -> name;
                    case "getUniqueId" -> id;
                    case "hashCode" -> System.identityHashCode(self);
                    case "equals" -> self == args[0];
                    case "toString" -> name;
                    default -> null;
                });
        return type.cast(proxy);
    }

    @Test
    void consoleAndRconAreDifferentRequesters() {
        String console = PackMergerCommand.requester(sender(ConsoleCommandSender.class, "CONSOLE", null));
        String rcon = PackMergerCommand.requester(sender(RemoteConsoleCommandSender.class, "Rcon", null));
        assertEquals("console", console);
        assertEquals("rcon", rcon);
        assertNotEquals(console, rcon);
    }

    @Test
    void playersAreTheirUuid() {
        UUID id = UUID.randomUUID();
        assertEquals(id.toString(), PackMergerCommand.requester(sender(Player.class, "Steve", id)));
    }

    @Test
    void otherSendersAreNotTheConsole() {
        String other = PackMergerCommand.requester(sender(CommandSender.class, "Something", null));
        assertNotEquals("console", other);
        assertNotEquals("rcon", other);
    }
}
