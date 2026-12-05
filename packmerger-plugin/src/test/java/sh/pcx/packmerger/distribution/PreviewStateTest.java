package sh.pcx.packmerger.distribution;

import org.junit.jupiter.api.Test;

import java.io.File;
import java.time.Instant;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class PreviewStateTest {

    private static PreviewState.Session session(String live, boolean failed) {
        return new PreviewState.Session(UUID.randomUUID(), "Admin", new File("candidate.zip"), "a".repeat(40),
                "http://host/pack.zip?variant=" + "a".repeat(40), live, failed, failed ? 2 : 0, 1, null, Instant.now());
    }

    @Test
    void oneSessionAtATime() {
        PreviewState state = new PreviewState();
        assertNull(state.current());
        PreviewState.Session first = session(null, false);
        PreviewState.Session second = session(null, false);
        assertNull(state.start(first));
        assertSame(first, state.start(second));
        assertFalse(state.takeIfCurrent(first));
        assertSame(second, state.current());
        assertTrue(state.takeIfCurrent(second));
        assertNull(state.current());
        assertNull(state.take());
    }

    @Test
    void confirmIsRefusedWhenAnotherPackWasPublished() {
        String live = "b".repeat(40);
        PreviewState.Session s = session(live, false);
        assertNull(PreviewState.confirmBlocker(s, live, true, true));
        assertNotNull(PreviewState.confirmBlocker(s, "c".repeat(40), true, true));
        assertNotNull(PreviewState.confirmBlocker(s, null, true, true));
        assertNull(PreviewState.confirmBlocker(session(null, false), null, true, false));
    }

    @Test
    void failedValidationFollowsRollbackRules() {
        PreviewState.Session s = session(null, true);
        assertTrue(PreviewState.confirmBlocker(s, null, true, true).contains("failed validation"));
        assertNull(PreviewState.confirmBlocker(s, null, false, true), "rollback off: ships like a merge would");
        assertNull(PreviewState.confirmBlocker(s, null, true, false), "nothing to roll back to");
    }
}
