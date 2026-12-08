package sh.pcx.packmerger.platform.command;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * One node of a platform-neutral command tree: a literal word or a typed argument, with
 * an optional handler and child nodes. The tree is written once
 * ({@link sh.pcx.packmerger.commands.PackMergerCommand}) and turned into Brigadier on Paper
 * or parsed by {@link CommandParser} on Spigot.
 */
public final class CommandNode {

    /** What a node matches. */
    public enum Kind { LITERAL, ARGUMENT }

    /** Argument types every platform can parse. */
    public enum ArgType {
        /** One word, or a double-quoted string (Brigadier's {@code StringArgumentType.string()}). */
        STRING,
        /** A whole number not below the node's {@link #min()}. */
        INTEGER,
        /** A player name or selector ({@code @a}, {@code @p}, …); may match several players. */
        PLAYER,
        /** The rest of the command line, spaces included (Brigadier's {@code greedyString()}); a last node only. */
        TEXT
    }

    private final String name;
    private final Kind kind;
    private final ArgType type;
    private final int min;
    private Handler handler;
    private final List<CommandNode> children = new ArrayList<>();

    private CommandNode(String name, Kind kind, ArgType type, int min) {
        this.name = Objects.requireNonNull(name, "name");
        this.kind = kind;
        this.type = type;
        this.min = min;
    }

    /** A literal word, matched case-insensitively. */
    public static CommandNode literal(String name) {
        return new CommandNode(name, Kind.LITERAL, null, 0);
    }

    /** A typed argument, read back by {@code name} from the {@link CommandInvocation}. */
    public static CommandNode argument(String name, ArgType type) {
        return new CommandNode(name, Kind.ARGUMENT, type, Integer.MIN_VALUE);
    }

    /** An {@link ArgType#INTEGER} argument with a lower bound. */
    public static CommandNode integer(String name, int min) {
        return new CommandNode(name, Kind.ARGUMENT, ArgType.INTEGER, min);
    }

    /** Adds a child node. */
    public CommandNode then(CommandNode child) {
        children.add(child);
        return this;
    }

    /** Sets what runs when the command ends at this node. */
    public CommandNode executes(Handler handler) {
        this.handler = handler;
        return this;
    }

    public String name() { return name; }

    public Kind kind() { return kind; }

    /** @return the argument type, or {@code null} for a literal */
    public ArgType type() { return type; }

    /** @return the lower bound of an {@link ArgType#INTEGER} argument */
    public int min() { return min; }

    /** @return the handler, or {@code null} when the command cannot end here */
    public Handler handler() { return handler; }

    public List<CommandNode> children() { return Collections.unmodifiableList(children); }

    /** Runs a command that ended at a node. */
    @FunctionalInterface
    public interface Handler {
        /** @return 1 on success, 0 on failure (Brigadier's convention) */
        int run(CommandInvocation invocation);
    }
}
