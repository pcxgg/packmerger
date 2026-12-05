package sh.pcx.packmerger.upload;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class SelfHostPoolTest {

    @Test
    void poolHasAThreadPerDownloadSlotPlusSpares() {
        assertEquals(66, SelfHostProvider.poolSize(50));
        assertEquals(17, SelfHostProvider.poolSize(1));
    }

    @Test
    void unlimitedDownloadsGetACpuSizedPool() {
        assertTrue(SelfHostProvider.poolSize(0) >= 32);
    }
}
