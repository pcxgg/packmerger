package sh.pcx.packmerger.platform.spigot;

import org.junit.jupiter.api.Test;

import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class SpigotPlatformTest {

    @Test
    void minecraftVersionComesFromTheBukkitVersion() {
        assertEquals("1.21.4", SpigotPlatform.minecraftVersion("1.21.4-R0.1-SNAPSHOT"));
        assertEquals("26.3", SpigotPlatform.minecraftVersion("26.3-R0.1-SNAPSHOT"));
        assertEquals("1.21.4", SpigotPlatform.minecraftVersion("1.21.4"));
    }

    @Test
    void asyncDelaysBecomeWholeTicksOfAtLeastOne() {
        assertEquals(20, SpigotScheduler.ticks(1, TimeUnit.SECONDS));
        assertEquals(1200, SpigotScheduler.ticks(1, TimeUnit.MINUTES));
        assertEquals(1, SpigotScheduler.ticks(0, TimeUnit.SECONDS));
        assertEquals(1, SpigotScheduler.ticks(10, TimeUnit.MILLISECONDS));
        assertEquals(2, SpigotScheduler.ticks(51, TimeUnit.MILLISECONDS));
    }

    @Test
    void stoppingOnceThePluginIsDisabledOrTheJvmShutsDown() {
        assertFalse(SpigotPlatform.stopping(true, () -> false));
        assertTrue(SpigotPlatform.stopping(false, () -> false), "PackMerger is being disabled");
        assertTrue(SpigotPlatform.stopping(true, () -> true), "the JVM runs its shutdown hooks");
        assertFalse(SpigotPlatform.jvmShuttingDown(), "a running test JVM is not shutting down");
    }
}
