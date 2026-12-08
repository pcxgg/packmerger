package sh.pcx.packmerger;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.Test;
import sh.pcx.packmerger.commands.PackMergerCommand;
import sh.pcx.packmerger.platform.command.CommandSpec;
import sh.pcx.packmerger.testkit.DescriptorContract;

/** plugin.yml: the kit's descriptor contract. */
class PluginYmlTest extends DescriptorContract {

    /** PackMerger supports Paper, Folia and Spigot from 1.21.4 on. */
    @Override
    protected String apiVersion() {
        return "1.21.4";
    }

    /**
     * Allowed difference: plugin.yml declares no commands. /packmerger (alias /pm) is registered
     * from code, through Paper's Brigadier API on Paper and Folia and as a Bukkit command on
     * Spigot, and its description comes from the command tree. So the rule is checked there:
     * the command has a description, and plugin.yml does not declare it a second time.
     */
    @Override
    @Test
    public void everyCommandHasADescription() {
        CommandSpec spec = new PackMergerCommand(null).spec();
        assertFalse(spec.description() == null || spec.description().isBlank(), spec.name() + " has no description");
        assertNull(descriptor.getConfigurationSection("commands"),
                "plugin.yml declares commands, which the platform layer registers itself");
    }
}
