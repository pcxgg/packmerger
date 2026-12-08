package sh.pcx.packmerger.commands;

import org.junit.jupiter.api.Test;
import sh.pcx.packmerger.platform.command.CommandParser;
import sh.pcx.packmerger.platform.command.CommandSpec;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** The /packmerger tree every platform registers: same paths as the former Brigadier tree. */
class CommandTreeTest {

    private final CommandSpec spec = new PackMergerCommand(null).spec();

    private CommandParser.Result parse(String line) {
        return CommandParser.parse(spec.root(), "pm", CommandParser.tokenize(line.isEmpty() ? new String[0] : line.split(" ")));
    }

    @Test
    void nameAliasAndPermission() {
        assertEquals("packmerger", spec.name());
        assertEquals(List.of("pm"), spec.aliases());
        assertEquals("packmerger.admin", spec.permission());
    }

    @Test
    void everySubcommandParses() {
        for (String line : List.of("reload", "merge", "validate", "status", "verbose", "verbose on", "verbose off",
                "fixup", "fixup dismiss", "fixup itemsadder", "fixup oraxen", "fixup nexo", "fixup craftengine", "apply", "apply Steve",
                "apply @a", "inspect", "inspect collisions", "inspect export", "inspect base-pack", "fetch",
                "fetch remote1", "profile", "profile list", "profile switch survival", "priority list",
                "priority up base", "priority down base", "priority top base", "priority bottom base",
                "priority set base 3", "lint", "lint 2", "diff", "diff 3", "preview", "preview Steve", "preview confirm",
                "preview cancel", "changelog", "language download de", "report", "report confirm",
                "report it fails after a reload")) {
            assertInstanceOf(CommandParser.Match.class, parse(line), line);
        }
    }

    @Test
    void incompleteCommandsDoNotRun() {
        for (String line : List.of("", "priority", "priority up", "priority set base", "profile switch",
                "priority set base 0", "lint 0", "diff 0", "language",
                "language download")) {
            assertInstanceOf(CommandParser.Failure.class, parse(line), line);
        }
    }
}
