package dev.local.sunwindowdemo.features.background;

import org.junit.Test;
import static org.junit.Assert.*;

public class BackgroundAccountPolicyTest {
    @Test public void tokenRenewalGetsABoundedBudgetAndForegroundChangeResetsIt() {
        var policy = new BackgroundAccountPolicy();
        for (int i = 0; i < 3; i++) assertFalse(policy.exhausted(10100, 10100, "ACCOUNT_TOKEN", 1, 1000 + i));
        assertTrue(policy.exhausted(10100, 10100, "ACCOUNT_TOKEN", 1, 1004));
        assertTrue(policy.exhausted(10100, 10100, "ACCOUNT_TOKEN", 1, 60000));
        assertFalse(policy.exhausted(10100, 10100, "ACCOUNT_TOKEN", 1, 61000));
        assertFalse(policy.exhausted(10101, 10100, "ACCOUNT_TOKEN", 1, 61001));
        assertFalse(policy.exhausted(10100, 10100, "ACCOUNT_TOKEN", 2, 61002));
    }

    @Test public void loginChooserForegroundTokensAndUnknownOperationsStayNative() {
        assertTrue(BackgroundAccountPolicy.restrictable("ACCOUNT_TOKEN", false, false, true));
        assertFalse(BackgroundAccountPolicy.restrictable("ACCOUNT_TOKEN", false, true, true));
        assertFalse(BackgroundAccountPolicy.restrictable("ACCOUNT_TOKEN", true, false, true));
        assertTrue(BackgroundAccountPolicy.restrictable("ACCOUNT_FEATURES", false, true, false));
        assertFalse(BackgroundAccountPolicy.restrictable("ACCOUNT_FEATURES", false, true, true));
        assertFalse(BackgroundAccountPolicy.restrictable("ACCOUNT_LOGIN", false, false, false));
        assertFalse(BackgroundAccountPolicy.restrictable("ACCOUNT_UNKNOWN", false, false, false));
        assertTrue(BackgroundAccountPolicy.restrictable("ACCOUNT_ADD", false, false, false));
        assertFalse(BackgroundAccountPolicy.restrictable("ACCOUNT_ADD", true, false, false));
        assertFalse(BackgroundAccountPolicy.restrictable("ACCOUNT_ADD", false, true, false));
        assertFalse(BackgroundAccountPolicy.restrictable("ACCOUNT_ADD", false, false, true));
    }
}
