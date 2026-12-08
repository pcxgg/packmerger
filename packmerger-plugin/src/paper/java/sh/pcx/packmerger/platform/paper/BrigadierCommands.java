package sh.pcx.packmerger.platform.paper;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.ArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.command.brigadier.Commands;
import io.papermc.paper.command.brigadier.argument.ArgumentTypes;
import io.papermc.paper.command.brigadier.argument.resolvers.selector.PlayerSelectorArgumentResolver;
import io.papermc.paper.plugin.lifecycle.event.types.LifecycleEvents;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import sh.pcx.packmerger.platform.command.CommandInvocation;
import sh.pcx.packmerger.platform.command.CommandNode;
import sh.pcx.packmerger.platform.command.CommandSpec;

import java.util.List;

/** Turns a {@link CommandSpec} into a Brigadier tree registered through Paper's lifecycle API. */
@SuppressWarnings("UnstableApiUsage")
final class BrigadierCommands {

    private BrigadierCommands() {}

    static void register(JavaPlugin plugin, CommandSpec spec) {
        try {
            registerHandler(plugin, spec);
        } catch (IllegalStateException e) {
            // Paper takes lifecycle handlers only while the plugin enables for the first time; when
            // it is enabled again (a plugin manager), the handler registered then is still the one.
        }
    }

    private static void registerHandler(JavaPlugin plugin, CommandSpec spec) {
        plugin.getLifecycleManager().registerEventHandler(LifecycleEvents.COMMANDS, event -> {
            var root = Commands.literal(spec.name());
            if (spec.permission() != null) {
                root.requires(source -> source.getSender().hasPermission(spec.permission()));
            }
            build(root, spec.root());
            event.registrar().register(root.build(), spec.description(), spec.aliases());
        });
    }

    /** Copies {@code node}'s handler and children onto {@code builder}. */
    private static void build(ArgumentBuilder<CommandSourceStack, ?> builder, CommandNode node) {
        if (node.handler() != null) {
            CommandNode.Handler handler = node.handler();
            builder.executes(ctx -> handler.run(new Invocation(ctx)));
        }
        for (CommandNode child : node.children()) {
            ArgumentBuilder<CommandSourceStack, ?> childBuilder = switch (child.kind()) {
                case LITERAL -> Commands.literal(child.name());
                case ARGUMENT -> switch (child.type()) {
                    case STRING -> Commands.argument(child.name(), StringArgumentType.string());
                    case TEXT -> Commands.argument(child.name(), StringArgumentType.greedyString());
                    case INTEGER -> Commands.argument(child.name(), IntegerArgumentType.integer(child.min()));
                    // players(), not player(): PLAYER may match several (/pm apply @a); single-player
                    // commands such as /pm preview check the count themselves.
                    case PLAYER -> Commands.argument(child.name(), ArgumentTypes.players());
                };
            };
            build(childBuilder, child);
            builder.then(childBuilder);
        }
    }

    private record Invocation(CommandContext<CommandSourceStack> ctx) implements CommandInvocation {

        @Override
        public CommandSender sender() {
            return ctx.getSource().getSender();
        }

        @Override
        public String string(String name) {
            return StringArgumentType.getString(ctx, name);
        }

        @Override
        public int integer(String name) {
            return IntegerArgumentType.getInteger(ctx, name);
        }

        @Override
        public List<Player> players(String name) {
            try {
                return ctx.getArgument(name, PlayerSelectorArgumentResolver.class).resolve(ctx.getSource());
            } catch (CommandSyntaxException e) {
                throw new IllegalArgumentException(e.getMessage(), e);
            }
        }
    }
}
