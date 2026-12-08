package sh.pcx.packmerger.platform.command;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;

/**
 * Parses and tab-completes a {@link CommandNode} tree from plain string arguments, for
 * platforms without Brigadier (Spigot). Paper hands the same tree to Brigadier instead.
 *
 * <p>Literals match case-insensitively and win over arguments. A {@code STRING} argument
 * is one word or a double-quoted string; a {@code TEXT} argument takes every remaining word, joined
 * by single spaces, and ends the command; an {@code INTEGER} must parse and respect its
 * lower bound; a {@code PLAYER} argument is kept as typed and resolved by the platform.</p>
 */
public final class CommandParser {

    private CommandParser() {}

    /** Outcome of {@link #parse}. */
    public sealed interface Result permits Match, Failure {}

    /**
     * The command ends at {@code node}.
     *
     * @param values argument values by name: {@code String} for STRING, TEXT and PLAYER,
     *               {@code Integer} for INTEGER
     */
    public record Match(CommandNode node, Map<String, Object> values) implements Result {}

    /**
     * The input does not form a command.
     *
     * @param message what is wrong
     * @param usage   what may follow the last word that matched, e.g. {@code /pm priority <list|up|…>}
     */
    public record Failure(String message, String usage) implements Result {}

    /**
     * Splits Bukkit's space-separated arguments into tokens again, keeping a
     * double-quoted string ({@code "my pack"}) together as one token, quotes included.
     */
    public static List<String> tokenize(String[] args) {
        String line = String.join(" ", args);
        List<String> tokens = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        boolean quoted = false;
        boolean any = false;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (c == '"') {
                quoted = !quoted;
                current.append(c);
                any = true;
            } else if (c == ' ' && !quoted) {
                if (any) tokens.add(current.toString());
                current.setLength(0);
                any = false;
            } else {
                current.append(c);
                any = true;
            }
        }
        if (any) tokens.add(current.toString());
        return tokens;
    }

    /**
     * @param root   the command's root literal (its own name is not part of {@code tokens})
     * @param label  the name the command was run with, for the usage line
     * @param tokens the arguments after the command name, from {@link #tokenize}
     */
    public static Result parse(CommandNode root, String label, List<String> tokens) {
        CommandNode node = root;
        StringBuilder path = new StringBuilder("/").append(label);
        Map<String, Object> values = new LinkedHashMap<>();
        for (int index = 0; index < tokens.size(); index++) {
            String token = tokens.get(index);
            CommandNode next = null;
            for (CommandNode child : node.children()) {
                if (child.kind() == CommandNode.Kind.LITERAL && child.name().equalsIgnoreCase(token)) {
                    next = child;
                    break;
                }
            }
            if (next == null) {
                String problem = null;
                for (CommandNode child : node.children()) {
                    if (child.kind() != CommandNode.Kind.ARGUMENT) continue;
                    Object value = null;
                    switch (child.type()) {
                        case STRING -> value = unquote(token);
                        case TEXT -> {
                            value = String.join(" ", tokens.subList(index, tokens.size()));
                            index = tokens.size();
                        }
                        case PLAYER -> value = token;
                        case INTEGER -> {
                            try {
                                int n = Integer.parseInt(token);
                                if (n < child.min()) {
                                    problem = child.name() + " must not be less than " + child.min() + ", found " + n;
                                } else {
                                    value = n;
                                }
                            } catch (NumberFormatException e) {
                                problem = child.name() + " must be a whole number, found '" + token + "'";
                            }
                        }
                    }
                    if (value != null) {
                        values.put(child.name(), value);
                        next = child;
                        break;
                    }
                }
                if (next == null) {
                    return new Failure(problem != null ? problem : "Unknown or incomplete command at '" + token + "'",
                            usage(node, path.toString()));
                }
            }
            path.append(' ').append(next.kind() == CommandNode.Kind.LITERAL ? next.name() : "<" + next.name() + ">");
            node = next;
        }
        if (node.handler() == null) {
            return new Failure("Incomplete command", usage(node, path.toString()));
        }
        return new Match(node, values);
    }

    /**
     * Tab completion for the last token of {@code tokens} (which may be empty, when the
     * player has just typed a space).
     *
     * @param argSuggestions candidates for an argument type (e.g. online player names)
     */
    public static List<String> complete(CommandNode root, List<String> tokens,
                                        Function<CommandNode.ArgType, List<String>> argSuggestions) {
        List<String> walked = tokens.isEmpty() ? List.of() : tokens.subList(0, tokens.size() - 1);
        String prefix = tokens.isEmpty() ? "" : tokens.get(tokens.size() - 1).toLowerCase(Locale.ROOT);
        CommandNode node = root;
        for (String token : walked) {
            CommandNode next = null;
            for (CommandNode child : node.children()) {
                if (child.kind() == CommandNode.Kind.LITERAL ? child.name().equalsIgnoreCase(token)
                        : accepts(child, token)) {
                    next = child;
                    break;
                }
            }
            if (next == null) return List.of();
            node = next;
        }
        List<String> out = new ArrayList<>();
        for (CommandNode child : node.children()) {
            List<String> candidates = child.kind() == CommandNode.Kind.LITERAL ? List.of(child.name())
                    : argSuggestions.apply(child.type());
            for (String candidate : candidates) {
                if (candidate.toLowerCase(Locale.ROOT).startsWith(prefix) && !out.contains(candidate)) {
                    out.add(candidate);
                }
            }
        }
        return out;
    }

    private static boolean accepts(CommandNode arg, String token) {
        if (arg.type() != CommandNode.ArgType.INTEGER) return true;
        try {
            return Integer.parseInt(token) >= arg.min();
        } catch (NumberFormatException e) {
            return false;
        }
    }

    private static String unquote(String token) {
        if (token.length() >= 2 && token.startsWith("\"") && token.endsWith("\"")) {
            return token.substring(1, token.length() - 1);
        }
        return token;
    }

    private static String usage(CommandNode node, String path) {
        List<String> forms = new ArrayList<>();
        for (CommandNode child : node.children()) {
            forms.add(child.kind() == CommandNode.Kind.LITERAL ? child.name() : "<" + child.name() + ">");
        }
        if (forms.isEmpty()) return path;
        String next = forms.size() == 1 ? forms.get(0) : "<" + String.join("|", forms) + ">";
        return path + " " + (node.handler() != null ? "[" + next + "]" : next);
    }
}
