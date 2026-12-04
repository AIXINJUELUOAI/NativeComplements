package dev.local.sunwindowdemo.features.navbar;

import android.app.Activity;
import android.content.res.Resources;
import android.graphics.Insets;
import android.graphics.Matrix;
import android.graphics.PixelFormat;
import android.graphics.Point;
import android.os.Looper;
import android.view.SurfaceControl;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import dev.local.sunwindowdemo.core.ReflectiveAccess;
import java.lang.reflect.Array;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36, manifest = Config.NONE)
public class NavbarShadeVisibilityTest {
    private final int nav = WindowInsets.Type.navigationBars();
    private final Point position = new Point(0, 820);
    private final List<Object> transactions = new ArrayList<>();
    private ActivityController<Activity> activity;
    private View root;
    private WindowInsetsController controller;
    private NavbarHost host;
    private SurfaceControl leash;
    private int mode = 2;

    @Before public void attachShade() throws Exception {
        activity = Robolectric.buildActivity(Activity.class).setup();
        Activity owner = activity.get();
        Resources base = owner.getResources();
        int modeId = base.getIdentifier("config_navBarInteractionMode", "integer", "android");
        assertNotEquals(0, modeId);
        Resources overlay = new Resources(base.getAssets(), base.getDisplayMetrics(), base.getConfiguration()) {
            @Override public int getInteger(int id) { return id == modeId ? mode : super.getInteger(id); }
        };
        root = new View(owner) {
            @Override public Resources getResources() { return overlay; }
        };
        int type = WindowManager.LayoutParams.class.getField("TYPE_NOTIFICATION_SHADE").getInt(null);
        owner.getWindowManager().addView(root, new WindowManager.LayoutParams(400, 900, type,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT));
        shadowOf(Looper.getMainLooper()).idle();
        controller = root.getWindowInsetsController();
        assertNotNull(controller);
        Class<?> consumer = Class.forName("android.view.InsetsSourceConsumer");
        host = new NavbarHost(NavbarImmersiveTest.Bar.class, Class.forName("android.view.InsetsFrameProvider"));
        ReflectiveAccess.field(NavbarHost.class, "shadeVisibility").set(host,
                new NavbarShadeVisibility(controller.getClass(), consumer));
        leash = new SurfaceControl.Builder().setName("test navigation control").build();
    }

    @After public void detachShade() {
        if (root != null && root.isAttachedToWindow()) activity.get().getWindowManager().removeViewImmediate(root);
        if (leash != null) leash.release();
        if (activity != null) activity.close();
    }

    private void control(WindowInsetsController owner, int index, int type, Insets hint, SurfaceControl surface)
            throws Exception {
        int id = (int) Class.forName("android.view.InsetsSource")
                .getMethod("createId", Object.class, int.class, int.class).invoke(null, this, index, type);
        Object consumer = owner.getClass().getMethod("getSourceConsumer", int.class, int.class)
                .invoke(owner, id, type);
        var field = ReflectiveAccess.field(consumer.getClass(), "mSourceControl");
        field.set(consumer, field.getType().getConstructor(int.class, int.class, SurfaceControl.class,
                boolean.class, Point.class, Insets.class).newInstance(id, type, surface, true, position, hint));
        var applier = ReflectiveAccess.field(consumer.getClass(), "mSurfaceParamsApplier");
        Class<?> api = applier.getType();
        applier.set(consumer, Proxy.newProxyInstance(api.getClassLoader(), new Class<?>[]{api},
                (proxy, method, args) -> {
                    assertEquals("applySurfaceParams", method.getName());
                    for (int i = 0; i < Array.getLength(args[0]); i++) transactions.add(Array.get(args[0], i));
                    return null;
                }));
    }

    private void request(boolean visible) throws Exception {
        controller.getClass().getMethod("setRequestedVisibleTypes", int.class, int.class)
                .invoke(controller, visible ? nav : 0, nav);
    }

