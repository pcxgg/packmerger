package sh.pcx.packmerger.platform.command;

import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import java.util.List;

/** A parsed command, as a handler sees it on any platform. */
public interface CommandInvocation {

    /** @return who ran the command (a player, the console, a command block, …) */
    CommandSender sender();

    /** @return the value of a {@link CommandNode.ArgType#STRING} or {@link CommandNode.ArgType#TEXT} argument */
    String string(String name);

    /** @return the value of a {@link CommandNode.ArgType#INTEGER} argument */
    int integer(String name);

    /**
     * Resolves a {@link CommandNode.ArgType#PLAYER} argument.
     *
     * @return the matching online players (possibly none)
     * @throws IllegalArgumentException if the name or selector is invalid
     */
    List<Player> players(String name);
}
