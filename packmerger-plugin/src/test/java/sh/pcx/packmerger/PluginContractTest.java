package sh.pcx.packmerger;

import java.util.List;
import java.util.Set;
import sh.pcx.packmerger.testkit.PluginContract;

/** The whole plugin on MockBukkit against the kit's plugin contract. */
class PluginContractTest extends PluginContract {

    @Override
    protected List<String> playerCommands() {
        return List.of("pm status", "pm inspect", "pm inspect collisions", "pm priority list", "pm profile list",
                "pm fetch", "pm verbose", "pm fixup", "pm apply KitPlayer", "pm lint", "pm diff", "pm validate",
                "pm changelog", "pm preview", "pm merge", "pm verbose on", "pm verbose off",
                "pm priority top custom-models.zip", "pm inspect export");
    }

    @Override
    protected List<String> consoleCommands() {
        return List.of("pm status", "pm reload", "pm report");
    }

    @Override
    protected String reloadCommand() {
        return "pm reload";
    }

    @Override
    protected Set<String> allowedCalls() {
        return Set.of();
    }
}
