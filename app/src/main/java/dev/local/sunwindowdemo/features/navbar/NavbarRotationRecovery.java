package dev.local.sunwindowdemo.features.navbar;

import android.app.KeyguardManager;
import android.content.Context;
import android.content.res.Configuration;
import android.hardware.display.DisplayManager;
import android.os.Handler;
import android.os.Looper;
import android.view.Display;
import android.view.InputEvent;
import android.view.MotionEvent;
import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;

/** Completes stale Quickstep rotation ownership through the launcher's own exit callback. */
final class NavbarRotationRecovery {
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Field rotations, animations, overview, inputGesture, defaultGesture;
    private final Field pendingAnimation, frozenTasks, helperDisplay, exitOverview, transformer;
    private final Method repositoryGet, overviewReady, containerGet, containerStarted;
    private final Method inputGet, animationRunning, activeRotation, displayRotation, startingRotation;
    private WeakReference<Object> handler = new WeakReference<>(null);
    private boolean touching;
    private String lastBlock;
    private XposedModule module;
    private final Runnable check = this::check;

    NavbarRotationRecovery(Class<?> handlerType, Class<?> helperType, Class<?> animationType,
                           Class<?> observerType, Class<?> containerType, Class<?> gestureType)
            throws ReflectiveOperationException {
        rotations = field(handlerType, "mRotationTouchHelperRepository");
        animations = field(handlerType, "mTaskAnimationManagerRepository");
        overview = field(handlerType, "mOverviewComponentObserver");
        repositoryGet = rotations.getType().getMethod("get", int.class);
        if (rotations.getType() != animations.getType()) throw new NoSuchFieldException("display repositories");
        overviewReady = overview.getType().getMethod("getIfReady");
        containerGet = observerType.getMethod("getContainerInterface", int.class);
        containerStarted = containerType.getMethod("isStarted");
        inputGet = handlerType.getDeclaredMethod("getInputResource", int.class);
        inputGet.setAccessible(true);
        inputGesture = field(inputGet.getReturnType(), "gestureState");
        defaultGesture = field(gestureType, "DEFAULT_STATE");
        pendingAnimation = field(animationType, "mRecentsAnimationStartPending");
        animationRunning = animationType.getMethod("isRecentsAnimationRunning");
        helperDisplay = field(helperType, "mDisplayId");
        frozenTasks = field(helperType, "mTaskListFrozen");
        exitOverview = field(helperType, "mExitOverviewRunnable");
        transformer = field(helperType, "mOrientationTouchTransformer");
        startingRotation = transformer.getType().getMethod("getQuickStepStartingRotation");
        activeRotation = helperType.getMethod("getCurrentActiveRotation");
        displayRotation = helperType.getMethod("getDisplayRotation");
        if (containerStarted.getReturnType() != boolean.class || animationRunning.getReturnType() != boolean.class
                || activeRotation.getReturnType() != int.class || displayRotation.getReturnType() != int.class
                || startingRotation.getReturnType() != int.class
                || pendingAnimation.getType() != boolean.class || frozenTasks.getType() != boolean.class
                || helperDisplay.getType() != int.class || exitOverview.getType() != Runnable.class)
            throw new NoSuchMethodException("Quickstep rotation recovery ABI");
    }

