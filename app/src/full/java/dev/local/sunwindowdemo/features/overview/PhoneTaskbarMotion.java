package dev.local.sunwindowdemo.features.overview;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.AnimatorSet;
import android.animation.ValueAnimator;
import android.graphics.Matrix;
import android.graphics.Rect;
import android.graphics.RectF;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import io.github.libxposed.api.XposedInterface;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.WeakHashMap;

/** Adapts the native gesture and hotseat animations to the compact phone taskbar. */
final class PhoneTaskbarMotion {
    private static final String TAG = "NCOverviewTaskbar";
    private final RecentsDock.PhoneTaskbarLayout layout;
    private final Field uiControllers, stateControllers, context, viewController, taskbarView;
    private final Field launcher, launcherActivity, hotseat, hotseatItems, alignment, value, itemId, slot;
    private final Method gestureAnimation, iconReveal, outlineReveal, updateTranslation, alignmentChanged;
    private final Method appIcons, iconBounds;
    private final ClassLoader loader;
    private final PhoneDockBadges badges;
    private final Field iconControllers, handleControllers, handleController, handleHeight;
    private final Method handleReveal, stashAnimator, nestedStashAnimator;
    private final Class<?> bubble, item;
    private final Object home;

    private final ThreadLocal<Boolean> buildingHomeGesture = new ThreadLocal<>();
    private final ThreadLocal<Boolean> buildingIconReveal = new ThreadLocal<>();
    private final WeakHashMap<Object, Slide> slides = new WeakHashMap<>();
    private final WeakHashMap<Object, WeakHashMap<View, Correction>> corrections = new WeakHashMap<>();
    private final Rect localBounds = new Rect();
    private final RectF dockIcon = new RectF(), homeIcon = new RectF();
    private final Matrix matrix = new Matrix(), inverse = new Matrix();
    private final int[] rootScreen = new int[2];
    private final float[] point = new float[2];

    PhoneTaskbarMotion(ClassLoader loader, RecentsDock.PhoneTaskbarLayout layout)
            throws ReflectiveOperationException {
        this.layout = layout;
        this.loader = loader;
        var ui = Reflect.load("com.android.launcher3.taskbar.LauncherTaskbarUIController", loader);
        var target = Reflect.load("com.android.quickstep.GestureState$GestureEndTarget", loader);
        var callbacks = Reflect.load("com.android.quickstep.RecentsAnimationCallbacks", loader);
        gestureAnimation = ui.getDeclaredMethod("getParallelAnimationToGestureEndTarget", target, long.class, callbacks);
        home = Reflect.field(target, "HOME").get(null);
        uiControllers = Reflect.field(ui.getSuperclass(), "mControllers");
        context = Reflect.field(uiControllers.getType(), "taskbarActivityContext");
        viewController = Reflect.field(uiControllers.getType(), "taskbarViewController");
        var controller = viewController.getType();
        taskbarView = Reflect.field(controller, "mTaskbarView");
        iconControllers = Reflect.field(controller, "mControllers");
        handleController = Reflect.field(uiControllers.getType(), "stashedHandleViewController");
        var handle = handleController.getType();
        handleControllers = Reflect.field(handle, "mControllers");
        handleHeight = Reflect.field(handle, "mStashedHandleHeight");
        handleReveal = handle.getDeclaredMethod("createRevealAnimToIsStashed", boolean.class);
        var stash = Reflect.field(uiControllers.getType(), "taskbarStashController").getType();
        stashAnimator = stash.getDeclaredMethod("createAnimToIsStashed", boolean.class, long.class, int.class,
                boolean.class, String.class);
        nestedStashAnimator = stash.getDeclaredMethod("createAnimToIsStashed", AnimatorSet.class, boolean.class,
                long.class, float.class, int.class);
        updateTranslation = controller.getDeclaredMethod("updateTranslationY$3");
        appIcons = controller.getDeclaredMethod("getAllAppIcons");
        iconReveal = controller.getDeclaredMethod("animateIconsForReveal", ViewGroup.class, AnimatorSet.class,
                AnimatorSet.class, boolean.class, int.class, long.class, Rect.class, boolean.class);
        outlineReveal = Reflect.load("com.android.launcher3.anim.RoundedRectRevealOutlineProvider", loader)
                .getDeclaredMethod("createRevealAnimator", View.class, boolean.class, float.class);

        var state = Reflect.load("com.android.launcher3.taskbar.TaskbarLauncherStateController", loader);
        stateControllers = Reflect.field(state, "mControllers");
        alignmentChanged = state.getDeclaredMethod("onIconAlignmentRatioChanged");
        alignment = Reflect.field(state, "mIconAlignment");
        value = Reflect.field(alignment.getType(), "value");
        launcher = Reflect.field(state, "mLauncher");
        launcherActivity = Reflect.field(launcher.getType(), "launcher");
        hotseat = Reflect.field(Reflect.load("com.android.launcher3.Launcher", loader), "mHotseat");
        hotseatItems = Reflect.field(Reflect.load("com.android.launcher3.CellLayout", loader), "mShortcutsAndWidgets");
        bubble = Reflect.load("com.android.launcher3.BubbleTextView", loader);
        iconBounds = bubble.getMethod("getIconBounds", Rect.class);
        badges = new PhoneDockBadges(bubble, iconBounds);
        item = Reflect.load("com.android.launcher3.model.data.ItemInfo", loader);
        itemId = Reflect.field(item, "id");
        slot = Reflect.field(item, "screenId");
    }

