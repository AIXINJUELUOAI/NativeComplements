package dev.local.sunwindowdemo;

import android.app.ActivityManager;
import android.content.res.Configuration;
import android.graphics.Insets;
import android.graphics.Rect;
import android.view.WindowInsets;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.concurrent.ConcurrentHashMap;
import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35, manifest = Config.NONE)
public class WindowShellDecorGuardTest {
    public static final class FakeInsetsState {
        Insets ignoredCutout = Insets.NONE;
        Insets visibleStatus = Insets.NONE;
        Insets visibleNav = Insets.NONE;
        public Insets calculateInsets(Rect frame, Rect bounds, int types, boolean ignoreVisibility) {
            if (ignoreVisibility) {
                return (types & WindowInsets.Type.displayCutout()) != 0 ? ignoredCutout : Insets.NONE;
            }
            int top = (types & WindowInsets.Type.statusBars()) != 0 ? visibleStatus.top : 0;
            int bottom = (types & WindowInsets.Type.navigationBars()) != 0 ? visibleNav.bottom : 0;
            int left = (types & WindowInsets.Type.statusBars()) != 0 ? visibleStatus.left : 0;
            int right = (types & WindowInsets.Type.statusBars()) != 0 ? visibleStatus.right : 0;
            return Insets.of(left, top, right, bottom);
        }
    }

    public static final class FakeInsetsController {
        final FakeInsetsState state = new FakeInsetsState();
        public FakeInsetsState getRawInsetsState() { return state; }
    }

    public static final class FakeDisplay {
        final Rect bounds;
        final Configuration config = new Configuration();
        final FakeInsetsController controller = new FakeInsetsController();
        FakeDisplay(int width, int height, int densityDpi) {
            bounds = new Rect(0, 0, width, height);
            config.densityDpi = densityDpi;
        }
        public Rect getBounds() { return new Rect(bounds); }
        public Configuration getConfiguration() { return config; }
        public void getStableRect(Rect out) { out.set(bounds); }
        public FakeInsetsController getInsetsStateController() { return controller; }
    }

    @After public void cleanup() { SystemUiHost.setOwnedTasks(null); }

    @Test public void ownedTaskIdsToggleDecorSuppression() {
        ActivityManager.RunningTaskInfo owned = new ActivityManager.RunningTaskInfo();
        owned.taskId = 148;
        ActivityManager.RunningTaskInfo other = new ActivityManager.RunningTaskInfo();
        other.taskId = 200;
        assertFalse(WindowShellDecorGuard.shouldSuppress(owned));
        assertFalse(WindowShellDecorGuard.shouldSuppress(other));
        assertFalse(WindowShellDecorGuard.shouldSuppress(null));

        SystemUiHost.setOwnedTasks(new int[]{148});
        assertTrue(SystemUiHost.ownsTask(148));
        assertFalse(SystemUiHost.ownsTask(200));
        assertTrue(WindowShellDecorGuard.shouldSuppress(owned));
        assertFalse(WindowShellDecorGuard.shouldSuppress(other));

        // Restoring/clearing releases suppression so native tasks stay untouched.
        SystemUiHost.setOwnedTasks(null);
        assertFalse(WindowShellDecorGuard.shouldSuppress(owned));
        assertFalse(SystemUiHost.ownsTask(148));
    }

    @Test public void landscapeSafeAreaRespectsVisibleTabletBarsAndKeepsImmersivePhoneFull() throws Exception {
        Class<?> unsafe = Class.forName("sun.misc.Unsafe");
        Field singleton = unsafe.getDeclaredField("theUnsafe");
        singleton.setAccessible(true);
        FrameworkAccess a = (FrameworkAccess) unsafe.getMethod("allocateInstance", Class.class)
            .invoke(singleton.get(null), FrameworkAccess.class);
        for (String name : new String[]{"methods", "fields"}) {
            Field f = FrameworkAccess.class.getDeclaredField(name);
            f.setAccessible(true);
            f.set(a, new ConcurrentHashMap<>());
        }
        WindowEngine engine = new WindowEngine(a, msg -> {});
        Method safeArea = WindowEngine.class.getDeclaredMethod("safeArea", Object.class, boolean.class);
        safeArea.setAccessible(true);

        // Tab S9 landscape (2560x1600 @ 350dpi) with visible StatusBar (61px) and Taskbar (70px).
        FakeDisplay tablet = new FakeDisplay(2560, 1600, 350);
        tablet.controller.state.visibleStatus = Insets.of(0, 61, 0, 0);
        tablet.controller.state.visibleNav = Insets.of(0, 0, 0, 70);
        Rect tabletNormal = (Rect) safeArea.invoke(engine, tablet, true);
        Rect tabletMini = (Rect) safeArea.invoke(engine, tablet, false);
        assertEquals(new Rect(0, 61, 2560, 1530), tabletNormal);
        assertEquals(new Rect(0, 61, 2560, 1530), tabletMini);

        // Phone landscape (2400x1080 @ 420dpi) in immersive mode (hidden bars) keeps full height.
        FakeDisplay phone = new FakeDisplay(2400, 1080, 420);
        assertEquals(new Rect(0, 0, 2400, 1080), safeArea.invoke(engine, phone, false));

        // Phone landscape with visible status bar avoids status bar without reserving nav bar.
        phone.controller.state.visibleStatus = Insets.of(0, 80, 0, 0);
        phone.controller.state.visibleNav = Insets.of(0, 0, 0, 48);
        assertEquals(new Rect(0, 80, 2400, 1080), safeArea.invoke(engine, phone, true));
    }
}
