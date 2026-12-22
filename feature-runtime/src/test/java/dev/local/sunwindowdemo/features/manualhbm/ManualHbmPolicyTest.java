package dev.local.sunwindowdemo.features.manualhbm;

import org.junit.Test;
import static org.junit.Assert.*;

public class ManualHbmPolicyTest {
    @Test public void expiresAtTheDeadlineAndKeepsNativeSafetyConditions() {
        assertTrue(ManualHbmPolicy.active(ManualHbmPolicy.SESSION_MS, ManualHbmPolicy.SESSION_MS - 1));
        assertFalse(ManualHbmPolicy.active(ManualHbmPolicy.SESSION_MS, ManualHbmPolicy.SESSION_MS));
        assertEquals(ManualHbmPolicy.Availability.OFF, ManualHbmPolicy.availability(true, true, false, false, 10));
        assertEquals(ManualHbmPolicy.Availability.PROTECTED, ManualHbmPolicy.availability(false, true, false, false, 80));
        assertEquals(ManualHbmPolicy.Availability.PROTECTED, ManualHbmPolicy.availability(true, false, false, false, 80));
        assertEquals(ManualHbmPolicy.Availability.PROTECTED, ManualHbmPolicy.availability(true, true, true, false, 80));
        assertEquals(ManualHbmPolicy.Availability.PROTECTED, ManualHbmPolicy.availability(true, true, false, true, 80));
        assertEquals(ManualHbmPolicy.Availability.PROTECTED, ManualHbmPolicy.availability(true, true, false, false, 9));
        assertEquals(ManualHbmPolicy.Availability.PROTECTED, ManualHbmPolicy.availability(true, true, false, false, Integer.MIN_VALUE));
    }
}