    void install(XposedInterface framework) {
        LauncherHooks.hook(gestureAnimation, new LauncherHooks.Callback() {
            @Override protected void before(Call call) throws Throwable {
                call.setObjectExtra("previousHome", buildingHomeGesture.get());
                buildingHomeGesture.remove();
                if (call.args[0] == home && (Long) call.args[1] > 0 && isPhone(uiControllers.get(call.thisObject))) {
                    buildingHomeGesture.set(true);
                }
            }

            @Override protected void after(Call call) {
                if (Boolean.TRUE.equals(call.getObjectExtra("previousHome"))) buildingHomeGesture.set(true);
                else buildingHomeGesture.remove();
            }
        });

        LauncherHooks.hook(updateTranslation, new LauncherHooks.Callback() {
            @Override protected void after(Call call) throws Throwable {
                Slide slide = slides.get(call.thisObject);
                if (!call.hasThrowable() && slide != null) {
                    var view = (View) taskbarView.get(call.thisObject);
                    view.setTranslationY(view.getTranslationY() + slide.offset);
                }
            }
        });

        // Launcher animates two layers independently: the icons are squeezed into slots,
        // and the handle itself morphs from the dock bounds. With a 0px handle, neither
        // morph has a visible endpoint. Keep the native parent's fade, spring and lifecycle.
        LauncherHooks.hook(handleReveal, new LauncherHooks.Callback() {
            @Override protected void before(Call call) throws Throwable {
                if (handleHeight.getInt(call.thisObject) == 0 && isPhone(handleControllers.get(call.thisObject))) {
                    // Native callers assign this child's duration and play it with the rest.
                    call.setResult(ValueAnimator.ofFloat(0f, 1f));
                }
            }
        });
        LauncherHooks.hook(iconReveal, new LauncherHooks.Callback() {
            @Override protected void before(Call call) throws Throwable {
                call.setObjectExtra("previousReveal", buildingIconReveal.get());
                Object holder = iconControllers.get(call.thisObject);
                Object handle = holder == null ? null : handleController.get(holder);
                if (handle != null && handleHeight.getInt(handle) == 0 && isPhone(holder)) {
                    // Skip the symmetric per-icon crop and translation on stash/unstash.
                    // No transform is written, so a canceled/reversed launch needs no reset.
                    call.setResult(null);
                    return;
                }
                // With a visible handle retain the existing HOME-only outline exception.
                if (Boolean.TRUE.equals(buildingHomeGesture.get())) buildingIconReveal.set(true);
            }

            @Override protected void after(Call call) {
                if (Boolean.TRUE.equals(call.getObjectExtra("previousReveal"))) buildingIconReveal.set(true);
                else buildingIconReveal.remove();
            }
        });
        LauncherHooks.hook(outlineReveal, new LauncherHooks.Callback() {
            @Override protected void before(Call call) {
                if (!Boolean.TRUE.equals(buildingIconReveal.get()) || !bubble.isInstance(call.args[0])) return;
                ValueAnimator placeholder = ValueAnimator.ofFloat(0f, 1f);
                // The caller may explicitly iterate the animator's start listeners.
                placeholder.addListener(new AnimatorListenerAdapter() {});
                call.setResult(placeholder);
            }
        });
        framework.deoptimize(iconReveal);
        framework.deoptimize(stashAnimator);
        framework.deoptimize(nestedStashAnimator);
        framework.log(Log.INFO, TAG, "Zero-height taskbar handle morph guard installed");

        LauncherHooks.hook(alignmentChanged, new LauncherHooks.Callback() {
            @Override protected void before(Call call) {
                var icons = corrections.remove(call.thisObject);
                if (icons != null) icons.forEach((view, correction) -> {
                    correction.restore(view);
                    badges.clear(view);
                });
            }

            @Override protected void after(Call call) throws Throwable {
                if (!call.hasThrowable()) alignToHotseat(call.thisObject);
            }
        });
        try {
            new PhoneOverviewGesture(loader, this).install(framework);
            framework.log(Log.INFO, TAG, "Phone overview detach and pause pop ready");
        } catch (ReflectiveOperationException | RuntimeException e) { framework.log(Log.WARN, TAG, "Phone overview gesture unavailable", e); }
        try {
            PhoneDockInput.install(loader, this);
            framework.log(Log.INFO, TAG, "Moving dock input ready");
        } catch (ReflectiveOperationException | RuntimeException e) { framework.log(Log.WARN, TAG, "Dock input unavailable", e); }
        try {
            badges.install(framework);
            framework.log(Log.INFO, TAG, "Hotseat badge handoff ready");
        } catch (ReflectiveOperationException | RuntimeException e) { framework.log(Log.WARN, TAG, "Badge handoff unavailable", e); }
    }

