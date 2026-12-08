package sh.pcx.packmerger;

import java.util.Set;
import java.util.regex.Pattern;
import org.bukkit.configuration.file.YamlConfiguration;
import sh.pcx.packmerger.testkit.MessagesContract;

/**
 * messages_en.yml and the code that sends it, against the kit's messages contract.
 *
 * <p>PackMerger's file predates the standard: it is messages_en.yml (translations are
 * messages_&lt;code&gt;.yml, fetched by /pm language download), its keys are dotted names such as
 * {@code reload.starting} that the code asks for with {@code getMessage("reload.starting", ...)},
 * and its placeholders are {@code {name}}. Renaming them would break every edited file on running
 * servers, so the hooks follow them: each dotted key is one flat message, read with another path
 * separator.
 */
class MessagesContractTest extends MessagesContract {

    @Override
    protected String messagesFile() {
        return "messages_en.yml";
    }

    @Override
    protected YamlConfiguration parse(String text) throws Exception {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.options().pathSeparator('/');
        yaml.loadFromString(text);
        return yaml;
    }

    @Override
    protected Pattern keyLiteral() {
        return Pattern.compile("\"([a-z][a-z0-9-]*(?:\\.[a-z0-9-]+)*)\"");
    }

    /**
     * The key is getMessage's first argument; the literals after a comma are placeholder names
     * ({@code getMessage(key, "detail", ...)}).
     */
    @Override
    protected Pattern sendingCall() {
        return Pattern.compile("\\bgetMessage\\((?:[^,()\"]|\\([^()]*\\))*?\"([a-z][a-z0-9-]*(?:\\.[a-z0-9-]+)*)\"(\\s*\\+)?");
    }

    /** The paged reports build their line key from the report: {@code kind + ".line"}. */
    @Override
    protected Set<String> sentElsewhere() {
        return Set.of("lint.line", "diff.line");
    }

    /** The command and listener classes, and the platform layer's command code (Spigot's included). */
    @Override
    protected Set<String> playerFacingPackages() {
        return Set.of("commands", "listeners", "command", "spigot");
    }
}
