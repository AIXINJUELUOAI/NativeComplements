package dev.local.sunwindowdemo.features.minusone;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.Application;
import android.app.KeyguardManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ActivityInfo;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.SurfaceControl;
import android.view.VelocityTracker;
import dev.local.sunwindowdemo.core.LauncherTargets;
import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.WeakHashMap;
import java.util.function.Consumer;

/** Input handoff for the Pixel Launcher 907 TaskFragment host on CP2A. */
final class MinusOneGestures {
    private static final String OVERLAY = LauncherTargets.PIXEL + ".overlay.TaskFragmentOverlayManager";
    private static final int SWIPE_FINISHED = 1;
    private static final int SWIPE_UP_TO_OVERVIEW = 4;
    private static final int SWIPE_FORCED_FINISH = 8;
    private static final int SWIPE_DRAGGING = 16;
    private static final long WAKE_CHECK_DELAY_MS = 250;

    private final Access nativeHost;
    private final Application app;
    private final Consumer<String> note;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final WeakHashMap<Object, PointerStream> streams = new WeakHashMap<>();
    private final WeakHashMap<Activity, Boolean> focusWatched = new WeakHashMap<>();
    private WeakReference<Activity> launcher = new WeakReference<>(null);
    private boolean wakeCheckPending;
    private long sleepAt;

    private MinusOneGestures(Access nativeHost, Application app, Consumer<String> note) {
        this.nativeHost = nativeHost;
        this.app = app;
        this.note = note;
    }