    boolean isPhone(Object holder) throws ReflectiveOperationException {
        if (holder == null) return false;
        Object activityContext = context.get(holder);
        return activityContext != null && layout.phoneProperties(activityContext) != null;
    }

    ValueAnimator startOverviewPop(XposedInterface framework, Object controller, View view) {
        float offset = 32f * view.getResources().getDisplayMetrics().density;
        Slide slide = new Slide();
        ValueAnimator entrance = ValueAnimator.ofFloat(offset, 0f);
        entrance.setDuration(480);
        // Damped step response: small overshoot, then settle at the native position.
        entrance.setInterpolator(t -> t >= 1f ? 1f : (float) (1 - Math.exp(-6.5*t)
                * (Math.cos(8.5*t) + (6.5/8.5)*Math.sin(8.5*t))));
        entrance.addListener(new AnimatorListenerAdapter() {
            @Override public void onAnimationStart(Animator animation) {
                slide.offset = offset;
                slides.put(controller, slide);
                refreshTranslation(framework, controller);
            }

            @Override public void onAnimationEnd(Animator animation) {
                if (slides.get(controller) != slide) return;
                slides.remove(controller);
                refreshTranslation(framework, controller);
            }
        });
        entrance.addUpdateListener(animation -> {
            if (slides.get(controller) != slide) return;
            slide.offset = (Float) animation.getAnimatedValue();
            refreshTranslation(framework, controller);
        });
        entrance.start();
        return entrance;
    }

    private void refreshTranslation(XposedInterface framework, Object controller) {
        try {
            updateTranslation.invoke(controller);
        } catch (ReflectiveOperationException e) {
            slides.remove(controller);
            framework.log(Log.WARN, TAG, "Cannot update taskbar overview slide", e);
        }
    }

