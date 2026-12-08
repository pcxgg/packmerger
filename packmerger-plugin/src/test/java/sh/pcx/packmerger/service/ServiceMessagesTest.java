package sh.pcx.packmerger.service;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import sh.pcx.packmerger.config.ServiceSettings;
import sh.pcx.packmerger.pcxapi.PluginInfo;
import sh.pcx.packmerger.pcxapi.PluginLog;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Every notice an admin can be sent on join has its message, using only the placeholders it is given. */
class ServiceMessagesTest {

    @TempDir
    Path folder;

    static YamlConfiguration messages() throws Exception {
        try (InputStream in = ServiceMessagesTest.class.getClassLoader().getResourceAsStream("messages_en.yml")) {
            return YamlConfiguration.loadConfiguration(new InputStreamReader(in, StandardCharsets.UTF_8));
        }
    }

    static List<String> placeholders(String template) {
        List<String> out = new ArrayList<>();
        Matcher matcher = Pattern.compile("\\{([a-z]+)}").matcher(template);
        while (matcher.find()) {
            out.add(matcher.group(1));
        }
        return out.stream().distinct().sorted().toList();
    }

    @Test
    void everyJoinNoticeHasItsMessage() throws Exception {
        YamlConfiguration messages = messages();
        PluginInfo everything = PluginInfo.parse("""
                {"latest": "9.0.0", "latest_url": "https://example.org",
                 "announcements": [{"id": "a", "level": "info", "text": "t"},
                                   {"id": "b", "level": "critical", "text": "t"}],
                 "compatibility": {"minecraft": {"26.3": "9.0.0"}},
                 "unsafe_versions": [{"range": "<2.0.0", "reason": "r"}]}
                """);
        PluginInfo fixed = PluginInfo.parse("""
                {"latest": "9.0.0", "unsafe_versions": [{"range": "<2.0.0", "reason": "r", "fixed_in": "2.0.0"}]}
                """);
        List<ServiceNotices.Notice> notices = new ArrayList<>();
        ServiceNotices first = new ServiceNotices(PluginLog.NONE, () -> ServiceSettings.DEFAULTS, "1.4.0", "26.3",
                folder);
        first.handle(everything);
        notices.addAll(first.forJoin(UUID.randomUUID()));
        ServiceNotices second = new ServiceNotices(PluginLog.NONE, () -> ServiceSettings.DEFAULTS, "1.4.0", "26.3",
                folder);
        second.handle(fixed);
        notices.addAll(second.forJoin(UUID.randomUUID()));

        assertEquals(List.of("service-incompatible", "service-unsafe-unfixed", "update-available",
                        "service-announcement", "service-announcement-critical", "service-unsafe", "update-available"),
                notices.stream().map(ServiceNotices.Notice::key).toList());
        for (ServiceNotices.Notice notice : notices) {
            String template = messages.getString(notice.key());
            assertNotNull(template, notice.key());
            assertTrue(notice.placeholders().keySet().containsAll(placeholders(template)),
                    notice.key() + " uses a placeholder it is not given");
            assertTrue(placeholders(template).contains("url"), notice.key() + " links somewhere");
            assertFalse(template.contains("<" + "url>"), "PackMerger's placeholders are {name}: " + notice.key());
        }
    }
}
