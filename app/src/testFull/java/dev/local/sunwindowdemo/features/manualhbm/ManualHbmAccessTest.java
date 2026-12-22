package dev.local.sunwindowdemo.features.manualhbm;

import org.junit.Test;
import static org.junit.Assert.*;

public class ManualHbmAccessTest {
    @Test public void losControllerPreservesBudgetAndNativeProtection() throws Exception {
        var controller = new LosController();
        var limits = ManualHbmAccess.limits(LosController.class);
        assertTrue(limits.supported(controller));
        assertTrue(limits.eligible(controller));
        controller.mIsHdrLayerPresent = true;
        assertFalse(limits.eligible(controller));
        controller.mIsHdrLayerPresent = false;
        controller.mIsTimeAvailable = false;
        assertFalse(limits.eligible(controller));
    }

    @Test public void qpr2ReadsItsRealStateAndStillRequiresControllerSupport() throws Exception {
        var controller = new Qpr2Controller();
        var limits = ManualHbmAccess.limits(Qpr2Controller.class);
        assertTrue(limits.eligible(controller));
        controller.mState.lowPower = true;
        assertFalse(limits.eligible(controller));
        controller.mState.lowPower = false;
        controller.mState.automatic = true;
        assertFalse(limits.eligible(controller));
        controller.mHbmControllerIsEnabled = false;
        assertFalse(limits.supported(controller));
        assertThrows(NoSuchFieldException.class, () -> ManualHbmAccess.limits(IncompleteController.class));
    }

    static final class LosController {
        private final boolean mHbmControllerIsEnabled = true;
        private boolean mIsAutoBrightnessEnabled, mIsBlockedByLowPowerMode, mIsHdrLayerPresent;
        private boolean mIsTimeAvailable = true;
        boolean deviceSupportsHbm() { return true; }
    }

    static final class Qpr2Controller {
        private boolean mHbmControllerIsEnabled = true;
        private final State mState = new State();
        boolean deviceSupportsHbm() { return mState != null; }
    }

    static final class State {
        private boolean automatic, lowPower;
        boolean isAutoBrightnessEnabled() { return automatic; }
        boolean isTimeAvailable() { return true; }
        boolean isBlockedByLowPowerMode() { return lowPower; }
        boolean isHdrLayerPresent() { return false; }
    }

    static final class IncompleteController { boolean deviceSupportsHbm() { return true; } }
}
