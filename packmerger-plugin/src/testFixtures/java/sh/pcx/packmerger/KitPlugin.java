package sh.pcx.packmerger;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Test kit: PackMerger on MockBukkit. The shipped main class (PackMergerLoader) runs the plugin in
 * a classloader of its own, built from the plugin jar; in a test there is no jar (the main and
 * paper classes are separate folders), so this stand-in runs the same {@link PackMergerBootstrap}
 * in the test's classloader, with the plugin.yml of the jar. Everything else is the real plugin.
 *
 * <p>Before the first enable it writes the bundled config.yml with the self-hosted pack server on
 * a free port, so a test never binds the Minecraft port + 1 that a local server may be using.
 */
public class KitPlugin extends JavaPlugin {

    private final PackMergerBootstrap bootstrap = new PackMergerBootstrap();

    public PackMergerBootstrap bootstrap() {
        return bootstrap;
    }

    @Override
    public void onLoad() {
        Path config = getDataFolder().toPath().resolve("config.yml");
        if (!Files.exists(config)) {
            try (InputStream in = getResource("config.yml"); ServerSocket free = new ServerSocket(0)) {
                String text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
                Files.createDirectories(config.getParent());
                Files.writeString(config, text.replace("    port: -1", "    port: " + free.getLocalPort()),
                        StandardCharsets.UTF_8);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
        bootstrap.onLoad(this);
    }

    @Override
    public void onEnable() {
        bootstrap.onEnable(this);
    }

    @Override
    public void onDisable() {
        bootstrap.onDisable(this);
    }
}
