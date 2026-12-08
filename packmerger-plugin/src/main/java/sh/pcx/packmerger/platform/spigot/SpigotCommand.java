package sh.pcx.packmerger.platform.spigot;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import sh.pcx.packmerger.platform.command.CommandInvocation;
import sh.pcx.packmerger.platform.command.CommandNode;
import sh.pcx.packmerger.platform.command.CommandParser;
import sh.pcx.packmerger.platform.command.CommandSpec;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;

/** The command tree as one Bukkit command, parsed with {@link CommandParser}. */
final class SpigotCommand extends Command {

    private final CommandSpec spec;
    /** Sends a reply (the platform's {@code sendMessage}). */
    private final BiConsumer<CommandSender, Component> send;

    SpigotCommand(CommandSpec spec, BiConsumer<CommandSender, Component> send) {
        super(spec.name(), spec.description(), "/" + spec.name(), spec.aliases());
        this.spec = spec;
        this.send = send;
        setPermission(spec.permission());
    }

    @Override
    public boolean execute(CommandSender sender, String label, String[] args) {
        if (spec.permission() != null && !sender.hasPermission(spec.permission())) {
            send.accept(sender, spec.noPermission().get());
            return true;
        }
        CommandParser.Result result = CommandParser.parse(spec.root(), label, CommandParser.tokenize(args));
        if (result instanceof CommandParser.Failure failure) {
            send.accept(sender, Component.text(failure.message(), NamedTextColor.RED));
            send.accept(sender, Component.text(failure.usage(), NamedTextColor.GRAY));
            return true;
        }
        CommandParser.Match match = (CommandParser.Match) result;
        match.node().handler().run(new Invocation(sender, match.values()));
        return true;
    }

    @Override
    public List<String> tabComplete(CommandSender sender, String alias, String[] args) {
        if (spec.permission() != null && !sender.hasPermission(spec.permission())) return List.of();
        List<String> tokens = new ArrayList<>(CommandParser.tokenize(args));
        // tokenize() drops a trailing empty argument: the player has typed a space.
        if (args.length > 0 && args[args.length - 1].isEmpty()) tokens.add("");
        return CommandParser.complete(spec.root(), tokens, type -> {
            if (type != CommandNode.ArgType.PLAYER) return List.of();
            List<String> names = new ArrayList<>();
            for (Player p : Bukkit.getOnlinePlayers()) names.add(p.getName());
            names.add("@a");
            names.add("@p");
            names.add("@s");
            return names;
        });
    }

    private record Invocation(CommandSender sender, Map<String, Object> values) implements CommandInvocation {

        @Override
        public String string(String name) {
            return (String) values.get(name);
        }

        @Override
        public int integer(String name) {
            return (Integer) values.get(name);
        }

        @Override
        public List<Player> players(String name) {
            String token = (String) values.get(name);
            List<Player> players = new ArrayList<>();
            if (!token.startsWith("@")) {
                Player exact = Bukkit.getPlayerExact(token);
                if (exact != null) players.add(exact);
                return players;
            }
            for (Entity e : Bukkit.selectEntities(sender, token)) {
                if (e instanceof Player p) players.add(p);
            }
            return players;
        }
    }
}
