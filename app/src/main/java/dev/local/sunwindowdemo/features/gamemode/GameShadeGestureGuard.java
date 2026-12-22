package dev.local.sunwindowdemo.features.gamemode;

import android.content.Context;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import dev.local.sunwindowdemo.core.ReflectiveAccess;
import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/** Triple-swipe guard on SystemUI's external status-bar pull-down entry (non-immersive shade). */
public final class GameShadeGestureGuard {
    private static final int STATUS_BAR_STATE_SHADE = 0;
    private static final GameGestureGuardPolicy TOP_POLICY = new GameGestureGuardPolicy();
    private static volatile boolean active;

    private static long lastDownTime = Long.MIN_VALUE;
    private static long lastEventTime = Long.MIN_VALUE;
    private static int lastAction = -1;
    private static boolean lastSuppressed;

    private GameShadeGestureGuard() {}

    public static void setActive(boolean value) {
        if (!value && active) reset();
        active = value;
    }

    public static void grantTopGrace(long now) {
        TOP_POLICY.grantGrace(GameGestureGuardPolicy.Edge.TOP_BAR, now);
    }

    public static void reset() {
        TOP_POLICY.reset();
        synchronized (GameShadeGestureGuard.class) {
            lastDownTime = Long.MIN_VALUE;
            lastEventTime = Long.MIN_VALUE;
            lastAction = -1;
            lastSuppressed = false;
        }
    }

    public static void install(XposedModule module, ClassLoader loader, Consumer<String> note) {
        List<XposedInterface.HookHandle> handles = new ArrayList<>();
        try {
            Class<?> panel = Class.forName("com.android.systemui.shade.NotificationPanelViewController", false, loader);
            Method intercept = ReflectiveAccess.method(panel, "handleExternalInterceptTouch", MotionEvent.class);
            Method touch = ReflectiveAccess.method(panel, "handleExternalTouch", MotionEvent.class);
            Method collapsed = ReflectiveAccess.method(panel, "isFullyCollapsed");
            Field barState = ReflectiveAccess.field(panel, "mBarState");
            if (intercept.getReturnType() != boolean.class || touch.getReturnType() != boolean.class
                    || collapsed.getReturnType() != boolean.class || barState.getType() != int.class
                    || Modifier.isStatic(intercept.getModifiers()) || Modifier.isStatic(touch.getModifiers())) {
                throw new NoSuchMethodException("shade gesture guard signature mismatch");
            }
            Field viewField = null;
            try {
                Field candidate = ReflectiveAccess.field(panel, "mView");
                if (View.class.isAssignableFrom(candidate.getType())) viewField = candidate;
            } catch (NoSuchFieldException ignored) { }
            final Field panelView = viewField;
            for (Method target : new Method[]{intercept, touch}) {
                handles.add(module.hook(target).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                    if (!active) return chain.proceed();
                    Object owner = chain.getThisObject();
                    Object arg = chain.getArg(0);
                    if (!(arg instanceof MotionEvent event)) return chain.proceed();
                    if (barState.getInt(owner) != STATUS_BAR_STATE_SHADE
                            || !Boolean.TRUE.equals(collapsed.invoke(owner))) {
                        return chain.proceed();
                    }
                    if (!event.isFromSource(InputDevice.SOURCE_TOUCHSCREEN)
                            || event.getToolType(0) != MotionEvent.TOOL_TYPE_FINGER) {
                        return chain.proceed();
                    }
                    float slop = 24f;
                    float threshold = 64f;
                    if (panelView != null) {
                        Object v = panelView.get(owner);
                        if (v instanceof View view) {
                            Context context = view.getContext();
                            slop = ViewConfiguration.get(context).getScaledTouchSlop();
                            threshold = Math.max(slop, 24f * context.getResources().getDisplayMetrics().density);
                        }
                    }
                    if (shouldSuppress(event, slop, threshold)) {
                        return false;
                    }
                    return chain.proceed();
                }));
            }
            note.accept("GAME_SHADE_GUARD_READY");
        } catch (Throwable unavailable) {
            for (XposedInterface.HookHandle h : handles) try { h.unhook(); } catch (Throwable ignored) { }
            note.accept("GAME_SHADE_GUARD_UNAVAILABLE " + unavailable.getClass().getSimpleName());
        }
    }

    private static synchronized boolean shouldSuppress(MotionEvent event, float slop, float threshold) {
        long down = event.getDownTime();
        long time = event.getEventTime();
        int action = event.getActionMasked();
        if (down == lastDownTime && time == lastEventTime && action == lastAction) {
            return lastSuppressed;
        }
        boolean finger = event.isFromSource(InputDevice.SOURCE_TOUCHSCREEN)
                && event.getToolType(0) == MotionEvent.TOOL_TYPE_FINGER;
        boolean suppress = TOP_POLICY.onTouch(
                GameGestureGuardPolicy.Edge.TOP_BAR, action, event.getDeviceId(), down, time,
                event.getPointerCount(), finger, event.getRawX(), event.getRawY(), slop, threshold);
        lastDownTime = down;
        lastEventTime = time;
        lastAction = action;
        lastSuppressed = suppress;
        return suppress;
    }
}
