package dev.local.sunwindowdemo.features.overview;

import android.animation.ValueAnimator;
import android.graphics.PointF;
import android.util.Log;
import android.view.View;
import android.view.ViewTreeObserver;
import android.view.animation.Interpolator;
import io.github.libxposed.api.XposedInterface;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.Map;
import java.util.WeakHashMap;

/** Keep the phone navigation window off the moving app surface; pop once per overview gesture. */
final class PhoneOverviewGesture {
    private static final long IN_APP = 1L, AUTO_STASH = 256L; // TaskbarStashController, Pixel 907
    private final PhoneTaskbarMotion motion;
    private final Field container, interactorUi, listenerOwner, holders, views, taskbar, stash, flags;
    private final Field stateHolder, prevFlags, sharedState, wasStashedAuto;
    private final Method getInteractor, start, detach, pause, endTarget, cancel, remoteCancel, invalidate, setStashed;
    private final Method applyStash;
    private final Map<Object, Boolean> pendingAutoStash = new WeakHashMap<>();
    private final Object recents, home;
    private Flight current;

    PhoneOverviewGesture(ClassLoader cl, PhoneTaskbarMotion motion) throws ReflectiveOperationException {
        this.motion = motion;
        var handler = Reflect.load("com.android.quickstep.AbsSwipeUpHandler", cl);
        var controller = Reflect.load("com.android.quickstep.RecentsAnimationController", cl);
        var target = Reflect.load("com.android.quickstep.GestureState$GestureEndTarget", cl);
        recents = Reflect.field(target, "RECENTS").get(null);
        home = Reflect.field(target, "HOME").get(null);
        start = Reflect.method(handler, "onRecentsAnimationStart", controller,
                Reflect.load("com.android.quickstep.RecentsAnimationTargets", cl), Reflect.load("android.window.TransitionInfo", cl));
        detach = Reflect.method(controller, "detachNavigationBarFromApp", boolean.class);
        var listener = Reflect.load("com.android.quickstep.AbsSwipeUpHandler$2", cl);
        listenerOwner = Reflect.field(listener, "this$0");
        pause = Reflect.method(listener, "onMotionPauseDetected");
        endTarget = Reflect.method(handler, "animateToProgressInternal", float.class, float.class, long.class,
                Interpolator.class, target, PointF.class);
        cancel = Reflect.method(handler, "onGestureCancelled");
        remoteCancel = Reflect.method(handler, "onRecentsAnimationCanceled", HashMap.class);
        invalidate = Reflect.method(handler, "invalidateHandler");
        container = Reflect.field(handler, "mContainerInterface");
        getInteractor = Reflect.method(container.getType(), "getTaskbarInteractor");
        interactorUi = Reflect.field(getInteractor.getReturnType(), "taskbarUIController");
        holders = Reflect.field(interactorUi.getType(), "mControllers");
        views = Reflect.field(holders.getType(), "taskbarViewController");
        taskbar = Reflect.field(views.getType(), "mTaskbarView");
        stash = Reflect.field(holders.getType(), "taskbarStashController");
        flags = Reflect.field(stash.getType(), "mState");
        setStashed = Reflect.method(stash.getType(), "updateAndAnimateTransientTaskbar", boolean.class, boolean.class, boolean.class);
        applyStash = Reflect.method(stash.getType(), "createApplyStateAnimator", long.class);
        stateHolder = Reflect.field(stash.getType(), "mStatePropertyHolder");
        prevFlags = Reflect.field(stateHolder.getType(), "mPrevFlags");
        sharedState = Reflect.field(stash.getType(), "mTaskbarSharedState");
        wasStashedAuto = Reflect.field(sharedState.getType(), "taskbarWasStashedAuto");
    }

