package dev.local.sunwindowdemo.features.overview;

import android.util.Log;
import android.view.InputDevice;
import android.view.MotionEvent;
import io.github.libxposed.api.XposedInterface;
import java.util.WeakHashMap;

/** Do not prewarm recents or request a standalone tablet taskbar reveal on a fresh phone touch. */
final class PhoneTaskbarPreview {
    private record Touch(Object activityConsumer, Object proxy) {}

    static void install(XposedInterface api, ClassLoader cl, RecentsDock.PhoneTaskbarLayout layout)
            throws ReflectiveOperationException {
        var wrapper = Reflect.load("com.android.quickstep.inputconsumers.TaskbarUnstashInputConsumer", cl);
        var other = Reflect.load("com.android.quickstep.inputconsumers.OtherActivityInputConsumer", cl);
        var proxyField = Reflect.field(wrapper, "mTaskbarApiProxy");
        var context = Reflect.field(proxyField.getType(), "taskbarActivityContext");
        var controllers = Reflect.field(context.getType(), "mControllers");
        var stash = Reflect.field(controllers.getType(), "taskbarStashController");
        var flags = Reflect.field(stash.getType(), "mState");
        var ui = Reflect.field(wrapper, "mTaskbarUiState");
        var stashed = Reflect.field(ui.getType(), "isTaskbarStashed");
        var drawerOpen = Reflect.field(ui.getType(), "isTaskbarAllAppsOpen");
        var transientBar = Reflect.field(wrapper, "mIsTransientTaskbar");
        var find = wrapper.getMethod("getInputConsumerOfClass", Class.class);
        var passed = Reflect.field(other, "mPassedWindowMoveSlop");
        var trackpad = Reflect.field(wrapper, "mGestureState");
        var isTrackpad = trackpad.getType().getMethod("isTrackpadGesture");
        var defer = other.getDeclaredMethod("needDeferDown");
        var swipe = proxyField.getType().getDeclaredMethod("onSwipeToUnstashTaskbar", boolean.class);
        var dispatch = wrapper.getDeclaredMethod("onMotionEvent", MotionEvent.class);
        var otherDispatch = other.getDeclaredMethod("onMotionEvent", MotionEvent.class);
        var switched = wrapper.getDeclaredMethod("onConsumerAboutToBeSwitched");

        // InputConsumer dispatch is serialized. Only change decisions inside the matching
        // native dispatch; don't drop, synthesize or replay any pointer or cancellation event.
        var streams = new WeakHashMap<Object, Touch>();
        var active = new ThreadLocal<Touch>();
        api.hook(defer).intercept(chain -> {
            Touch t = active.get();
            if (t != null && t.activityConsumer == chain.getThisObject()) return true;
            return chain.proceed();
        });
        api.hook(swipe).intercept(chain -> {
            Touch t = active.get();
            if (t != null && t.proxy == chain.getThisObject() && Boolean.TRUE.equals(chain.getArg(0))) return null;
            return chain.proceed();
        });
        api.deoptimize(otherDispatch);
        api.deoptimize(dispatch);
        api.hook(switched).intercept(chain -> {
            streams.remove(chain.getThisObject());
            return chain.proceed();
        });
        api.hook(dispatch).intercept(chain -> {
            var ev = (MotionEvent) chain.getArg(0);
            Object owner = chain.getThisObject();
            int action = ev.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                streams.remove(owner);
                Object proxy = proxyField.get(owner), state = ui.get(owner);
                if (proxy != null && state != null && ev.isFromSource(InputDevice.SOURCE_TOUCHSCREEN)
                        && ev.getToolType(0) == MotionEvent.TOOL_TYPE_FINGER && transientBar.getBoolean(owner)
                        && stashed.getBoolean(state) && !drawerOpen.getBoolean(state)
                        && Boolean.FALSE.equals(isTrackpad.invoke(trackpad.get(owner)))) {
                    Object ctx = context.get(proxy);
                    if (ctx != null && layout.phoneProperties(ctx) != null) {
                        Object holder = controllers.get(ctx);
                        Object sc = holder == null ? null : stash.get(holder);
                        Object consumer = find.invoke(owner, other);
                        // IN_APP + STASHED_IN_APP_AUTO. Continuing a previous recents transition
                        // starts with passed slop; deferring that stream would break quick-switch.
                        if (consumer != null && !passed.getBoolean(consumer) && sc != null
                                && (flags.getLong(sc) & 257L) == 257L) streams.put(owner, new Touch(consumer, proxy));
                    }
                }
            }
            Touch t = streams.get(owner);
            if (t == null) return chain.proceed();
            Touch previous = active.get();
            active.set(t);
            try { return chain.proceed(); }
            finally {
                if (previous == null) active.remove(); else active.set(previous);
                if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) streams.remove(owner);
            }
        });
        api.log(Log.INFO, "NCOverviewTaskbar", "Phone taskbar preview guard ready (native deferred down)");
    }
}
