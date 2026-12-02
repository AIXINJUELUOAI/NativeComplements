package dev.local.sunwindowdemo.features.background;

import org.junit.Test;
import static dev.local.sunwindowdemo.features.background.BackgroundIdleFreezeAccess.settledService;
import static org.junit.Assert.*;

public class BackgroundIdleFreezeAccessTest {
    @Test public void onlySettledOrdinaryServiceWithIntrinsicAdjProtectionIsEligible() {
        assertTrue(settledService(10, 500, 0, 1, 0x100, 500, 10500, 10000));
        assertTrue(settledService(10, 800, 0, 1, 0x110, 500, 10500, 10000));
        assertFalse(settledService(4, 500, 0, 1, 0x100, 500, 10500, 10000));
        assertFalse(settledService(10, 200, 0, 1, 0x100, 500, 10500, 10000));
        assertFalse(settledService(10, 500, 1, 1, 0x180, 500, 10500, 10000));
        assertFalse(settledService(10, 500, 0, 5, 0x100, 500, 10500, 10000));
        assertFalse(settledService(10, 500, 0, 1, 0x180, 500, 10500, 10000));
        assertFalse(settledService(10, 500, 0, 1, 0x100, 500, 10499, 10000));
        assertFalse(settledService(10, 500, 0, 1, 0x100, 0, 10500, 10000));
    }
}
