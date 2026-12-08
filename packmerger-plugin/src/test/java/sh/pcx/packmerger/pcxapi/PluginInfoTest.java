package sh.pcx.packmerger.pcxapi;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** Reading the answer of {@code GET /v1/plugins/<id>}, with the example from the service's API.md. */
class PluginInfoTest {

    static final String EXAMPLE = """
            {
              "name": "xLifesteal",
              "latest": "1.2.0",
              "latest_url": "https://www.spigotmc.org/resources/xlifesteal.1/updates",
              "latest_notes": "Folia support and a faster heart shop.",
              "announcements": [
                {
                  "id": "storage-bug-2026-12",
                  "level": "warning",
                  "text": "1.1.0 to 1.1.2 can lose hearts on MySQL. Update to 1.1.3.",
                  "url": "https://example.com/xlifesteal/1.1.3",
                  "from": "2026-12-01T00:00:00Z",
                  "until": "2027-01-01T00:00:00Z",
                  "min_version": "1.1.0",
                  "max_version": "1.1.2"
                },
                { "id": "everyone", "level": "critical", "text": "Read this.", "future_field": 1 }
              ],
              "compatibility": {
                "minecraft": { "1.20.5-1.21.11": "1.0.0", "26.1": "1.1.0", "26.3": "1.2.0" },
                "notes": "Folia from 1.2.0."
              },
              "unsafe_versions": [
                { "range": ">=1.1.0 <1.1.3", "reason": "can lose hearts on MySQL", "fixed_in": "1.1.3" }
              ],
              "changelog": [
                { "version": "1.2.0", "date": "2026-12-05", "notes": ["Folia support.", "Faster heart shop."] },
                { "version": "1.1.3", "date": "2026-11-20", "notes": ["Fixed heart loss on MySQL."] }
              ],
              "something_new": {"ignored": true}
            }
            """;

    @Test
    void theDocumentedExampleIsReadInFull() {
        PluginInfo info = PluginInfo.parse(EXAMPLE);
        assertEquals("xLifesteal", info.name());
        assertEquals("1.2.0", info.latest());
        assertEquals("https://www.spigotmc.org/resources/xlifesteal.1/updates", info.latestUrl());
        assertEquals(2, info.announcements().size());
        assertEquals(PluginInfo.Level.WARNING, info.announcements().get(0).level());
        assertEquals(PluginInfo.Level.CRITICAL, info.announcements().get(1).level());
        assertEquals("Folia from 1.2.0.", info.compatibilityNotes());
        assertEquals(List.of("Folia support.", "Faster heart shop."), info.changelog().get(0).notes());
        assertEquals("2026-11-20", info.changelog().get(1).date());
    }

    @Test
    void announcementsAreFilteredByTheRunningVersion() {
        PluginInfo info = PluginInfo.parse(EXAMPLE);
        assertEquals(List.of("storage-bug-2026-12", "everyone"),
                info.announcementsFor("1.1.1").stream().map(PluginInfo.Announcement::id).toList());
        assertEquals(List.of("everyone"),
                info.announcementsFor("1.2.0").stream().map(PluginInfo.Announcement::id).toList());
    }

    @Test
    void theMinecraftVersionNamesTheReleaseItNeeds() {
        PluginInfo info = PluginInfo.parse(EXAMPLE);
        assertEquals(Optional.of("1.2.0"), info.requiredFor("26.3"));
        assertEquals(Optional.of("1.2.0"), info.requiredFor("26.3.1"));
        assertEquals(Optional.of("1.0.0"), info.requiredFor("1.21.4"));
        assertEquals(Optional.empty(), info.requiredFor("1.19.4"));
    }

    @Test
    void anUnsafeVersionIsFoundWithItsFix() {
        PluginInfo info = PluginInfo.parse(EXAMPLE);
        assertEquals("1.1.3", info.unsafeFor("1.1.2").orElseThrow().fixedIn());
        assertTrue(info.unsafeFor("1.1.3").isEmpty());
        assertTrue(info.newerThan("1.1.3"));
        assertFalse(info.newerThan("1.2.0"));
    }

    @Test
    void theOldLatestOnlyAnswerStillReadsWithEmptyLists() {
        PluginInfo info = PluginInfo.parse("{\"name\":\"X\",\"latest\":\"1.0.0\",\"latest_url\":\"\",\"latest_notes\":\"\"}");
        assertNull(info.latestUrl());
        assertNull(info.latestNotes());
        assertTrue(info.announcements().isEmpty() && info.minecraft().isEmpty() && info.unsafe().isEmpty()
                && info.changelog().isEmpty());
    }

    @Test
    void anAnswerWithoutALatestVersionOrNotAnObjectIsRefused() {
        assertThrows(IllegalArgumentException.class, () -> PluginInfo.parse("{\"name\":\"X\"}"));
        assertThrows(IllegalArgumentException.class, () -> PluginInfo.parse("[]"));
        assertThrows(IllegalArgumentException.class, () -> PluginInfo.parse("{\"error\":{\"code\":\"not_found\"}}"));
    }
}