    // InputEvent's display ID is a system API used only inside the privileged launcher host.
    @android.annotation.SuppressLint("BlockedPrivateApi")
    static void install(XposedModule module, ClassLoader loader) {
        var hooks = new ArrayList<XposedInterface.HookHandle>();
        try {
            Class<?> handler = Class.forName("com.android.quickstep.TouchInteractionHandler", false, loader);
            Class<?> helper = Class.forName("com.android.quickstep.RotationTouchHelper", false, loader);
            Class<?> animation = Class.forName("com.android.quickstep.TaskAnimationManager", false, loader);
            var recovery = new NavbarRotationRecovery(handler, helper, animation,
                    Class.forName("com.android.quickstep.OverviewComponentObserver", false, loader),
                    Class.forName("com.android.quickstep.BaseContainerInterface", false, loader),
                    Class.forName("com.android.quickstep.GestureState", false, loader));
            recovery.module = module;
            Method input = handler.getDeclaredMethod("onInputEvent", InputEvent.class);
            Method eventDisplay = InputEvent.class.getDeclaredMethod("getDisplayId");
            Method destroy = handler.getDeclaredMethod("onDestroy");
            Method[] edges = {
                    handler.getDeclaredMethod("onUserUnlocked"),
                    handler.getDeclaredMethod("onConfigurationChanged", Configuration.class),
                    handler.getDeclaredMethod("reset", int.class)
            };
            Method[] settled = {
                    animation.getDeclaredMethod("cleanUpRecentsAnimation",
                            Class.forName("com.android.quickstep.RecentsAnimationCallbacks", false, loader)),
                    Class.forName("com.android.quickstep.RotationTouchHelper$1", false, loader)
                            .getDeclaredMethod("onRecentTaskListFrozenChanged", boolean.class)
            };
            // Verify and deoptimize callers whose input/reset paths can otherwise be inlined.
            for (Method method : new Method[]{input, edges[0], edges[1], edges[2], settled[0], settled[1]})
                if (!module.deoptimize(method)) throw new IllegalStateException("Quickstep deoptimize");
            for (Method method : edges) hooks.add(module.hook(method)
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                        Object result = chain.proceed();
                        recovery.handler = new WeakReference<>(chain.getThisObject());
                        recovery.schedule();
                        return result;
                    }));
            for (Method method : settled) hooks.add(module.hook(method)
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                        Object result = chain.proceed();
                        recovery.schedule();
                        return result;
                    }));
            hooks.add(module.hook(input).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                InputEvent event = (InputEvent) chain.getArg(0);
                if (event instanceof MotionEvent motion && (int) eventDisplay.invoke(motion) == Display.DEFAULT_DISPLAY) {
                    int action = motion.getActionMasked();
                    if (action == MotionEvent.ACTION_DOWN) {
                        recovery.touching = true;
                        recovery.main.removeCallbacks(recovery.check);
                    } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                        recovery.touching = false;
                        recovery.schedule();
                    }
                }
                return chain.proceed();
            }));
            hooks.add(module.hook(destroy).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                if (recovery.handler.get() == chain.getThisObject()) {
                    recovery.handler.clear();
                    recovery.touching = false;
                    recovery.main.removeCallbacks(recovery.check);
                }
                return chain.proceed();
            }));
            NavbarHost.log(module, "IMMERSIVE_ROTATION_RECOVERY_READY", null);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
            for (var hook : hooks) try { hook.unhook(); } catch (RuntimeException ignored) {}
            NavbarHost.log(module, "IMMERSIVE_ROTATION_RECOVERY_UNAVAILABLE", failure);
        }
    }

    private static Field field(Class<?> type, String name) throws NoSuchFieldException {
        Field result = type.getDeclaredField(name);
        result.setAccessible(true);
        return result;
    }

    private void schedule() {
        main.removeCallbacks(check);
        // Let configuration propagation and activity stop finish; no permanent polling.
        main.postDelayed(check, 150);
        main.postDelayed(check, 750);
    }

    private void check() {
        Object current = handler.get();
        if (current == null || touching) return;
        try {
            if (recover(current)) NavbarHost.log(module, "IMMERSIVE_ROTATION_RECOVERED", null);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
            NavbarHost.log(module, "IMMERSIVE_ROTATION_RECOVERY_FAILED", failure);
        }
    }

    boolean recover(Object current) throws ReflectiveOperationException {
        if (touching || Looper.myLooper() != Looper.getMainLooper()) return false;
        Context context = (Context) current;
        KeyguardManager keyguard = context.getSystemService(KeyguardManager.class);
        DisplayManager displays = context.getSystemService(DisplayManager.class);
        Display display = displays == null ? null : displays.getDisplay(Display.DEFAULT_DISPLAY);
        if (keyguard == null || keyguard.isKeyguardLocked() || display == null
                || display.getState() != Display.STATE_ON) return false;
        Object helper = repositoryGet.invoke(rotations.get(current), Display.DEFAULT_DISPLAY);
        if (helper == null || helperDisplay.getInt(helper) != Display.DEFAULT_DISPLAY)
            return false;
        int actual = display.getRotation();
        int active = (int) activeRotation.invoke(helper);
        // Native inactive state may report activeRotation=0 even on a landscape display.
        // Only a retained starting rotation represents Quickstep ownership that needs releasing.
        int starting = (int) startingRotation.invoke(transformer.get(helper));
        if (starting < 0 || starting > 3) return false;
        if (active < 0 || active > 3 || active == actual || (int) displayRotation.invoke(helper) != actual)
            return false;
        if (frozenTasks.getBoolean(helper)) return blocked("frozen");
        Object input = inputGet.invoke(current, Display.DEFAULT_DISPLAY);
        if (input == null || inputGesture.get(input) != defaultGesture.get(null)) return blocked("gesture");
        Object animation = repositoryGet.invoke(animations.get(current), Display.DEFAULT_DISPLAY);
        if (animation == null || pendingAnimation.getBoolean(animation) || (boolean) animationRunning.invoke(animation))
            return blocked("animation");
        Object observer = overviewReady.invoke(overview.get(current));
        if (observer == null) return false;
        Object container = containerGet.invoke(observer, Display.DEFAULT_DISPLAY);
        if (container == null || (boolean) containerStarted.invoke(container)) return blocked("overview");
        // The native callback clears overview ownership, regions, sensor listener and SystemUI rotation together.
        // This compatibility repair also applies with the visual styling disabled.
        Runnable exit = (Runnable) exitOverview.get(helper);
        if (exit == null) return false;
        exit.run();
        lastBlock = null;
        return true;
    }

    private boolean blocked(String reason) {
        if (!reason.equals(lastBlock) && module != null)
            NavbarHost.log(module, "IMMERSIVE_ROTATION_PENDING reason=" + reason, null);
        lastBlock = reason;
        return false;
    }
}
