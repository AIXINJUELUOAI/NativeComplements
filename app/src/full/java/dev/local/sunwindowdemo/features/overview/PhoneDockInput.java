package dev.local.sunwindowdemo.features.overview;

import android.app.KeyguardManager;
import android.graphics.Rect;
import android.graphics.Region;
import android.view.View;
import android.view.WindowInsets;
import java.lang.reflect.Field;
import java.lang.reflect.Method;

/** During return to HOME the stock touch region only contains nav buttons. Add only
 * visible app icons, not the whole (possibly fullscreen) taskbar input window. */
final class PhoneDockInput {
    static void install(ClassLoader cl, PhoneTaskbarMotion motion) throws ReflectiveOperationException {
        var listener = Reflect.load("com.android.launcher3.taskbar.TaskbarDragLayer$$ExternalSyntheticLambda0", cl);
        var info = Reflect.load("android.view.ViewTreeObserver$InternalInsetsInfo", cl);
        Field region = Reflect.field(info, "touchableRegion");
        Field layer = Reflect.field(listener, "a");
        var ctx = Reflect.load("com.android.launcher3.taskbar.TaskbarActivityContext", cl);
        Method getControllers = ctx.getMethod("getControllers");
        var holder = getControllers.getReturnType();
        Field insets = Reflect.field(holder, "taskbarInsetsController");
        Field debug = Reflect.field(insets.getType(), "debugTouchableRegion");
        Field reason = Reflect.field(debug.getType(), "lastSetTouchableReason");
        Field ui = Reflect.field(holder, "uiController");
        var launcherUi = Reflect.load("com.android.launcher3.taskbar.LauncherTaskbarUIController", cl);
        Field state = Reflect.field(launcherUi, "mTaskbarLauncherStateController");
        Field launcherState = Reflect.field(state.getType(), "mLauncherState");
        Object home = Reflect.field(launcherState.getType(), "NORMAL").get(null);
        Field vc = Reflect.field(holder, "taskbarViewController");
        Method icons = vc.getType().getMethod("getAllAppIcons");
        Rect cell = new Rect(); int[] origin = new int[2];
        LauncherHooks.hook(listener.getDeclaredMethod("onComputeInternalInsets", info), new LauncherHooks.Callback() {
            @Override protected void after(Call c) throws Throwable {
                if (c.hasThrowable()) return;
                View root = (View) layer.get(c.thisObject);
                if (root == null || !root.isShown() || !ctx.isInstance(root.getContext())) return;
                Object h = getControllers.invoke(root.getContext());
                if (h == null || insets.get(h) == null || !"Taskbar is not touchable".equals(reason.get(debug.get(insets.get(h))))) return;
                Object controller = ui.get(h);
                if (!launcherUi.isInstance(controller) || launcherState.get(state.get(controller)) != home || !motion.isPhone(h)) return;
                WindowInsets wi = root.getRootWindowInsets();
                KeyguardManager kg = root.getContext().getSystemService(KeyguardManager.class);
                if (wi == null || wi.isVisible(WindowInsets.Type.ime()) || kg == null || kg.isKeyguardLocked()) return;
                Region touch = (Region) region.get(c.args[0]);
                root.getRootView().getLocationInWindow(origin);
                for (View icon : (View[]) icons.invoke(vc.get(h))) {
                    if (icon.getWindowToken() != root.getWindowToken() || !icon.isShown() || !icon.isEnabled() || !icon.isClickable()) continue;
                    float alpha = 1f;
                    for (View v=icon; v!=null; v=v.getParent() instanceof View parent ? parent : null) alpha *= v.getAlpha();
                    if (alpha < .05f || !icon.getGlobalVisibleRect(cell)) continue;
                    cell.offset(origin[0], origin[1]);
                    touch.op(cell, Region.Op.UNION);
                }
            }
        });
    }
}
