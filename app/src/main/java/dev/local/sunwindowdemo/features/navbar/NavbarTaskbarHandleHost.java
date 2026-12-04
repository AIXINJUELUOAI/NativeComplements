package dev.local.sunwindowdemo.features.navbar;

import android.app.KeyguardManager;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.Path;
import android.graphics.Point;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffColorFilter;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Region;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.os.Looper;
import android.view.Display;
import android.view.Gravity;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.view.WindowInsets;
import android.view.WindowManager;
import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.WeakHashMap;

/** Uses the phone Taskbar's own outline, touch region and window. */
final class NavbarTaskbarHandleHost {
    private static final int NAVIGATION_WINDOW = 2019;
    private static final int FLAG_SLIPPERY = 0x20000000;
    private static final int REGION_INSETS = 3;
    private static final int MAX_TOUCH_DEPTH_DP = 16;
    private static final PorterDuffColorFilter[] OPACITY_FILTERS = new PorterDuffColorFilter[101];
    private static final PorterDuffColorFilter REPLACED_OPACITY = opacity(0);
    private final NavbarTaskbarHost host;
    private final XposedModule module;
    private final Field insetsComputer, touchMode, touchRegion, stashedController, handleView, handleBounds;
    private final Method phoneGestures;
    private View replacedHandle;
    private final WeakHashMap<View, TouchWindow> touchWindows = new WeakHashMap<>();

    private static final class TouchWindow {
        boolean owned;
        boolean requested;
        boolean queued;
    }

    private NavbarTaskbarHandleHost(XposedModule module, NavbarTaskbarHost host, Class<?> layer, Class<?> owner,
            Class<?> controllers, Class<?> info) throws ReflectiveOperationException {
        this.host = host;
        this.module = module;
        insetsComputer = requiredField(layer, "mTaskbarInsetsComputer");
        touchMode = field(info, "mTouchableInsets", int.class);
        touchRegion = field(info, "touchableRegion", Region.class);
        stashedController = requiredField(controllers, "stashedHandleViewController");
        handleView = requiredField(stashedController.getType(), "mStashedHandleView");
        if (!View.class.isAssignableFrom(handleView.getType())) throw new NoSuchFieldException("mStashedHandleView");
        handleBounds = field(stashedController.getType(), "mStashedHandleBounds", Rect.class);
        phoneGestures = owner.getDeclaredMethod("isPhoneGestureNavMode");
        if (phoneGestures.getReturnType() != boolean.class) throw new NoSuchMethodException("isPhoneGestureNavMode");
        phoneGestures.setAccessible(true);
    }

