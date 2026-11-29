package dev.local.sunwindowdemo.features.manualhbm;

import org.junit.Test;
import static org.junit.Assert.*;

public class ManualHbmTest {
    private static final class Controller {
        private boolean mHbmControllerIsEnabled=true, mIsTimeAvailable=true, supported=true;
        private boolean mIsAutoBrightnessEnabled, mIsBlockedByLowPowerMode, mIsHdrLayerPresent;
        private boolean deviceSupportsHbm(){return supported;}
    }
    @Test public void manualLeaseKeepsNativeDisplayAndHdrGuards()throws Exception {
        var controller=new Controller();
        var gates=ManualHbmModule.NativeHbm.resolve(Controller.class);
        assertTrue(gates.allowsManual(controller));
        controller.mIsHdrLayerPresent=true;assertFalse(gates.allowsManual(controller));controller.mIsHdrLayerPresent=false;
        controller.mIsTimeAvailable=false;assertFalse(gates.allowsManual(controller));controller.mIsTimeAvailable=true;
        controller.mIsAutoBrightnessEnabled=true;assertFalse(gates.allowsManual(controller));controller.mIsAutoBrightnessEnabled=false;
        controller.mIsBlockedByLowPowerMode=true;assertFalse(gates.allowsManual(controller));controller.mIsBlockedByLowPowerMode=false;
        controller.supported=false;assertFalse(gates.allowsManual(controller));controller.supported=true;
        controller.mHbmControllerIsEnabled=false;assertFalse(gates.allowsManual(controller));
    }
}
