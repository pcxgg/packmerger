package sh.pcx.packmerger.platform.command;

import net.kyori.adventure.text.Component;

import java.util.List;
import java.util.Objects;
import java.util.function.Supplier;

/**
 * A top-level command for {@link sh.pcx.packmerger.platform.Platform#registerCommands}.
 *
 * @param root        the literal node named after the command; its children are the subcommands
 * @param aliases     other names for it (e.g. {@code pm})
 * @param permission  needed to see and run any part of it
 * @param description shown by the server's help
 * @param noPermission the reply to a sender without {@code permission}, read when it is sent so a
 *                     reload's messages file applies (Spigot; Paper's Brigadier hides the command)
 */
public record CommandSpec(CommandNode root, List<String> aliases, String permission, String description,
                          Supplier<Component> noPermission) {

    public CommandSpec {
        Objects.requireNonNull(root, "root");
        Objects.requireNonNull(noPermission, "noPermission");
        if (root.kind() != CommandNode.Kind.LITERAL) throw new IllegalArgumentException("root must be a literal");
        aliases = List.copyOf(aliases);
    }

    /** @return the command's name */
    public String name() {
        return root.name();
    }
}
