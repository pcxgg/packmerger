package sh.pcx.packmerger.distribution;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** distribution.enabled turns off the automatic sends, not /pm apply. */
class ApplyWithDistributionOffTest {

    @Test
    void automaticSendsFollowDistributionEnabled() {
        assertTrue(PackDistributor.sendAllowed(true, false));
        assertFalse(PackDistributor.sendAllowed(false, false));
    }

    @Test
    void pmApplySendsEvenWithDistributionOff() {
        assertTrue(PackDistributor.sendAllowed(false, true));
        assertTrue(PackDistributor.sendAllowed(true, true));
    }
}