    static NavbarTaskbarHandleHost install(XposedModule module, ClassLoader loader, NavbarTaskbarHost host,
            Class<?> layer, Class<?> owner, Class<?> controllers) {
        var hooks = new ArrayList<XposedInterface.HookHandle>();
        try {
            Class<?> info = Class.forName("android.view.ViewTreeObserver$InternalInsetsInfo", false, loader);
            var handle = new NavbarTaskbarHandleHost(module, host, layer, owner, controllers, info);
            Class<?> outlineType = Class.forName(handle.stashedController.getType().getName() + "$1", false, loader);
            if (!ViewOutlineProvider.class.isAssignableFrom(outlineType)) throw new NoSuchMethodException("Taskbar outline");
            Method outline = outlineType.getDeclaredMethod("getOutline", View.class, Outline.class);
            Method touch = handle.insetsComputer.getType().getDeclaredMethod("onComputeInternalInsets", info);
            if (outline.getReturnType() != void.class || touch.getReturnType() != void.class)
                throw new NoSuchMethodException("Taskbar handle callback return type");
            hooks.add(handle.hookOutline(outline));
            hooks.add(module.hook(touch).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                Object result = chain.proceed();
                if (Looper.myLooper() == Looper.getMainLooper()) {
                    Object taskbar = host.ownerForInsets(chain.getThisObject(), handle.insetsComputer);
                    if (taskbar != null) handle.applyTouch(taskbar, chain.getArg(0));
                }
                return result;
            }));
            handle.installRevealOutline(loader);
            handle.installNativeSamplingBounds();
            NavbarHost.log(module, "IMMERSIVE_TASKBAR_HANDLE_READY", null);
            return handle;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
            for (var hook : hooks) try { hook.unhook(); } catch (RuntimeException ignored) {}
            NavbarHost.log(module, "IMMERSIVE_TASKBAR_HANDLE_UNAVAILABLE", failure);
            return null;
        }
    }

    private XposedInterface.HookHandle hookOutline(Method outline) {
        return module.hook(outline).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
            Object result = chain.proceed();
            if (Looper.myLooper() == Looper.getMainLooper())
                applyOutline((View) chain.getArg(0), (Outline) chain.getArg(1));
            return result;
        });
    }

    private void installRevealOutline(ClassLoader loader) {
        try {
            Class<?> reveal = Class.forName("com.android.launcher3.anim.RoundedRectRevealOutlineProvider", false, loader);
            Method outline = reveal.getDeclaredMethod("getOutline", View.class, Outline.class);
            if (!ViewOutlineProvider.class.isAssignableFrom(reveal) || outline.getReturnType() != void.class)
                throw new NoSuchMethodException("Taskbar reveal outline");
            hookOutline(outline);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
            NavbarHost.log(module, "IMMERSIVE_TASKBAR_REVEAL_UNAVAILABLE", failure);
        }
    }

    private void installNativeSamplingBounds() {
        try {
            Method update = handleView.getType().getDeclaredMethod("updateSampledRegion", Rect.class);
            if (update.getReturnType() != void.class) throw new NoSuchMethodException("Taskbar sampling region");
            module.hook(update).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                View view = (View) chain.getThisObject();
                if (Looper.myLooper() != Looper.getMainLooper() || !host.bottomStyle()
                        || host.handleSize().heightDp() == 0 || view == replacedHandle)
                    return chain.proceed();
                Object owner = host.ownerFor(view);
                Object stashed = owner == null ? null : stashed(owner);
                if (stashed == null || handleView.get(stashed) != view || !styleEligible(owner, view))
                    return chain.proceed();
                Rect original = (Rect) chain.getArg(0);
                if (original == null || original.isEmpty()) return chain.proceed();
                Point display = displaySize(view);
                Rect region = bottomBounds(original, view.getWidth(), view.getHeight(), display.x, display.y,
                        view.getResources().getDisplayMetrics().density, host.handleSize());
                return region.isEmpty() ? chain.proceed() : chain.proceed(new Object[]{region});
            });
        } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
            NavbarHost.log(module, "IMMERSIVE_TASKBAR_SAMPLING_BOUNDS_UNAVAILABLE", failure);
        }
    }

    private boolean eligible(Object owner, View view) throws ReflectiveOperationException {
        return view != null && view.isShown() && view.getAlpha() > 0 && styleEligible(owner, view)
                && !view.getRootWindowInsets().isVisible(WindowInsets.Type.ime());
    }

    private boolean styleEligible(Object owner, View view) throws ReflectiveOperationException {
        if (owner == null || !host.eligible(owner) || !(boolean) phoneGestures.invoke(owner)
                || !view.isAttachedToWindow() || !view.getClipToOutline()
                || view.getDisplay() == null || view.getDisplay().getState() != Display.STATE_ON)
            return false;
        var insets = view.getRootWindowInsets();
        return insets != null;
    }

    private Object stashed(Object owner) throws IllegalAccessException {
        Object controllers = host.nativeControllers(owner);
        return controllers == null ? null : stashedController.get(controllers);
    }

    private void applyOutline(View view, Outline outline) throws ReflectiveOperationException {
        if (!handleView.getType().isInstance(view) || view == replacedHandle
                || (!host.bottomStyle() && !hasModuleOpacity(view))) return;
        Object owner = host.ownerFor(view);
        Object stashed = owner == null ? null : stashed(owner);
        if (stashed == null || handleView.get(stashed) != view) return;
        if (!host.bottomStyle()) {
            if (setBottomOpacity(view.getBackground(), false, false)) view.invalidate();
            return;
        }
        if (hideHandle(view) && host.eligible(owner) && (boolean) phoneGestures.invoke(owner)) {
            applyHandleOpacity(view);
            return;
        }
        if (!styleEligible(owner, view)) {
            if (setBottomOpacity(view.getBackground(), false, false)) view.invalidate();
            return;
        }
        var bounds = new Rect();
        if (!(view.getRootView().getLayoutParams() instanceof WindowManager.LayoutParams params)
                || params.type != NAVIGATION_WINDOW
                || (params.gravity & Gravity.VERTICAL_GRAVITY_MASK) != Gravity.BOTTOM
                || !outline.getRect(bounds) || bounds.isEmpty()) {
            if (setBottomOpacity(view.getBackground(), false, false)) view.invalidate();
            return;
        }
        float density = view.getResources().getDisplayMetrics().density;
        Point displaySize = displaySize(view);
        Rect shape = bottomBounds(bounds, view.getWidth(), view.getHeight(), displaySize.x, displaySize.y, density,
                host.handleSize());
        float radius = Math.min(shape.height(), shape.width() / 2f);
        applyHandleOpacity(view);
        var path = new Path();
        path.addRoundRect(new RectF(shape),
                new float[]{radius, radius, radius, radius, 0, 0, 0, 0}, Path.Direction.CW);
        outline.setPath(path);
    }

    static Rect bottomBounds(Rect outline, int viewWidth, int bottom, int displayWidth, int displayHeight, float density,
                             NavbarStore.HandleSize size) {
        float fraction = size.widthPercent(displayWidth > displayHeight) / 100f;
        int width = Math.min(viewWidth, Math.round(Math.min(displayWidth, displayHeight) * fraction));
        int height = Math.min(bottom, Math.round(size.heightDp() * density));
        int left = Math.max(0, Math.min(viewWidth - width, Math.round(outline.exactCenterX() - width / 2f)));
        return new Rect(left, bottom - height, left + width, bottom);
    }

    private static boolean hasModuleOpacity(View view) {
        Drawable background = view.getBackground();
        var filter = background == null ? null : background.getColorFilter();
        return ownsOpacity(filter);
    }

    private boolean hideHandle(View view) {
        return host.handleSize().heightDp() == 0
                || (view.getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE
                    && host.suppressLandscapeHandle());
    }

    private void applyHandleOpacity(View view) {
        var desired = hideHandle(view) ? REPLACED_OPACITY
                : opacity(Math.round(100 * host.handleOpacity().value(
                        view.getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE,
                        host.navigationHighlighted())));
        if (setOpacityFilter(view.getBackground(), desired)) view.invalidate();
    }

    private static PorterDuffColorFilter opacity(int percent) {
        if (OPACITY_FILTERS[percent] == null)
            OPACITY_FILTERS[percent] = new PorterDuffColorFilter(
                    Color.argb(Math.round(255 * percent / 100f), 255, 255, 255), PorterDuff.Mode.DST_IN);
        return OPACITY_FILTERS[percent];
    }

    private static boolean ownsOpacity(android.graphics.ColorFilter filter) {
        if (filter == null) return false;
        for (var owned : OPACITY_FILTERS) if (filter == owned) return true;
        return false;
    }

    static boolean setBottomOpacity(Drawable drawable, boolean enabled, boolean dimmed) {
        return setOpacityFilter(drawable, enabled ? opacity(dimmed
                ? NavbarStore.DEFAULT_OPACITY.idle() : NavbarStore.DEFAULT_OPACITY.active()) : null);
    }

    private static boolean setOpacityFilter(Drawable drawable, PorterDuffColorFilter desired) {
        if (!(drawable instanceof ColorDrawable background)) return false;
        var current = background.getColorFilter();
        if (current != null && !ownsOpacity(current)) return false;
        if (current == desired) return false;
        background.setColorFilter(desired);
        return true;
    }

    View landscapeSwipeHandle(Object owner) throws ReflectiveOperationException {
        if (owner == null || !host.eligible(owner) || !(boolean) phoneGestures.invoke(owner)) return null;
        Object controller = stashed(owner);
        if (controller == null || !(handleView.get(controller) instanceof View view)
                || !(view.getBackground() instanceof ColorDrawable) || !view.isAttachedToWindow()
                || view.getResources().getConfiguration().orientation != Configuration.ORIENTATION_LANDSCAPE
                || view.getDisplay() == null || view.getDisplay().getState() != Display.STATE_ON
                || !(view.getRootView().getLayoutParams() instanceof WindowManager.LayoutParams params)
                || params.type != NAVIGATION_WINDOW) return null;
        Point size = displaySize(view);
        if (size.x <= size.y) return null;
        var insets = view.getRootWindowInsets();
        return insets == null || insets.isVisible(WindowInsets.Type.ime()) ? null : view;
    }

    void setSwipeHandleReplaced(View view, boolean replaced) {
        if (replaced) {
            replacedHandle = view;
            if (view.getBackground() instanceof ColorDrawable background) {
                var filter = background.getColorFilter();
                if (filter == null || ownsOpacity(filter))
                    background.setColorFilter(REPLACED_OPACITY);
            }
        } else if (replacedHandle == view) {
            replacedHandle = null;
            if (view.getBackground() instanceof ColorDrawable background
                    && background.getColorFilter() == REPLACED_OPACITY) {
                if (host.bottomStyle() && (hideHandle(view) || view.getClipToOutline())) applyHandleOpacity(view);
                else setOpacityFilter(background, null);
            }
            view.invalidateOutline();
        }
        view.invalidate();
    }

    private void applyTouch(Object owner, Object info) throws ReflectiveOperationException {
        View layer = host.layer(owner);
        if (layer == null || !layer.isAttachedToWindow()) return;
        View window = layer.getRootView();
        if (!(window.getLayoutParams() instanceof WindowManager.LayoutParams params)
                || params.type != NAVIGATION_WINDOW) return;
        Object stashed = stashed(owner);
        View view = stashed == null ? null : (View) handleView.get(stashed);
        Rect bounds = view == null ? null : (Rect) handleBounds.get(stashed);
        boolean reserve = touchMode.getInt(info) == REGION_INSETS && bounds != null && !bounds.isEmpty()
                && eligible(owner, view)
                && view.getResources().getConfiguration().orientation == Configuration.ORIENTATION_PORTRAIT
                && displaySizeAtBottom(view) != null;
        if (reserve) {
            KeyguardManager keyguard = view.getContext().getSystemService(KeyguardManager.class);
            reserve = keyguard != null && !keyguard.isKeyguardLocked();
        }
        syncSlip(owner, window, params, reserve);
        if (!reserve || (params.flags & FLAG_SLIPPERY) != 0) return;
        int[] location = new int[2];
        view.getLocationInWindow(location);
        int depth = Math.min(view.getHeight() - bounds.top,
                Math.round(MAX_TOUCH_DEPTH_DP * view.getResources().getDisplayMetrics().density));
        NavbarHandleHost.reserveStrip((Region) touchRegion.get(info), location[0] + bounds.left, location[1],
                bounds.width(), view.getHeight(), depth);
    }

    @SuppressWarnings("deprecation")
    private static Point displaySize(View view) {
        var size = new Point();
        view.getDisplay().getRealSize(size);
        return size;
    }

    private static Point displaySizeAtBottom(View view) {
        Point size = displaySize(view);
        int[] location = new int[2];
        view.getLocationOnScreen(location);
        return location[1] + view.getHeight() == size.y ? size : null;
    }

    private void syncSlip(Object owner, View window, WindowManager.LayoutParams current, boolean reserve) {
        TouchWindow state = touchWindows.get(window);
        if (state == null) {
            if (!reserve || (current.flags & FLAG_SLIPPERY) == 0) return;
            state = new TouchWindow();
            touchWindows.put(window, state);
        }
        state.requested = reserve;
        if (state.queued || (reserve ? (current.flags & FLAG_SLIPPERY) == 0 : !state.owned)) return;
        state.queued = true;
        var pending = state;
        // ViewRoot is computing touchable insets. Submit the flag change on the next main-loop pass.
        if (!window.post(() -> applySlip(owner, window, pending))) pending.queued = false;
    }

    private void applySlip(Object owner, View window, TouchWindow state) {
        state.queued = false;
        try {
            if (!window.isAttachedToWindow() || host.ownerFor(window) != owner
                    || !(window.getLayoutParams() instanceof WindowManager.LayoutParams current)) return;
            boolean reserve = state.requested && host.eligible(owner);
            WindowManager.LayoutParams nativeParams = host.nativeParams(owner);
            if (nativeParams == null || current.type != NAVIGATION_WINDOW) return;
            int flags = reserve ? current.flags & ~FLAG_SLIPPERY
                    : (current.flags & ~FLAG_SLIPPERY) | (nativeParams.flags & FLAG_SLIPPERY);
            if (flags != current.flags) {
                var params = new WindowManager.LayoutParams();
                params.copyFrom(current);
                params.flags = flags;
                host.manager(owner).updateViewLayout(window, params);
                state.owned = reserve;
            }
            if (!reserve) touchWindows.remove(window);
        } catch (ReflectiveOperationException | RuntimeException failure) {
            NavbarHost.log(module, "IMMERSIVE_TASKBAR_HANDLE_WINDOW_UNAVAILABLE", failure);
        }
    }

    void refresh(Object owner) throws IllegalAccessException {
        View layer = host.layer(owner);
        if (layer != null) layer.requestLayout();
        redraw(owner);
    }

    void redraw(Object owner) throws IllegalAccessException {
        Object stashed = stashed(owner);
        if (stashed != null && handleView.get(stashed) instanceof View view) {
            if (view == replacedHandle) return;
            Drawable background = view.getBackground();
            var filter = background == null ? null : background.getColorFilter();
            if (!host.bottomStyle()) {
                if (setOpacityFilter(background, null)) view.invalidate();
            } else if (hideHandle(view) || ownsOpacity(filter)) {
                applyHandleOpacity(view);
            }
            view.invalidateOutline();
        }
    }

    private static Field field(Class<?> owner, String name, Class<?> type) throws ReflectiveOperationException {
        Field field = requiredField(owner, name);
        if (field.getType() != type) throw new NoSuchFieldException(name);
        return field;
    }

    private static Field requiredField(Class<?> owner, String name) throws ReflectiveOperationException {
        Field field = owner.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }
}
