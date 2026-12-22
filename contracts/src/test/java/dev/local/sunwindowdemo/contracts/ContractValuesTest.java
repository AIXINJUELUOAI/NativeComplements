package dev.local.sunwindowdemo.contracts;

import org.junit.Test;
import static org.junit.Assert.*;

public class ContractValuesTest {
    @Test public void managerLengthLimitDoesNotInvalidateExistingJournalKeys() {
        String key = "a." + "x".repeat(238);
        assertTrue(PackageNames.valid(key));
        assertFalse(PackageNames.valid(key + "y"));
        assertTrue(PackageNames.platformName(key + "y"));
        for (String invalid : new String[]{null, "", "single", "a..b", "a.b/", "a.b\n", "a.b."}) {
            assertFalse(PackageNames.valid(invalid));
            assertFalse(PackageNames.platformName(invalid));
        }
    }

    @Test public void invalidDismissRadiusCannotClaimTheGesture() {
        for (float factor : new float[]{0f, -1f, Float.NaN, Float.POSITIVE_INFINITY}) {
            assertFalse(HitTest.circle(0, 0, 40, 40, 20, 20, factor));
        }
        assertTrue(HitTest.circle(-10, -10, 10, 10, 10, 0, 1));
        assertFalse(HitTest.circle(-10, -10, 10, 10, 11, 0, 1));
    }
}
