package dev.local.sunwindowdemo.features.overviewactions;

import static dev.local.sunwindowdemo.core.ReflectiveAccess.field;
import static dev.local.sunwindowdemo.core.ReflectiveAccess.method;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.AnimatorSet;
import android.animation.ValueAnimator;
import android.os.Looper;
import android.util.Log;
import android.view.View;
import android.view.animation.LinearInterpolator;
import io.github.libxposed.api.XposedInterface;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.function.Consumer;

/** Fades the native action row and Clear All button during the app-to-overview gesture. */
final class PhoneOverviewActions {
    private static final String LAUNCHER = "com.android.launcher3.";
    private static final String TAG = "NCOverviewActions";
    // Match the home-to-overview duration on Pixel Launcher 907.
    private static final long FADE_IN_MS = 380;
    private static final long FADE_OUT_MS = 150;
    private static final LinearInterpolator LINEAR = new LinearInterpolator();
    private static final Consumer<Float> NO_ALPHA_UPDATE = alpha -> {};

    private final XposedInterface api;
    private final Method getContainer, getProfile, getVisibility, getFullscreen, updateAlpha, setClearAllAlpha;
    private final Field properties, phone, landscape, actions, clearAll, fullscreenProgress;
    private final Field alphaCallback, alphaValue;
    private final Object overviewState, backgroundState, noAnimSetter, recentsTarget;
    private Fade current;

    private PhoneOverviewActions(XposedInterface api, ClassLoader loader) throws ReflectiveOperationException {
        this.api = api;
        Class<?> recents = load("com.android.quickstep.views.RecentsView", loader);
        getContainer = method(recents, "getContainer");
        getProfile = load("com.android.quickstep.views.RecentsViewContainer", loader).getMethod("getDeviceProfile");
        properties = field(load(LAUNCHER + "DeviceProfile", loader), "mDeviceProperties");
        phone = field(properties.getType(), "isPhone");
        landscape = field(properties.getType(), "isLandscape");
        actions = field(recents, "mActionsView");
        clearAll = field(recents, "mClearAllButton");
        fullscreenProgress = field(recents, "mFullscreenProgress");
        getVisibility = method(actions.getType(), "getVisibilityAlpha");
        getFullscreen = method(actions.getType(), "getFullscreenAlpha");
        setClearAllAlpha = method(clearAll.getType(), "setVisibilityAlpha", float.class);
        Class<?> animatedFloat = load(LAUNCHER + "anim.AnimatedFloat", loader);
        updateAlpha = method(animatedFloat, "updateValue", float.class);
        alphaCallback = field(animatedFloat, "mUpdateCallback");
        alphaValue = field(animatedFloat, "value");
        Class<?> state = load(LAUNCHER + "LauncherState", loader);
        overviewState = field(state, "OVERVIEW").get(null);
        backgroundState = field(state, "BACKGROUND_APP").get(null);
        noAnimSetter = field(load(LAUNCHER + "anim.PropertySetter", loader), "NO_ANIM_PROPERTY_SETTER").get(null);
        recentsTarget = field(load("com.android.quickstep.GestureState$GestureEndTarget", loader), "RECENTS").get(null);
    }

