package sh.pcx.packmerger.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import sh.pcx.packmerger.config.ServiceSettings;
import sh.pcx.packmerger.pcxapi.PluginInfo;
import sh.pcx.packmerger.pcxapi.PluginLog;

/** What each answer of the PCX service turns into, in the console and on an admin's join. */
class ServiceNoticesTest {

    @TempDir
    Path folder;

    private final List<String> console = new CopyOnWriteArrayList<>();
    private final AtomicReference<ServiceSettings> settings = new AtomicReference<>(ServiceSettings.DEFAULTS);

    private final PluginLog log = new PluginLog() {
        @Override
        public void info(String message) {
            console.add("INFO " + message);
        }

        @Override
        public void warn(String message) {
            console.add("WARN " + message);
        }

        @Override
        public void debug(String message) {
        }
    };

    private ServiceNotices notices(String running) {
        return new ServiceNotices(log, settings::get, running, "26.3", folder);
    }

    private static PluginInfo info(String announcements) {
        return PluginInfo.parse("{\"latest\": \"1.2.0\", \"latest_url\": \"https://example.org/1.2.0\", "
                + "\"announcements\": [" + announcements + "], "
                + "\"compatibility\": {\"minecraft\": {\"26.3\": \"1.2.0\"}}, "
                + "\"unsafe_versions\": [{\"range\": \">=1.1.0 <1.1.3\", \"reason\": \"loses data\"}]}");
    }

    private static final String INFO = "{\"id\": \"tip\", \"level\": \"info\", \"text\": \"A tip.\"}";
    private static final String CRITICAL = "{\"id\": \"fire\", \"level\": \"critical\", \"text\": \"Update now.\"}";

    @Test
    void anAnswerIsLoggedOncePerStartEvenWhenTheCheckRepeats() {
        ServiceNotices notices = notices("1.1.1");
        notices.handle(info(INFO));
        notices.handle(info(INFO));

        assertEquals(List.of(
                "INFO PackMerger 1.2.0 is available (this server runs 1.1.1): https://example.org/1.2.0",
                "WARN PackMerger 1.1.1 does not support Minecraft 26.3; 1.2.0 or newer does. Update: "
                        + "https://example.org/1.2.0",
                "WARN PackMerger 1.1.1 has a known problem: loses data (no fix yet). https://docs.pcx.sh/packmerger/",
                "INFO [info] A tip."), console);
    }

    @Test
    void anAnnouncementIsShownOnceEverButACriticalOneOnEveryStart() throws Exception {
        notices("1.2.0").handle(info(INFO + "," + CRITICAL));
        assertEquals(List.of("INFO [info] A tip.", "WARN [critical] Update now."), console);
        assertEquals(List.of("tip"), Files.readAllLines(folder.resolve(ServiceNotices.SHOWN_FILE)));

        console.clear();
        notices("1.2.0").handle(info(INFO + "," + CRITICAL));
        assertEquals(List.of("WARN [critical] Update now."), console, "after a restart");
    }

    @Test
    void eachAdminSeesEachAnnouncementOnceAndTheWarningsOnEveryJoin() {
        ServiceNotices notices = notices("1.1.1");
        notices.handle(info(CRITICAL));
        UUID admin = UUID.randomUUID();

        List<String> first = notices.forJoin(admin).stream().map(ServiceNotices.Notice::key).toList();
        List<String> second = notices.forJoin(admin).stream().map(ServiceNotices.Notice::key).toList();

        assertEquals(List.of("service-incompatible", "service-unsafe-unfixed", "update-available",
                "service-announcement-critical"), first);
        assertEquals(List.of("service-incompatible", "service-unsafe-unfixed", "update-available"), second);
        assertEquals(4, notices.forJoin(UUID.randomUUID()).size(), "another admin is told too");
    }

    @Test
    void eachPartFollowsItsSwitch() {
        settings.set(new ServiceSettings(true, false, false, true, true, true, true));
        ServiceNotices notices = notices("1.1.1");
        notices.handle(info(INFO));

        assertTrue(console.stream().noneMatch(line -> line.contains("available") || line.contains("A tip")),
                console.toString());
        assertEquals(List.of("service-incompatible", "service-unsafe-unfixed"),
                notices.forJoin(UUID.randomUUID()).stream().map(ServiceNotices.Notice::key).toList());
    }

    @Test
    void nothingIsShownBeforeAnAnswerOrWhenAllIsWell() {
        ServiceNotices notices = notices("1.2.0");
        assertEquals(List.of(), notices.forJoin(UUID.randomUUID()));
        notices.handle(PluginInfo.parse("{\"latest\": \"1.2.0\"}"));
        assertEquals(List.of(), notices.forJoin(UUID.randomUUID()));
        assertEquals(List.of(), console);
    }
}