    static void install(XposedModule module, ClassLoader loader, Application app, Consumer<String> note) {
        var hooks = new ArrayList<XposedInterface.HookHandle>();
        try {
            var host = new MinusOneGestures(new Access(loader), app, note);
            hooks.add(module.hook(host.nativeHost.workspaceMotion)
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                        host.onWorkspaceMotion(chain.getThisObject(), (MotionEvent) chain.getArg(0));
                        return chain.proceed();
                    }));
            hooks.add(module.hook(host.nativeHost.swipeMotion)
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                        return host.acceptMotion(chain.getThisObject(), (MotionEvent) chain.getArg(0))
                                ? chain.proceed() : null;
                    }));
            hooks.add(module.hook(host.nativeHost.prepareSwipeEnd)
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                        Object session = chain.getThisObject();
                        var stream = host.streams.get(session);
                        boolean wasLocked = stream != null && host.nativeHost.hasFlag(session, SWIPE_FORCED_FINISH);
                        Object result = chain.proceed();
                        if (stream != null && !wasLocked && host.nativeHost.hasFlag(session, SWIPE_FORCED_FINISH)) {
                            stream.settlingLocked = true;
                        }
                        return result;
                    }));
            for (var forced : new Method[]{host.nativeHost.forceEnd, host.nativeHost.swipeUp}) {
                hooks.add(module.hook(forced).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .intercept(chain -> {
                            var stream = host.streams.get(chain.getThisObject());
                            if (stream != null) stream.settlingLocked = false;
                            return chain.proceed();
                        }));
            }
            host.watchScreen();
            note.accept("MINUS_ONE_GESTURES_READY");
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            for (var hook : hooks) hook.unhook();
            note.accept("MINUS_ONE_GESTURES_UNAVAILABLE " + unavailable.getClass().getSimpleName());
        }
    }

    private void onWorkspaceMotion(Object manager, MotionEvent event) throws ReflectiveOperationException {
        if (event.getActionMasked() != MotionEvent.ACTION_DOWN || !nativeHost.owns(manager)) return;
        Object session = nativeHost.session.get(manager);
        var stream = streams.get(session);
        if (stream == null || !stream.canResume(event.getDownTime())
                || !nativeHost.canResume(session, stream.settlingLocked)) return;
        // A closing swipe may have received its last DOWN from the overlay input monitor.
        // A fresh workspace DOWN can resume it before the monitor moves back to the desktop.
        nativeHost.monitorRelaying.setBoolean(manager, false);
    }

    private boolean acceptMotion(Object session, MotionEvent event) throws ReflectiveOperationException {
        Object manager = nativeHost.sessionCallbacks.get(session);
        if (!nativeHost.owns(manager) || nativeHost.session.get(manager) != session) return true;
        var stream = streams.computeIfAbsent(session, unused -> new PointerStream());
        long downTime = event.getDownTime();
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN -> {
                if (stream.isDuplicateDown(downTime)) return false;
                if (stream.canResume(downTime) && nativeHost.canResume(session, stream.settlingLocked)) {
                    // The native settling lock is safe to interrupt before it finishes the session.
                    // Programmatic closes and overview gestures retain their native input lock.
                    if (stream.settlingLocked) nativeHost.releaseSettlingLock(session);
                    ((VelocityTracker) nativeHost.velocity.get(session)).clear();
                    nativeHost.flingVelocity.set(session, null);
                }
                stream.begin(downTime);
            }
            case MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> stream.finish(downTime);
            default -> { }
        }
        return true;
    }

    private void watchScreen() {
        var filter = new IntentFilter(Intent.ACTION_SCREEN_OFF);
        filter.addAction(Intent.ACTION_SCREEN_ON);
        filter.addAction(Intent.ACTION_USER_PRESENT);
        app.registerReceiver(new BroadcastReceiver() {
            @Override public void onReceive(Context context, Intent intent) {
                if (Intent.ACTION_SCREEN_OFF.equals(intent.getAction())) {
                    wakeCheckPending = true;
                    sleepAt = SystemClock.uptimeMillis();
                    cancelSwipeOnSleep();
                } else {
                    scheduleWakeCheck(launcher.get());
                }
            }
        }, filter, Context.RECEIVER_NOT_EXPORTED);
        app.registerActivityLifecycleCallbacks(new Application.ActivityLifecycleCallbacks() {
            @Override public void onActivityResumed(Activity activity) {
                if (!nativeHost.launcherType.isInstance(activity)) return;
                launcher = new WeakReference<>(activity);
                if (focusWatched.put(activity, true) == null) {
                    activity.getWindow().getDecorView().getViewTreeObserver()
                            .addOnWindowFocusChangeListener(focused -> {
                                if (focused) scheduleWakeCheck(activity);
                            });
                }
                scheduleWakeCheck(activity);
            }
            @Override public void onActivityCreated(Activity activity, Bundle state) { }
            @Override public void onActivityStarted(Activity activity) { }
            @Override public void onActivityPaused(Activity activity) { }
            @Override public void onActivityStopped(Activity activity) { }
            @Override public void onActivitySaveInstanceState(Activity activity, Bundle state) { }
            @Override public void onActivityDestroyed(Activity activity) { }
        });
    }

    private void cancelSwipeOnSleep() {
        Activity activity = launcher.get();
        if (activity == null || activity.isDestroyed() || activity.isFinishing()) return;
        try {
            Object manager = nativeHost.launcherManager.get(activity);
            if (!nativeHost.owns(manager)) return;
            Object session = nativeHost.session.get(manager);
            if (session != null && !nativeHost.hasFlag(session, SWIPE_FINISHED)) {
                nativeHost.hide.invoke(manager, 0);
            }
        } catch (ReflectiveOperationException | RuntimeException unavailable) {
            note.accept("MINUS_ONE_SLEEP_CLEANUP_UNAVAILABLE " + unavailable.getClass().getSimpleName());
        }
    }

    private void scheduleWakeCheck(Activity activity) {
        if (!wakeCheckPending || activity == null || activity.isDestroyed()) return;
        main.postDelayed(() -> recoverAfterWake(activity), WAKE_CHECK_DELAY_MS);
    }

    private void recoverAfterWake(Activity activity) {
        if (!wakeCheckPending || activity != launcher.get()
                || activity.isDestroyed() || activity.isFinishing() || !app.getSystemService(PowerManager.class).isInteractive()
                || app.getSystemService(KeyguardManager.class).isKeyguardLocked()) return;
        try {
            Object manager = nativeHost.launcherManager.get(activity);
            if (!nativeHost.owns(manager)) {
                wakeCheckPending = false;
                return;
            }
            if (!activity.hasWindowFocus() && !(nativeHost.isFeedVisible(manager) && isTopTask(activity))) return;
            wakeCheckPending = false;
            // Let the native organizer finish a valid transition. Rebuild a stale desktop input path.
            Object input = nativeHost.inputManager.get(manager);
            Object session = nativeHost.session.get(manager);
            boolean transitioning = nativeHost.inputTransition.getBoolean(input);
            var homeSurface = (SurfaceControl) nativeHost.homeSurface.get(input);
            boolean missingInput = nativeHost.inputMonitor.get(input) == null
                    || homeSurface == null || !homeSurface.isValid();
            boolean stuckHandoff = nativeHost.inputReparentPending.getBoolean(input)
                    || transitioning || session != null && nativeHost.hasFlag(session, SWIPE_FINISHED);
            if (missingInput || stuckHandoff) {
                // Don't rebuild if a fresh gesture began after wake.
                var pointer = streams.get(session);
                if (pointer != null && pointer.activeSince(sleepAt)
                        && !nativeHost.hasFlag(session, SWIPE_FINISHED)) return;
                nativeHost.recreate.invoke(activity);
                note.accept("MINUS_ONE_INPUT_RECOVERED");
            }
        } catch (ReflectiveOperationException | RuntimeException unavailable) {
            note.accept("MINUS_ONE_WAKE_RECOVERY_UNAVAILABLE " + unavailable.getClass().getSimpleName());
        }
    }

    @SuppressWarnings("deprecation") // Match the Pixel Launcher host's foreground-task API.
    private boolean isTopTask(Activity activity) {
        var tasks = app.getSystemService(ActivityManager.class).getRunningTasks(1);
        return !tasks.isEmpty() && tasks.get(0).taskId == activity.getTaskId();
    }

    static final class PointerStream {
        private long downTime = -1;
        private boolean active;
        private boolean settlingLocked;

        boolean isDuplicateDown(long time) { return time <= downTime; }
        // The overlay edge can synthesize a release with a different downTime. The host's
        // animation state, checked by both callers, determines whether the earlier swipe settled.
        boolean canResume(long time) { return downTime >= 0 && time > downTime; }
        boolean activeSince(long time) { return active && downTime >= time; }

        void begin(long time) {
            downTime = time;
            active = true;
            settlingLocked = false;
        }

        void finish(long time) {
            if (time == downTime) active = false;
        }
    }

    private static final class Access {
        final Class<?> overlayType, launcherType;
        final Field target, destroyed, launcherManager, session, sessionCallbacks, monitorRelaying, velocity,
                flingVelocity, animated, inputManager, inputMonitor, inputTransition, inputReparentPending,
                homeSurface, swipeFlags, fragmentInfo;
        final Method workspaceMotion, swipeMotion, prepareSwipeEnd, forceEnd, swipeUp, flag, isAnimating,
                hide, recreate, fragmentVisible;

        Access(ClassLoader loader) throws ReflectiveOperationException {
            overlayType = Class.forName(OVERLAY, false, loader);
            launcherType = Class.forName(LauncherTargets.PIXEL + ".NexusLauncherActivity", false, loader)
                    .asSubclass(Activity.class);
            var launcherBase = Class.forName("com.android.launcher3.Launcher", false, loader);
            target = field(overlayType, "k", ActivityInfo.class);
            destroyed = field(overlayType, "n", boolean.class);
            launcherManager = field(launcherBase, "mOverlayManager", overlayType.getSuperclass());
            var sessionType = Class.forName("f7.w", false, loader);
            session = field(overlayType, "s", sessionType);
            sessionCallbacks = field(sessionType, "f", Class.forName(
                    "com.android.systemui.plugins.shared.LauncherOverlayManager$LauncherOverlayCallbacks", false, loader));
            monitorRelaying = field(overlayType, "v", boolean.class);
            velocity = field(sessionType, "i", VelocityTracker.class);
            flingVelocity = field(sessionType, "x", Float.class);
            swipeFlags = field(sessionType, "A", int.class);
            var floatType = Class.forName("com.android.launcher3.anim.AnimatedFloat", false, loader);
            animated = field(sessionType, "o", floatType);
            var inputType = Class.forName("f7.g", false, loader);
            inputManager = field(overlayType, "u", inputType);
            inputMonitor = field(inputType, "c", Class.forName(
                    "com.android.systemui.shared.system.InputMonitorCompat", false, loader));
            inputTransition = field(inputType, "e", boolean.class);
            inputReparentPending = field(inputType, "g", boolean.class);
            homeSurface = field(inputType, "h", SurfaceControl.class);
            var fragment = Class.forName("android.window.TaskFragmentInfo", false, loader);
            fragmentInfo = field(overlayType, "p", fragment);
            fragmentVisible = fragment.getMethod("isVisible");
            workspaceMotion = overlayType.getDeclaredMethod("onOverlayMotionEvent", MotionEvent.class, float.class);
            swipeMotion = sessionType.getDeclaredMethod("g", MotionEvent.class);
            prepareSwipeEnd = sessionType.getDeclaredMethod("i");
            forceEnd = sessionType.getDeclaredMethod("d", int.class, boolean.class);
            swipeUp = sessionType.getDeclaredMethod("onSwipeUp", boolean.class, android.graphics.PointF.class);
            flag = sessionType.getDeclaredMethod("e", int.class);
            isAnimating = floatType.getMethod("isAnimating");
            hide = overlayType.getDeclaredMethod("hideOverlay", int.class);
            recreate = launcherType.getMethod("recreateOverlay");
        }

        boolean owns(Object manager) throws IllegalAccessException {
            return overlayType.isInstance(manager) && !destroyed.getBoolean(manager)
                    && LauncherMinusOne.isOurOverlay((ActivityInfo) target.get(manager));
        }

        boolean hasFlag(Object swipe, int mask) throws ReflectiveOperationException {
            return (boolean) flag.invoke(swipe, mask);
        }

        boolean isFeedVisible(Object manager) throws ReflectiveOperationException {
            Object info = fragmentInfo.get(manager);
            return info != null && (boolean) fragmentVisible.invoke(info);
        }

        boolean canResume(Object swipe, boolean settlingLocked) throws ReflectiveOperationException {
            int blocked = SWIPE_FINISHED | SWIPE_UP_TO_OVERVIEW;
            if (!settlingLocked) blocked |= SWIPE_FORCED_FINISH;
            return !hasFlag(swipe, blocked)
                    && hasFlag(swipe, SWIPE_DRAGGING) && (boolean) isAnimating.invoke(animated.get(swipe));
        }

        void releaseSettlingLock(Object swipe) throws IllegalAccessException {
            swipeFlags.setInt(swipe, swipeFlags.getInt(swipe) & ~SWIPE_FORCED_FINISH);
        }

        private static Field field(Class<?> owner, String name, Class<?> type) throws ReflectiveOperationException {
            var field = owner.getDeclaredField(name);
            if (field.getType() != type) throw new NoSuchFieldException(owner.getName() + "." + name);
            field.setAccessible(true);
            return field;
        }
    }
}