    static void install(XposedInterface api, ClassLoader loader) throws ReflectiveOperationException {
        var fade = new PhoneOverviewActions(api, loader);
        Class<?> recents = load("com.android.quickstep.views.RecentsView", loader);
        Class<?> launcherRecents = load("com.android.quickstep.views.LauncherRecentsView", loader);
        Class<?> handler = load("com.android.quickstep.AbsSwipeUpHandler", loader);
        Class<?> pauseListener = load("com.android.quickstep.AbsSwipeUpHandler$2", loader);
        Class<?> pauseDetector = load("com.android.quickstep.util.MotionPauseDetector", loader);
        Class<?> stateController = load(LAUNCHER + "uioverrides.RecentsViewStateController", loader);
        Method gestureStart = method(recents, "onGestureAnimationStart",
                load("com.android.wm.shell.shared.GroupedTaskInfo", loader));
        Method gestureEnd = method(recents, "onGestureAnimationEnd");
        Method animateIn = method(recents, "animateActionsViewIn");
        Method prepareEnd = method(recents, "onPrepareGestureEndAnimation", AnimatorSet.class,
                fade.recentsTarget.getClass(),
                load("[Lcom.android.quickstep.RemoteTargetGluer$RemoteTargetHandle;", loader), boolean.class);
        Method pauseChanged = method(pauseListener, "onMotionPauseChanged", boolean.class);
        Field listenerOwner = field(pauseListener, "this$0");
        Field handlerRecents = field(handler, "mRecentsView");
        Method setAlphas = method(stateController, "setAlphas", load(LAUNCHER + "LauncherState", loader),
                load(LAUNCHER + "anim.PropertySetter", loader), load(LAUNCHER + "states.StateAnimationConfig", loader));

        // Deoptimize callers that may inline the hooked methods.
        api.deoptimize(gestureEnd);
        deoptimize(api, launcherRecents, "onGestureAnimationEnd");
        deoptimize(api, stateController, "setState");
        deoptimize(api, stateController, "setStateWithAnimation");
        deoptimize(api, handler, "animateToProgressInternal");
        deoptimize(api, pauseDetector, "updatePaused");

        var hooks = new ArrayList<XposedInterface.HookHandle>();
        try {
            hooks.add(hook(api, gestureStart, chain -> {
                Object result = chain.proceed();
                if (Looper.myLooper() != Looper.getMainLooper()) return result;
                if (fade.current != null) fade.current.release(true);
                Object view = chain.getThisObject();
                if (fade.isPhonePortrait(view) && fade.actions.get(view) != null) {
                    fade.current = fade.new Fade((View) view);
                }
                return result;
            }));
            hooks.add(hook(api, pauseChanged, chain -> {
                Object result = chain.proceed();
                Fade active = fade.current;
                if (active == null || active.endTargetKnown) return result;
                Object owner = listenerOwner.get(chain.getThisObject());
                if (owner != null && handlerRecents.get(owner) == active.recents) {
                    active.animateTo((Boolean) chain.getArg(0));
                }
                return result;
            }));
            hooks.add(hook(api, prepareEnd, chain -> {
                Fade active = fade.current;
                if (active != null && active.recents == chain.getThisObject()) {
                    active.endTargetKnown = true;
                    active.animateTo(chain.getArg(1) == fade.recentsTarget);
                }
                return chain.proceed();
            }));
            hooks.add(hook(api, animateIn, chain -> {
                Fade active = fade.current;
                // Skip the native restart of the action fade while this gesture owns it.
                return active != null && active.recents == chain.getThisObject() ? null : chain.proceed();
            }));
            hooks.add(hook(api, gestureEnd, chain -> {
                Object result = chain.proceed();
                Fade active = fade.current;
                if (active != null && active.recents == chain.getThisObject()) {
                    active.gestureEnded = true;
                    if (active.endTargetKnown) active.releaseIfSettled();
                    else active.release(true);
                }
                return result;
            }));
            hooks.add(hook(api, setAlphas, chain -> {
                Object result = chain.proceed();
                Fade active = fade.current;
                if (active == null) return result;
                Object state = chain.getArg(0);
                if (state == fade.backgroundState
                        || (state == fade.overviewState && chain.getArg(1) == fade.noAnimSetter)) {
                    // Native immediate state changes would otherwise snap the alpha mid-fade.
                    active.nativeVisibility = fade.alphaValue.getFloat(active.visibility);
                    active.applySafely();
                } else {
                    active.release(false);
                }
                return result;
            }));
        } catch (RuntimeException | LinkageError unavailable) {
            for (var hook : hooks) {
                try {
                    hook.unhook();
                } catch (RuntimeException | LinkageError cleanupFailure) {
                    unavailable.addSuppressed(cleanupFailure);
                }
            }
            throw unavailable;
        }
    }

    private static XposedInterface.HookHandle hook(XposedInterface api, Method target, XposedInterface.Hooker hooker) {
        return api.hook(target).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(hooker);
    }

    private static Class<?> load(String name, ClassLoader loader) throws ClassNotFoundException {
        return Class.forName(name, false, loader);
    }

    private static void deoptimize(XposedInterface api, Class<?> owner, String name) {
        for (Method method : owner.getDeclaredMethods()) {
            if (method.getName().equals(name)) api.deoptimize(method);
        }
    }