    private void assertTransaction(boolean visible) throws Exception {
        assertEquals(1, transactions.size());
        Object params = transactions.remove(0);
        Class<?> type = params.getClass();
        assertSame(leash, type.getField("surface").get(params));
        assertEquals(visible, type.getField("visible").getBoolean(params));
        assertEquals(visible ? 1f : 0f, type.getField("alpha").getFloat(params), 0f);
        float[] origin = {0, 0};
        ((Matrix) type.getField("matrix").get(params)).mapPoints(origin);
        assertArrayEquals(new float[]{position.x, position.y}, origin, 0f);
    }

    @Test public void lateConfigHidesExistingControlAndWakeRestoresItsNativePosition() throws Exception {
        control(controller, 0, nav, Insets.NONE, leash);
        control(controller, 0, WindowInsets.Type.statusBars(), Insets.NONE, leash);
        control(controller, 0, WindowInsets.Type.ime(), Insets.NONE, leash);
        control(controller, 1, nav, Insets.of(0, 0, 0, 24), leash);
        request(false);
        host.syncShadeVisibility(controller);
        assertTrue(transactions.isEmpty());
        host.applySettings(true, false, NavbarStore.DEFAULT_SIZE, NavbarStore.DEFAULT_OPACITY);
        assertTransaction(false);
        request(true);
        host.syncShadeVisibility(controller);
        assertTransaction(true);
        host.applySettings(false, false, NavbarStore.DEFAULT_SIZE, NavbarStore.DEFAULT_OPACITY);
        request(false);
        host.syncShadeVisibility(controller);
        assertTrue(transactions.isEmpty());
    }

    @Test public void requiresCurrentShadeControllerGestureModeAndALiveControl() throws Exception {
        control(controller, 0, nav, Insets.NONE, leash);
        mode = 0;
        host.applySettings(true, false, NavbarStore.DEFAULT_SIZE, NavbarStore.DEFAULT_OPACITY);
        request(false);
        host.syncShadeVisibility(controller);
        assertTrue(transactions.isEmpty());
        mode = 2;
        WindowInsetsController other = activity.get().getWindow().getInsetsController();
        control(other, 0, nav, Insets.NONE, leash);
        host.syncShadeVisibility(other);
        assertTrue(transactions.isEmpty());
        control(controller, 0, nav, Insets.NONE, null);
        host.syncShadeVisibility(controller);
        assertTrue(transactions.isEmpty());
        control(controller, 0, nav, Insets.NONE, leash);
        host.syncShadeVisibility(controller);
        assertTransaction(false);
    }

    @Test public void userAndResizeAnimationsKeepControlUntilANativeHideOrShow() throws Exception {
        host.applySettings(true, false, NavbarStore.DEFAULT_SIZE, NavbarStore.DEFAULT_OPACITY);
        control(controller, 0, nav, Insets.NONE, leash);
        Class<?> runnerType = Class.forName("android.view.InsetsAnimationControlRunner");
        Object runner = Proxy.newProxyInstance(runnerType.getClassLoader(), new Class<?>[]{runnerType},
                (proxy, method, args) -> {
                    assertEquals("controlsType", method.getName());
                    return (int) args[0] == nav;
                });
        var constructor = Class.forName("android.view.InsetsController$RunningAnimation")
                .getDeclaredConstructor(runnerType, int.class);
        constructor.setAccessible(true);
        @SuppressWarnings("unchecked")
        var running = (List<Object>) ReflectiveAccess.field(controller.getClass(), "mRunningAnimations").get(controller);
        for (String type : List.of("ANIMATION_TYPE_USER", "ANIMATION_TYPE_RESIZE",
                "ANIMATION_TYPE_HIDE", "ANIMATION_TYPE_SHOW")) {
            boolean visible = type.equals("ANIMATION_TYPE_SHOW");
            request(visible);
            Object animation = constructor.newInstance(runner, controller.getClass().getField(type).getInt(null));
            running.add(animation);
            try {
                host.syncShadeVisibility(controller);
                if (type.equals("ANIMATION_TYPE_HIDE") || visible) assertTransaction(visible);
                else assertTrue(transactions.isEmpty());
            } finally {
                running.remove(animation);
            }
        }
    }
}
