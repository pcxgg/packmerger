package sh.pcx.packmerger.common.proxy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class ProxyCommandTest {

    @TempDir
    Path dir;

    private final List<String> logged = new ArrayList<>();
    private final AtomicInteger reoffers = new AtomicInteger();

    private ProxyCoordinator start(String... config) throws IOException {
        Files.writeString(dir.resolve(ProxySettings.FILE_NAME), String.join("\n", config) + "\n");
        ProxyCoordinator c = new ProxyCoordinator(ProxySettings.load(dir, logged::add), dir,
                new ProxyCoordinator.Log() {
                    @Override public void info(String message) {}
                    @Override public void warn(String message) { logged.add(message); }
                });
        c.start();
        return c;
    }

    private List<String> run(ProxyCoordinator c, String... args) {
        return ProxyCommand.run(args, c, dir, logged::add, new ProxyCommand.Actions() {
            @Override public List<String> status() { return c.statusLines("t"); }
            @Override public void reofferToOnlinePlayers() { reoffers.incrementAndGet(); }
        });
    }

    @Test
    void status_printsTheCoordinatorStatus() throws IOException {
        ProxyCoordinator c = start("secret=k");
        assertEquals(c.statusLines("t"), run(c, "status"));
        assertEquals(c.statusLines("t"), run(c, "STATUS"));
    }

    @Test
    void unknownOrMissingSubcommand_printsUsage() throws IOException {
        ProxyCoordinator c = start("secret=k");
        assertTrue(run(c).get(0).startsWith("Usage: /pmproxy"));
        assertTrue(run(c, "nope").get(0).startsWith("Usage: /pmproxy"));
    }

    @Test
    void reload_rereadsTheFile_andReoffersAChangedPack() throws IOException {
        ProxyCoordinator c = start("secret=k", "url=https://a/1.zip");
        List<String> same = run(c, "reload");
        assertEquals("Reloaded config.properties.", same.get(0));
        assertEquals(0, reoffers.get());

        Files.writeString(dir.resolve(ProxySettings.FILE_NAME), "secret=k\nurl=https://a/2.zip\n");
        List<String> changed = run(c, "reload");
        assertEquals("https://a/2.zip", c.networkPack().url());
        assertEquals(1, reoffers.get());
        assertTrue(changed.stream().anyMatch(l -> l.contains("online players were offered it")), changed.toString());
    }

    @Test
    void reload_withoutResendOnUpdate_doesNotReoffer() throws IOException {
        ProxyCoordinator c = start("secret=k", "url=https://a/1.zip", "resend-on-update=false");
        Files.writeString(dir.resolve(ProxySettings.FILE_NAME),
                "secret=k\nurl=https://a/2.zip\nresend-on-update=false\n");
        List<String> lines = run(c, "reload");
        assertEquals(0, reoffers.get());
        assertTrue(lines.stream().anyMatch(l -> l.contains("next login")), lines.toString());
    }

    @Test
    void reload_reportsSettingWarnings() throws IOException {
        ProxyCoordinator c = start("secret=k");
        Files.writeString(dir.resolve(ProxySettings.FILE_NAME), "secret=\nmode=bogus\n");
        List<String> lines = run(c, "reload");
        assertTrue(lines.stream().anyMatch(l -> l.startsWith("Warning: unknown mode")), lines.toString());
        assertTrue(lines.stream().anyMatch(l -> l.contains("no secret is set")), lines.toString());
    }

    @Test
    void completion() {
        assertEquals(List.of("status", "reload"), ProxyCommand.complete(new String[0]));
        assertEquals(List.of("reload"), ProxyCommand.complete(new String[]{"re"}));
        assertEquals(List.of(), ProxyCommand.complete(new String[]{"status", "x"}));
    }
}