    void install(XposedInterface api) {
        LauncherHooks.hook(start, new LauncherHooks.Callback() {
            @Override protected void after(Call c) throws Throwable {
                if (c.hasThrowable() || !Reflect.onUiThread()) return;
                Object interactor = getInteractor.invoke(container.get(c.thisObject));
                if (interactor == null) return;
                Object holder = holders.get(interactorUi.get(interactor));
                if (!motion.isPhone(holder)) return;
                if (current != null) current.finish(!current.committed);
                Object vc = views.get(holder);
                View view = (View) taskbar.get(vc);
                if (view == null || !view.isAttachedToWindow()) return;
                current = new Flight(c.thisObject, vc, view, stash.get(holder), api);
                // Pixel normally waits until it knows the end target. That lets the whole
                // taskbar leash inherit the shrinking app's matrix while the finger is held.
                detach.invoke(c.args[0], false);
            }
        });
        LauncherHooks.hook(pause, new LauncherHooks.Callback() {
            @Override protected void before(Call c) throws Throwable {
                Flight f = current;
                if (f == null || f.handler.get() != listenerOwner.get(c.thisObject)) return;
                f.arm();
                // Let the native policy decide whether a transient taskbar can appear.
                // Never clear IME, app/system request, lock or small-screen stash flags.
                long state = flags.getLong(f.stashController);
                if ((state & 257L) == 257L) { // IN_APP | STASHED_IN_APP_AUTO, Pixel 907
                    setStashed.invoke(f.stashController, false, false, false);
                    f.unstashed = (flags.getLong(f.stashController) & 256L) == 0;
                }
            }
        });
        LauncherHooks.hook(endTarget, new LauncherHooks.Callback() {
            @Override protected void before(Call c) throws Throwable {
                Flight f = current;
                if (f == null || f.handler.get() != c.thisObject) return;
                if (c.args[4] == recents) { f.committed = true; f.arm(); }
                else f.finish(c.args[4] != home);
            }
        });
        LauncherHooks.Callback canceled = new LauncherHooks.Callback() {
            @Override protected void before(Call c) throws Throwable {
                Flight f = current;
                // RECENTS is only a proposed endpoint until the animation settles. A
                // screenshot/system cancellation can still abort it after endTarget ran.
                if (f != null && f.handler.get() == c.thisObject) f.finish(true);
            }
        };
        LauncherHooks.hook(cancel, canceled);
        LauncherHooks.hook(remoteCancel, canceled);
        LauncherHooks.hook(invalidate, new LauncherHooks.Callback() {
            @Override protected void after(Call c) throws Throwable {
                Flight f = current;
                if (f != null && f.handler.get() == c.thisObject) f.finish(!f.committed);
            }
        });
        api.deoptimize(invalidate);
        LauncherHooks.hook(applyStash, new LauncherHooks.Callback() {
            @Override protected void before(Call c) throws Throwable {
                Object controller = c.thisObject;
                if (pendingAutoStash.isEmpty() || !pendingAutoStash.containsKey(controller)) return;
                long state = flags.getLong(controller);
                // Native Launcher keeps AUTO set while it is in front, so restoring it whenever
                // IN_APP is clear changes nothing on screen. The launcher-to-app edge is the
                // fallback when no state was applied in between (e.g. straight from overview).
                if ((state & IN_APP) != 0
                        && (prevFlags.getLong(stateHolder.get(controller)) & IN_APP) != 0) return;
                pendingAutoStash.remove(controller);
                if ((state & AUTO_STASH) != 0) return;
                flags.setLong(controller, state | AUTO_STASH);
                Object shared = sharedState.get(controller);
                if (shared != null) wasStashedAuto.setBoolean(shared, true);
            }
        });
        api.log(Log.INFO, "NCOverviewTaskbar", "Overview stash ownership and cancellation cleanup ready");
    }

    private final class Flight implements ViewTreeObserver.OnPreDrawListener, View.OnAttachStateChangeListener {
        final WeakReference<Object> handler;
        final Object controller, stashController;
        final View view;
        final XposedInterface api;
        boolean pending, played, committed, unstashed, finished;
        ValueAnimator animation;
        final Runnable timeout = this::disarm;
        Flight(Object handler, Object controller, View view, Object stashController, XposedInterface api) {
            this.handler = new WeakReference<>(handler); this.controller = controller; this.view = view;
            this.stashController = stashController; this.api = api;
            view.addOnAttachStateChangeListener(this);
        }
        void arm() {
            if (finished || pending || played || !view.isAttachedToWindow()) return;
            pending = true;
            view.getViewTreeObserver().addOnPreDrawListener(this);
            view.postDelayed(timeout, (long) Math.min(12000, Math.max(1500, 1500 * ValueAnimator.getDurationScale())));
            view.postInvalidateOnAnimation();
        }
        void disarm() {
            if (pending && view.getViewTreeObserver().isAlive()) view.getViewTreeObserver().removeOnPreDrawListener(this);
            view.removeCallbacks(timeout);
            pending = false;
        }
        @Override public boolean onPreDraw() {
            if (!pending || !view.isShown() || view.getWindowVisibility() != View.VISIBLE) return true;
            for (View v = view; v != null; v = v.getParent() instanceof View p ? p : null)
                if (v.getAlpha() < .01f) return true;
            disarm(); played = true;
            animation = motion.startOverviewPop(api, controller, view);
            return true;
        }
        void finish(boolean restore) throws ReflectiveOperationException {
            if (finished) return;
            finished = true;
            if (current == this) current = null;
            disarm(); view.removeOnAttachStateChangeListener(this);
            // Successful overview may settle before the independent pop spring finishes.
            // Only aborted/detached flights need to cancel that self-cleaning animation.
            if (animation != null && (restore || !view.isAttachedToWindow())) animation.cancel();
            // Restore only the AUTO bit we cleared, without depending on IN_APP. Launcher
            // clears IN_APP while building the parallel gesture animation and sets it back
            // later; testing it here loses ownership and leaves the dock on the resumed app.
            if (restore && unstashed && view.isAttachedToWindow())
                setStashed.invoke(stashController, true, false, false);
            // HOME/RECENTS keep the AUTO bit cleared by design, and the restore above is a no-op
            // while taskbar autohide is suspended (e.g. a screenshot cancelling the gesture).
            // Launcher also skips the 5 s auto-hide alarm while it is in front, so nothing
            // native sets the bit again and the next app opens under a visible taskbar.
            if (unstashed && (flags.getLong(stashController) & AUTO_STASH) == 0)
                pendingAutoStash.put(stashController, Boolean.TRUE);
        }
        @Override public void onViewAttachedToWindow(View v) {}
        @Override public void onViewDetachedFromWindow(View v) {
            try { finish(false); } catch (ReflectiveOperationException e) { api.log(Log.WARN, "NCOverviewTaskbar", "Overview detach", e); }
        }
    }
}