    private void alignToHotseat(Object state) throws ReflectiveOperationException {
        // Arrive shortly before Launcher swaps the two windows' icon alpha at fraction 1.
        float fraction = value.getFloat(alignment.get(state));
        float progress = Math.max(0f, Math.min(1f, (fraction - .32f) / .61f));
        if (progress == 0f) return;
        progress = progress * progress * (3f - 2f * progress);
        Object holder = stateControllers.get(state);
        if (!isPhone(holder)) return;
        Object interactor = launcher.get(state);
        if (interactor == null) return;
        Object activity = launcherActivity.get(interactor);
        if (activity == null) return;
        Object seat = hotseat.get(activity);
        if (seat == null || !(hotseatItems.get(seat) instanceof ViewGroup row) || !row.isAttachedToWindow()) return;
        Object controller = viewController.get(holder);
        if (controller == null) return;
        for (View icon : (View[]) appIcons.invoke(controller)) {
            Object tag = icon.getTag();
            if (!item.isInstance(tag) || !(icon.getParent() instanceof View parent)) continue;
            View target = matchingIcon(row, tag);
            if (target == null || !screenIconBounds(icon, dockIcon) || !screenIconBounds(target, homeIcon)) continue;

            matrix.reset();
            parent.transformMatrixToGlobal(matrix);
            if (!matrix.invert(inverse)) continue;
            float centerX = lerp(dockIcon.centerX(), homeIcon.centerX(), progress);
            float centerY = lerp(dockIcon.centerY(), homeIcon.centerY(), progress);
            Correction correction = new Correction(icon);
            icon.setScaleX(correction.sx * lerp(1f, homeIcon.width() / dockIcon.width(), progress));
            icon.setScaleY(correction.sy * lerp(1f, homeIcon.height() / dockIcon.height(), progress));
            if (screenIconBounds(icon, dockIcon)) {
                point[0] = centerX - dockIcon.centerX();
                point[1] = centerY - dockIcon.centerY();
                inverse.mapVectors(point);
                icon.setTranslationX(correction.x + point[0]);
                icon.setTranslationY(correction.y + point[1]);
            }
            if (fraction < 1f) badges.match(icon, target, progress);
            correction.captureApplied(icon);
            corrections.computeIfAbsent(state, ignored -> new WeakHashMap<>()).put(icon, correction);
        }
    }

    private View matchingIcon(ViewGroup row, Object tag) throws IllegalAccessException {
        int id = itemId.getInt(tag);
        int rank = slot.getInt(tag);
        for (int i = 0; i < row.getChildCount(); i++) {
            View child = row.getChildAt(i);
            Object candidate = child.getTag();
            if (!bubble.isInstance(child) || !item.isInstance(candidate)) continue;
            int otherId = itemId.getInt(candidate);
            if (candidate == tag || (id >= 0 ? id == otherId : otherId < 0 && rank == slot.getInt(candidate))) {
                return child;
            }
        }
        return null;
    }

    private boolean screenIconBounds(View view, RectF out) throws ReflectiveOperationException {
        if (!view.isAttachedToWindow() || !view.isLaidOut()) return false;
        localBounds.setEmpty();
        iconBounds.invoke(view, localBounds);
        if (localBounds.isEmpty()) return false;
        out.set(localBounds);
        matrix.reset();
        view.transformMatrixToGlobal(matrix);
        matrix.mapRect(out);

        // Normalize the two windows' matrices against their respective screen origins.
        View root = view.getRootView();
        matrix.reset();
        root.transformMatrixToGlobal(matrix);
        point[0] = point[1] = 0f;
        matrix.mapPoints(point);
        root.getLocationOnScreen(rootScreen);
        out.offset(rootScreen[0] - point[0], rootScreen[1] - point[1]);
        return !out.isEmpty();
    }

    private static float lerp(float start, float end, float fraction) {
        return start + (end - start) * fraction;
    }

    private static final class Slide {
        float offset;
    }

    private static final class Correction {
        final float x, y, sx, sy;
        float appliedX, appliedY, appliedSx, appliedSy;

        Correction(View view) {
            x = view.getTranslationX();
            y = view.getTranslationY();
            sx = view.getScaleX();
            sy = view.getScaleY();
        }

        void captureApplied(View view) {
            appliedX = view.getTranslationX();
            appliedY = view.getTranslationY();
            appliedSx = view.getScaleX();
            appliedSy = view.getScaleY();
        }

        void restore(View view) {
            // Leave any properties that native animators have updated since our last frame.
            if (view.getTranslationX() == appliedX) view.setTranslationX(x);
            if (view.getTranslationY() == appliedY) view.setTranslationY(y);
            if (view.getScaleX() == appliedSx) view.setScaleX(sx);
            if (view.getScaleY() == appliedSy) view.setScaleY(sy);
        }
    }
}
