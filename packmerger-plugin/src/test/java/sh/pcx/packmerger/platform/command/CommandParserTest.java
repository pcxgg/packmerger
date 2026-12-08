package sh.pcx.packmerger.platform.command;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class CommandParserTest {

    private static final CommandNode.Handler OK = inv -> 1;

    private static CommandNode tree() {
        return CommandNode.literal("pm")
                .then(CommandNode.literal("status").executes(OK))
                .then(CommandNode.literal("verbose").executes(OK)
                        .then(CommandNode.literal("on").executes(OK)))
                .then(CommandNode.literal("apply").executes(OK)
                        .then(CommandNode.argument("player", CommandNode.ArgType.PLAYER).executes(OK)))
                .then(CommandNode.literal("inspect").executes(OK)
                        .then(CommandNode.literal("collisions").executes(OK))
                        .then(CommandNode.argument("pack", CommandNode.ArgType.STRING).executes(OK)))
                .then(CommandNode.literal("priority")
                        .then(CommandNode.literal("set")
                                .then(CommandNode.argument("pack", CommandNode.ArgType.STRING)
                                        .then(CommandNode.integer("position", 1).executes(OK)))));
    }

    private static CommandParser.Result parse(String... args) {
        return CommandParser.parse(tree(), "pm", CommandParser.tokenize(args));
    }

    @Test
    void aTextArgumentTakesTheRestOfTheLine() {
        CommandNode root = CommandNode.literal("pm")
                .then(CommandNode.literal("report").executes(OK)
                        .then(CommandNode.literal("confirm").executes(OK))
                        .then(CommandNode.argument("notes", CommandNode.ArgType.TEXT).executes(OK)));
        java.util.function.Function<String[], CommandParser.Result> parse =
                args -> CommandParser.parse(root, "pm", CommandParser.tokenize(args));

        CommandParser.Match match = assertInstanceOf(CommandParser.Match.class,
                parse.apply(new String[] {"report", "fails", "after", "\"a", "reload\""}));
        assertEquals("fails after \"a reload\"", match.values().get("notes"));
        CommandParser.Match confirm = assertInstanceOf(CommandParser.Match.class,
                parse.apply(new String[] {"report", "confirm"}));
        assertTrue(confirm.values().isEmpty(), "a literal wins over the text");
        assertInstanceOf(CommandParser.Match.class, parse.apply(new String[] {"report"}));
    }

    @Test
    void tokenizeKeepsQuotedStringsTogether() {
        assertEquals(List.of("inspect", "\"my pack\""), CommandParser.tokenize(new String[] {"inspect", "\"my", "pack\""}));
        assertEquals(List.of("a", "b"), CommandParser.tokenize(new String[] {"a", "", "b"}));
        assertEquals(List.of(), CommandParser.tokenize(new String[0]));
    }

    @Test
    void literalsMatchCaseInsensitivelyAndWinOverArguments() {
        var match = assertInstanceOf(CommandParser.Match.class, parse("INSPECT", "collisions"));
        assertEquals("collisions", match.node().name());
        assertTrue(match.values().isEmpty());
    }

    @Test
    void stringArgumentsAreUnquoted() {
        var match = assertInstanceOf(CommandParser.Match.class, parse("inspect", "\"my", "pack\""));
        assertEquals("my pack", match.values().get("pack"));
        match = assertInstanceOf(CommandParser.Match.class, parse("inspect", "base-pack"));
        assertEquals("base-pack", match.values().get("pack"));
    }

    @Test
    void integersAreParsedAndBounded() {
        var match = assertInstanceOf(CommandParser.Match.class, parse("priority", "set", "base", "2"));
        assertEquals(2, match.values().get("position"));
        assertEquals("base", match.values().get("pack"));

        var low = assertInstanceOf(CommandParser.Failure.class, parse("priority", "set", "base", "0"));
        assertTrue(low.message().contains("must not be less than 1"), low.message());
        var nan = assertInstanceOf(CommandParser.Failure.class, parse("priority", "set", "base", "two"));
        assertTrue(nan.message().contains("whole number"), nan.message());
    }

    @Test
    void playerArgumentsAreKeptAsTyped() {
        var match = assertInstanceOf(CommandParser.Match.class, parse("apply", "@a"));
        assertEquals("@a", match.values().get("player"));
    }

    @Test
    void incompleteAndUnknownCommandsReportUsage() {
        var incomplete = assertInstanceOf(CommandParser.Failure.class, parse("priority"));
        assertEquals("Incomplete command", incomplete.message());
        assertEquals("/pm priority set", incomplete.usage());

        var none = assertInstanceOf(CommandParser.Failure.class, parse());
        assertTrue(none.usage().startsWith("/pm <status|verbose|apply|inspect|priority>"), none.usage());

        var unknown = assertInstanceOf(CommandParser.Failure.class, parse("nope"));
        assertTrue(unknown.message().contains("'nope'"));

        var extra = assertInstanceOf(CommandParser.Failure.class, parse("status", "extra"));
        assertEquals("/pm status", extra.usage());

        var optional = assertInstanceOf(CommandParser.Failure.class, parse("verbose", "maybe"));
        assertEquals("/pm verbose [on]", optional.usage());
    }

    @Test
    void completesLiteralsAndArgumentSuggestions() {
        List<String> players = List.of("Alice", "bob");
        assertEquals(List.of("status", "verbose", "apply", "inspect", "priority"),
                CommandParser.complete(tree(), List.of(""), t -> List.of()));
        assertEquals(List.of("inspect"), CommandParser.complete(tree(), List.of("in"), t -> List.of()));
        assertEquals(List.of("Alice"), CommandParser.complete(tree(), List.of("apply", "a"),
                t -> t == CommandNode.ArgType.PLAYER ? players : List.of()));
        assertEquals(List.of("collisions"), CommandParser.complete(tree(), List.of("inspect", "c"), t -> List.of()));
        assertEquals(List.of(), CommandParser.complete(tree(), List.of("nope", ""), t -> List.of()));
        assertEquals(List.of(), CommandParser.complete(tree(), List.of("priority", "set", "x", "0", ""), t -> List.of()));
    }
}
