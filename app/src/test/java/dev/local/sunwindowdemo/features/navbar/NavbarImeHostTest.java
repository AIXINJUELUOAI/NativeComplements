package dev.local.sunwindowdemo.features.navbar;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35, manifest = Config.NONE)
public class NavbarImeHostTest {
    public static class Binding { public int getCurDisplayId() { return 0; } }
    public static class User { public int mUserId; public Binding mBindingController = new Binding(); }
    public static class Service {
        public android.content.Context mContext;
        public int mCurrentImeUserId;
        public int getInputMethodNavButtonFlagsLocked(User user) { return 7; }
        public void sendOnNavButtonFlagsChangedLocked(User user) {}
    }

    @Test public void geometryReadsLiveDisplayInfoOnEveryRotationWithoutContextBounds() throws Exception {
        var context = org.robolectric.RuntimeEnvironment.getApplication();
        var manager = context.getSystemService(android.hardware.display.DisplayManager.class);
        var host = new NavbarImeHost(null, Service.class, User.class, Object.class);
        org.robolectric.shadows.ShadowDisplayManager.changeDisplay(0, "w400dp-h890dp-port");
        var display = manager.getDisplay(0);
        float density = context.getResources().getDisplayMetrics().density;
        assertEquals(new android.graphics.Point(Math.round(400*density), Math.round(890*density)), host.displaySize(display));
        org.robolectric.shadows.ShadowDisplayManager.changeDisplay(0, "w890dp-h400dp-land");
        assertEquals(new android.graphics.Point(Math.round(890*density), Math.round(400*density)), host.displaySize(display));
        org.robolectric.shadows.ShadowDisplayManager.changeDisplay(0, "w400dp-h890dp-port");
        assertEquals(new android.graphics.Point(Math.round(400*density), Math.round(890*density)), host.displaySize(display));
        assertEquals(new android.graphics.Point(), host.displaySize(null));
    }

    @Test public void navigationModeUsesPublishedSettingAndUnknownStaysNative() {
        var context = org.robolectric.RuntimeEnvironment.getApplication();
        android.provider.Settings.Secure.putString(context.getContentResolver(), "navigation_mode", null);
        assertEquals(-1, NavbarImeHost.readNavigationMode(context));
        for (int mode : new int[]{2, 0, 1, 2}) {
            android.provider.Settings.Secure.putInt(context.getContentResolver(), "navigation_mode", mode);
            assertEquals(mode, NavbarImeHost.readNavigationMode(context));
            assertEquals(mode == 2, NavbarImeHost.shouldHide(true, NavbarImeHost.readNavigationMode(context), 2670, 1200));
        }
    }

    @Test public void rotationAndDisablingRestoreCurrentNativeFlags() {
        int nativeFlags = 7 | 0x40;
        assertEquals(nativeFlags, apply(nativeFlags, true, 2, 1200, 2670));
        assertEquals(4 | 0x40, apply(nativeFlags, true, 2, 2670, 1200));
        assertEquals(nativeFlags, apply(nativeFlags, true, 2, 1200, 2670));
        assertEquals(nativeFlags, apply(nativeFlags, false, 2, 2670, 1200));
        // A new native switcher decision is used; no stale pre-rotation flags are replayed.
        assertEquals(1, apply(1, true, 2, 1200, 2670));
    }

    @Test public void navigationModeUnknownGeometryOtherUsersAndDisplaysStayNative() {
        for (int mode : new int[]{-1, 0, 1}) assertEquals(7, apply(7, true, mode, 2670, 1200));
        assertEquals(7, apply(7, true, 2, 1200, 1200));
        assertEquals(7, apply(7, true, 2, 1200, 0));
        assertEquals(7, NavbarImeHost.filteredFlags(7, true, 10, 0));
        assertEquals(7, NavbarImeHost.filteredFlags(7, true, 0, 1));
        assertEquals(7, NavbarImeHost.filteredFlags(7, true, 0, -1));
        assertEquals(0, NavbarImeHost.filteredFlags(0, true, 0, 0));
    }

    private static int apply(int flags, boolean enabled, int mode, int width, int height) {
        return NavbarImeHost.filteredFlags(flags, NavbarImeHost.shouldHide(enabled, mode, width, height), 0, 0);
    }
}