    private boolean isPhonePortrait(Object recents) throws ReflectiveOperationException {
        Object container = getContainer.invoke(recents);
        if (container == null) return false;
        Object profile = getProfile.invoke(container);
        Object device = profile == null ? null : properties.get(profile);
        return device != null && phone.getBoolean(device) && !landscape.getBoolean(device);
    }

    private final class Fade implements View.OnAttachStateChangeListener {
        final View recents;
        final Object visibility, fullscreen, clearAllButton;
        final Consumer<Float> fullscreenCallback;
        boolean endTargetKnown, gestureEnded;
        float value, target, nativeVisibility;
        ValueAnimator animator;

        @SuppressWarnings("unchecked")
        Fade(View recents) throws ReflectiveOperationException {
            this.recents = recents;
            Object actionsView = actions.get(recents);
            visibility = getVisibility.invoke(actionsView);
            fullscreen = getFullscreen.invoke(actionsView);
            clearAllButton = clearAll.get(recents);
            nativeVisibility = alphaValue.getFloat(visibility);
            fullscreenCallback = (Consumer<Float>) alphaCallback.get(fullscreen);
            try {
                apply();
                updateAlpha.invoke(fullscreen, 1f);
                // Native keeps writing the fullscreen alpha as the card shrinks.
                alphaCallback.set(fullscreen, NO_ALPHA_UPDATE);
                recents.addOnAttachStateChangeListener(this);
            } catch (ReflectiveOperationException | RuntimeException e) {
                restoreNative(true);
                throw e;
            }
        }

        void animateTo(boolean show) {
            float destination = show ? 1f : 0f;
            if (destination == target && (animator != null || value == target)) return;
            target = destination;
            stopAnimator();
            long duration = Math.round((show ? FADE_IN_MS : FADE_OUT_MS) * Math.abs(target - value));
            if (duration == 0) {
                value = target;
                applySafely();
                releaseIfSettled();
                return;
            }
            ValueAnimator fade = ValueAnimator.ofFloat(value, target);
            fade.setDuration(duration);
            fade.setInterpolator(LINEAR);
            fade.addUpdateListener(animation -> {
                value = (Float) animation.getAnimatedValue();
                applySafely();
            });
            fade.addListener(new AnimatorListenerAdapter() {
                @Override public void onAnimationEnd(Animator animation) {
                    if (animator != animation) return;
                    animator = null;
                    releaseIfSettled();
                }
            });
            animator = fade;
            fade.start();
        }

        private void apply() throws ReflectiveOperationException {
            updateAlpha.invoke(visibility, value);
            if (clearAllButton != null) setClearAllAlpha.invoke(clearAllButton, value);
        }

        private void applySafely() {
            try {
                apply();
            } catch (ReflectiveOperationException | RuntimeException unavailable) {
                api.log(Log.WARN, TAG, "Could not update overview action alpha", unavailable);
                release(true);
            }
        }

        void releaseIfSettled() {
            if (gestureEnded && animator == null) release(false);
        }

        void release(boolean restoreVisibility) {
            if (current != this) return;
            current = null;
            stopAnimator();
            recents.removeOnAttachStateChangeListener(this);
            restoreNative(restoreVisibility);
        }

        private void restoreNative(boolean restoreVisibility) {
            try {
                alphaCallback.set(fullscreen, fullscreenCallback);
                // RecentsView maps fullscreen progress 0..0.1 to action alpha 1..0.
                float progress = fullscreenProgress.getFloat(recents);
                float alpha = Math.max(0f, Math.min(1f, 1f - progress / 0.1f));
                alphaValue.setFloat(fullscreen, alpha);
                if (fullscreenCallback != null) fullscreenCallback.accept(alpha);
                if (restoreVisibility) {
                    value = nativeVisibility;
                    apply();
                }
            } catch (ReflectiveOperationException | RuntimeException unavailable) {
                api.log(Log.WARN, TAG, "Could not restore native overview action alpha", unavailable);
            }
        }

        private void stopAnimator() {
            ValueAnimator running = animator;
            animator = null;
            if (running != null) running.cancel();
        }

        @Override public void onViewAttachedToWindow(View view) {}

        @Override public void onViewDetachedFromWindow(View view) { release(true); }
    }
}
