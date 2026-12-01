package dev.local.sunwindowdemo.features.minusone;

import android.graphics.RectF;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public class LauncherMinusOneTest {
    @Test public void readsWorkspaceProfileFromEitherLauncherAbi() throws ReflectiveOperationException {
        Object expected = new Object();
        var stock = new Object() { private final Object workspaceProfile = expected; };
        var legacy = new Object() { private Object getWorkspaceProfile() { return expected; } };
        assertSame(expected, LauncherMinusOne.workspaceProfile(stock));
        assertSame(expected, LauncherMinusOne.workspaceProfile(legacy));
    }

    @Test public void topShadowRemainsWholeOnDesktopAndHandsOffOnlyTheCoveredWidth() {
        var original = new RectF(0, 0, 1200, 200);
        for (boolean rtl : new boolean[]{false, true}) {
            for (float progress : new float[]{0, .01f, .5f, 1, .5f, .01f, 0}) {
                var bounds = new RectF(original);
                LauncherMinusOne.limitTopShadow(bounds, progress, rtl);
                assertEquals(rtl ? 0 : 1200 * progress, bounds.left, .01f);
                assertEquals(rtl ? 1200 * (1 - progress) : 1200, bounds.right, .01f);
                assertEquals(original.top, bounds.top, .01f);
                assertEquals(original.bottom, bounds.bottom, .01f);
            }
        }
    }
}
