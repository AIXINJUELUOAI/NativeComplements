package dev.local.sunwindowdemo.features.navbar;

import android.app.KeyguardManager;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.graphics.Point;
import android.graphics.Region;
import android.os.Looper;
import android.view.Display;
import android.view.Gravity;
import android.view.Surface;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowManager;
import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.lang.ref.WeakReference;
import java.util.WeakHashMap;

/** Extends the owned navigation window's touch region and draws the same handle at its bottom edge. */
final class NavbarHandleHost {
    private static final int MAX_TOUCH_HEIGHT_DP = 16;
    private static final int NAVIGATION_BAR_PANEL = 2024;
    private static final int FLAG_SLIPPERY = 0x20000000;
    private static final String NAVIGATION = "com.android.systemui.navigationbar.";
    private final XposedModule module;
    private final Class<?> handleType;
    private final Field barView, currentView, imeVisible, bottom, radius, panel, handlePaint, transientShown;
    private Field orientationHandle;
    private final WeakHashMap<View, BottomHandle> bottomHandles = new WeakHashMap<>();
    private final Method overviewEnabled, panelExpanded, updateSlippery;
    private int handleId;

    private NavbarHandleHost(XposedModule module, ClassLoader loader, Class<?> bar) throws ReflectiveOperationException {
        this.module = module;
        handleType = Class.forName(NAVIGATION + "gestural.NavigationHandle", false, loader);
        Class<?> barViewType = Class.forName(NAVIGATION + "views.NavigationBarView", false, loader);
        barView = field(bar.getSuperclass(), "mView", View.class);
        currentView = field(barViewType, "mCurrentView", View.class);
        imeVisible = field(bar, "mImeVisible", boolean.class);
        transientShown = field(bar, "mTransientShown", boolean.class);
        bottom = field(handleType, "mBottom", float.class);
        radius = field(handleType, "mRadius", float.class);
        handlePaint = field(handleType, "mPaint", Paint.class);
        overviewEnabled = barViewType.getDeclaredMethod("isOverviewEnabled");
        updateSlippery = barViewType.getDeclaredMethod("updateSlippery");
        panel = barViewType.getDeclaredField("mPanelExpansionInteractor");
        panel.setAccessible(true);
        Method expanded;
        try {
            expanded = panel.getType().getDeclaredMethod("isFullyExpanded");
        } catch (NoSuchMethodException absent) {
            expanded = panel.getType().getDeclaredMethod("isFullyExpanded$1");
        }
        panelExpanded = expanded;
        panelExpanded.setAccessible(true);
        overviewEnabled.setAccessible(true);
        updateSlippery.setAccessible(true);
        if (overviewEnabled.getReturnType() != boolean.class || panelExpanded.getReturnType() != boolean.class
                || updateSlippery.getReturnType() != void.class)
            throw new NoSuchMethodException("Navigation input state");
    }

    static NavbarHandleHost install(XposedModule module, ClassLoader loader, Class<?> bar, NavbarHost host) {
        var hooks = new ArrayList<XposedInterface.HookHandle>();
        try {
            var handles = new NavbarHandleHost(module, loader, bar);
            Method locations = bar.getDeclaredMethod("getButtonLocations", boolean.class, boolean.class);
            Method draw = handles.handleType.getDeclaredMethod("onDraw", Canvas.class);
            if (locations.getReturnType() != Region.class || draw.getReturnType() != void.class)
                throw new NoSuchMethodException("Nav handle return type");
            Class<?> listener = bar.getDeclaredField("mOnComputeInternalInsetsListener").getType();
            Method compute = listener.getDeclaredMethod("onComputeInternalInsets",
                    Class.forName("android.view.ViewTreeObserver$InternalInsetsInfo", false, loader));
            if (compute.getReturnType() != void.class || !module.deoptimize(compute))
                throw new IllegalStateException("Nav touch region caller");
            Method slippery = handles.updateSlippery.getDeclaringClass().getDeclaredMethod("setSlippery", boolean.class);
            if (slippery.getReturnType() != void.class || !module.deoptimize(handles.updateSlippery))
                throw new IllegalStateException("Nav gesture transfer caller");
            hooks.add(module.hook(slippery).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                if (Looper.myLooper() == Looper.getMainLooper() && (boolean) chain.getArg(0)) {
                    var owner = host.ownerOf((View) chain.getThisObject(), handles);
                    if (owner != null && host.immersive(owner) && handles.touchHandle(owner) != null)
                        return chain.proceed(new Object[]{false});
                }
                return chain.proceed();
            }));
            hooks.add(module.hook(locations).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                Region region = (Region) chain.proceed();
                Object owner = chain.getThisObject();
                // Only the native window-local touch-region request. Screen-space calls publish buttons to Launcher.
                if (region != null && Looper.myLooper() == Looper.getMainLooper()
                        && !(boolean) chain.getArg(0) && !(boolean) chain.getArg(1) && host.immersive(owner))
                    handles.reserveTouch(owner, region);
                return region;
            }));
            hooks.add(module.hook(draw).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                View view = (View) chain.getThisObject();
                if (Looper.myLooper() != Looper.getMainLooper() || !host.bottomStyle()) return chain.proceed();
                Object owner = host.handleOwner(view, handles, false);
                View nav = owner == null ? null : handles.navigationView(owner);
                if (nav == null || !(nav.getRootView().getLayoutParams() instanceof WindowManager.LayoutParams params)
                        || (params.gravity & Gravity.VERTICAL_GRAVITY_MASK) != Gravity.BOTTOM) return chain.proceed();
                if (host.handleSize().heightDp() > 0)
                    handles.drawInBar(nav, view, host.handleSize(), handles.transientShown.getBoolean(owner), host.handleOpacity());
                Canvas canvas = (Canvas) chain.getArg(0);
                int save = canvas.save();
                try {
                    canvas.clipRect(0, 0, 0, 0);
                    return chain.proceed();
                } finally {
                    canvas.restoreToCount(save);
                }
            }));
            handles.installRedrawHooks(bar, host);
            handles.installSecondaryDraw(bar, host);
            NavbarHost.log(module, "IMMERSIVE_HANDLE_READY", null);
            return handles;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
            for (var hook : hooks) try { hook.unhook(); } catch (RuntimeException ignored) {}
            NavbarHost.log(module, "IMMERSIVE_HANDLE_UNAVAILABLE", failure);
            return null;
        }
    }

    private void installRedrawHooks(Class<?> bar, NavbarHost host) {
        var hooks = new ArrayList<XposedInterface.HookHandle>();
        try {
            Method reorient = currentView.getDeclaringClass().getDeclaredMethod("reorient");
            Method windowState = bar.getDeclaredMethod("setWindowState", int.class, int.class, int.class);
            Method show = bar.getDeclaredMethod("showTransient", int.class, int.class, boolean.class);
            Method hide = bar.getDeclaredMethod("abortTransient", int.class, int.class);
            ClassLoader loader = bar.getClassLoader();
            Class<?> appearance = Class.forName("com.android.internal.view.AppearanceRegion", false, loader);
            Class<?> letterbox = Class.forName("com.android.internal.statusbar.LetterboxDetails", false, loader);
            Method attributes = bar.getDeclaredMethod("onSystemBarAttributesChanged", int.class, int.class,
                    java.lang.reflect.Array.newInstance(appearance, 0).getClass(), boolean.class, int.class, int.class,
                    String.class, java.lang.reflect.Array.newInstance(letterbox, 0).getClass());
            for (Method event : new Method[]{reorient, windowState, show, hide, attributes}) {
                if (event.getReturnType() != void.class) throw new NoSuchMethodException(event.getName());
                hooks.add(module.hook(event).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                    Object result = chain.proceed();
                    if (Looper.myLooper() != Looper.getMainLooper() || !host.bottomStyle()
                            || (event != reorient && (int) chain.getArg(0) != Display.DEFAULT_DISPLAY)) return result;
                    Object owner = event == reorient ? host.ownerOf((View) chain.getThisObject(), this) : chain.getThisObject();
                    if (owner != null && host.immersive(owner)) redraw(owner);
                    return result;
                }));
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
            for (var hook : hooks) try { hook.unhook(); } catch (RuntimeException ignored) {}
            NavbarHost.log(module, "IMMERSIVE_HANDLE_REDRAW_UNAVAILABLE", failure);
        }
    }

    private void installSecondaryDraw(Class<?> bar, NavbarHost host) {
        try {
            Field secondary = bar.getDeclaredField("mOrientationHandle");
            Class<?> type = secondary.getType();
            if (!type.getName().equals(NAVIGATION + "gestural.QuickswitchOrientedNavHandle")
                    || !handleType.isAssignableFrom(type)) throw new NoSuchFieldException("Orientation handle");
            secondary.setAccessible(true);
            Field rotation = field(type, "mDeltaRotation", int.class);
            Method nativeBounds = type.getDeclaredMethod("computeHomeHandleBounds");
            Method draw = type.getDeclaredMethod("onDraw", Canvas.class);
            if (nativeBounds.getReturnType() != RectF.class || draw.getReturnType() != void.class)
                throw new NoSuchMethodException("Orientation handle drawing");
            nativeBounds.setAccessible(true);
            orientationHandle = secondary;
            module.hook(draw).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                View view = (View) chain.getThisObject();
                if (Looper.myLooper() != Looper.getMainLooper() || !host.bottomStyle()
                        || host.handleOwner(view, this, true) == null) return chain.proceed();
                if (!(view.getLayoutParams() instanceof WindowManager.LayoutParams params)
                        || params.type != NAVIGATION_BAR_PANEL) return chain.proceed();
                NavbarStore.HandleSize size = host.handleSize();
                if (size.heightDp() > 0) {
                    var bounds = (RectF) nativeBounds.invoke(view);
                    if (!drawSecondary((Canvas) chain.getArg(0), view, bounds, rotation.getInt(view), size, host.handleOpacity()))
                        return chain.proceed();
                }
                return null;
            });
            NavbarHost.log(module, "IMMERSIVE_ORIENTED_HANDLE_READY", null);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
            orientationHandle = null;
            NavbarHost.log(module, "IMMERSIVE_ORIENTED_HANDLE_UNAVAILABLE", failure);
        }
    }

    @SuppressWarnings("deprecation")
    private boolean drawSecondary(Canvas canvas, View view, RectF original, int rotation, NavbarStore.HandleSize size, NavbarStore.HandleOpacity opacities)
            throws IllegalAccessException {
        if (original == null || original.isEmpty() || view.getWidth() <= 0 || view.getHeight() <= 0) return false;
        var display = new Point();
        view.getDisplay().getRealSize(display);
        float length = Math.round(Math.min(display.x, display.y) * size.widthPercent(display.x > display.y) / 100f);
        float thickness = Math.round(size.heightDp() * view.getResources().getDisplayMetrics().density);
        var shape = new RectF();
        orientedBounds(shape, original, view.getWidth(), view.getHeight(), length, thickness, rotation);
        if (shape.isEmpty()) return false;
        boolean vertical = rotation == Surface.ROTATION_90 || rotation == Surface.ROTATION_270;
        float radius = vertical ? Math.min(shape.width(), shape.height() / 2f) : Math.min(shape.height(), shape.width() / 2f);
        float[] corners = switch (rotation) {
            case Surface.ROTATION_90 -> new float[]{0, 0, radius, radius, radius, radius, 0, 0};
            case Surface.ROTATION_270 -> new float[]{radius, radius, 0, 0, 0, 0, radius, radius};
            default -> new float[]{radius, radius, radius, radius, 0, 0, 0, 0};
        };
        var path = new Path();
        path.addRoundRect(shape, corners, Path.Direction.CW);
        var paint = new Paint((Paint) handlePaint.get(view));
        paint.setAlpha(Math.round(paint.getAlpha() * opacities.value(true, true)));
        canvas.drawPath(path, paint);
        return true;
    }

    static void orientedBounds(RectF result, RectF original, int width, int height, float length, float thickness, int rotation) {
        if (rotation == Surface.ROTATION_90 || rotation == Surface.ROTATION_270) {
            float h = Math.min(height, length), w = Math.min(width, thickness);
            float top = Math.max(0, Math.min(height - h, original.centerY() - h / 2));
            float left = rotation == Surface.ROTATION_90 ? 0 : width - w;
            result.set(left, top, left + w, top + h);
        } else {
            float w = Math.min(width, length), h = Math.min(height, thickness);
            float left = Math.max(0, Math.min(width - w, original.centerX() - w / 2));
            result.set(left, height - h, left + w, height);
        }
    }

    boolean ownsHandle(Object owner, View view, boolean secondary) throws ReflectiveOperationException {
        if (view.getDisplay() == null || view.getDisplay().getState() != Display.STATE_ON)
            return false;
        WindowInsets insets = view.getRootWindowInsets();
        if (insets == null) return false;
        return (secondary ? secondaryHandle(owner) : findHandle(owner)) == view;
    }

    private View secondaryHandle(Object owner) throws IllegalAccessException {
        return orientationHandle == null ? null : (View) orientationHandle.get(owner);
    }

    View navigationView(Object owner) throws IllegalAccessException { return (View) barView.get(owner); }

    private View findHandle(Object owner) throws ReflectiveOperationException {
        View view = navigationView(owner);
        if (view == null) return null;
        View layout = (View) currentView.get(view);
        if (layout == null) return null;
        if (handleId == 0) handleId = layout.getResources().getIdentifier("home_handle", "id", "com.android.systemui");
        View handle = handleId == 0 ? null : layout.findViewById(handleId);
        return handle != null && handle.getClass() == handleType ? handle : null;
    }

    View visibleHandle(Object owner) throws ReflectiveOperationException {
        View handle = findHandle(owner);
        if (handle == null || !handle.isAttachedToWindow() || !handle.isShown() || handle.getAlpha() <= 0
                || handle.getWindowVisibility() != View.VISIBLE || handle.getWidth() <= 0 || handle.getHeight() <= 0
                || handle.getDisplay() == null || handle.getDisplay().getState() != Display.STATE_ON
                || imeVisible.getBoolean(owner)) return null;
        var insets = handle.getRootWindowInsets();
        return insets != null && !insets.isVisible(WindowInsets.Type.ime()) ? handle : null;
    }

    @SuppressWarnings("deprecation")
    private View touchHandle(Object owner) throws ReflectiveOperationException {
        View handle = visibleHandle(owner);
        if (handle == null || handle.getResources().getConfiguration().orientation != Configuration.ORIENTATION_PORTRAIT)
            return null;
        View view = navigationView(owner);
        Object panelState = panel.get(view);
        if (panelState == null || !(boolean) overviewEnabled.invoke(view) || (boolean) panelExpanded.invoke(panelState))
            return null;
        KeyguardManager keyguard = handle.getContext().getSystemService(KeyguardManager.class);
        if (keyguard == null || keyguard.isKeyguardLocked()) return null;
        var displaySize = new Point();
        handle.getDisplay().getRealSize(displaySize);
        int[] position = new int[2];
        handle.getLocationOnScreen(position);
        return position[1] + handle.getHeight() == displaySize.y && touchDepth(handle) > 0 ? handle : null;
    }

    private int touchDepth(View handle) throws IllegalAccessException {
        int maxDepth = Math.round(MAX_TOUCH_HEIGHT_DP * handle.getResources().getDisplayMetrics().density);
        float nativeDepth = bottom.getFloat(handle) + 2 * radius.getFloat(handle);
        return Math.min(maxDepth, (int) Math.ceil(nativeDepth));
    }

    void keepGestureInNavigationWindow(Object owner, WindowManager.LayoutParams params)
            throws ReflectiveOperationException {
        // A slippery window can hand the drag to the underlying app as a fresh DOWN.
        if ((params.gravity & Gravity.VERTICAL_GRAVITY_MASK) == Gravity.BOTTOM && touchHandle(owner) != null)
            params.flags &= ~FLAG_SLIPPERY;
    }

    private void reserveTouch(Object owner, Region region) throws ReflectiveOperationException {
        View handle = touchHandle(owner);
        if (handle == null || !(handle.getRootView().getLayoutParams() instanceof WindowManager.LayoutParams params)
                || (params.flags & FLAG_SLIPPERY) != 0) return;
        int[] location = new int[2];
        handle.getLocationInWindow(location);
        reserveStrip(region, location[0], location[1], handle.getWidth(), handle.getHeight(), touchDepth(handle));
    }

    static void reserveStrip(Region region, int left, int top, int width, int height, int depth) {
        if (width <= 0 || height <= 0 || depth <= 0) return;
        int bottom = top + height;
        region.op(left, bottom - Math.min(height, depth), left + width, bottom, Region.Op.UNION);
    }

    void redraw(Object owner) { refresh(owner, false); }
    void refresh(Object owner) { refresh(owner, true); }

    private void refresh(Object owner, boolean layout) {
        if (owner == null) return;
        try {
            View handle = findHandle(owner);
            if (handle != null) handle.invalidate();
            View secondary = secondaryHandle(owner);
            if (secondary != null) secondary.invalidate();
            View view = navigationView(owner);
            BottomHandle previous = bottomHandles.remove(view);
            if (previous != null) view.getOverlay().remove(previous);
            if (layout && view != null && view.isAttachedToWindow()) {
                updateSlippery.invoke(view);
                view.requestLayout();
            }
        } catch (ReflectiveOperationException | RuntimeException failure) {
            NavbarHost.log(module, "IMMERSIVE_HANDLE_REFRESH_UNAVAILABLE", failure);
        }
    }

    @SuppressWarnings("deprecation")
    private void drawInBar(View bar, View handle, NavbarStore.HandleSize size, boolean highlighted, NavbarStore.HandleOpacity opacities)
            throws IllegalAccessException {
        BottomHandle drawable = bottomHandles.get(bar);
        if (drawable == null) {
            drawable = new BottomHandle();
            bottomHandles.put(bar, drawable);
            bar.getOverlay().add(drawable);
        }
        var display = new Point();
        handle.getDisplay().getRealSize(display);
        float width = Math.min(bar.getWidth(), Math.round(Math.min(display.x, display.y)
                * size.widthPercent(display.x > display.y) / 100f));
        float height = Math.min(bar.getHeight(), Math.round(size.heightDp() * bar.getResources().getDisplayMetrics().density));
        float opacity = opacities.value(display.x > display.y, highlighted);
        drawable.update(bar, handle, (Paint) handlePaint.get(handle), width, height, opacity);
    }

    private static final class BottomHandle extends Drawable {
        private WeakReference<View> handle = new WeakReference<>(null);
        private final Path path = new Path();
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

        void update(View bar, View view, Paint source, float width, float height, float opacity) {
            handle = new WeakReference<>(view);
            int bottom = bar.getHeight();
            float radius = Math.min(height, width / 2);
            float left = (bar.getWidth() - width) / 2;
            paint.set(source);
            paint.setAlpha(Math.round(source.getAlpha() * opacity));
            path.rewind();
            path.addRoundRect(new RectF(left, bottom - height, left + width, bottom),
                    new float[]{radius, radius, radius, radius, 0, 0, 0, 0}, Path.Direction.CW);
            setBounds(0, 0, bar.getWidth(), bottom);
            invalidateSelf();
        }

        @Override public void draw(Canvas canvas) {
            View source = handle.get();
            if (source == null || !source.isShown() || source.getAlpha() <= 0
                    || source.getDisplay() == null || source.getDisplay().getState() != Display.STATE_ON) return;
            WindowInsets insets = source.getRootWindowInsets();
            if (insets == null) return;
            int opacity = paint.getAlpha();
            paint.setAlpha(Math.round(opacity * source.getAlpha()));
            canvas.drawPath(path, paint);
            paint.setAlpha(opacity);
        }

        @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); }
        @Override public void setColorFilter(ColorFilter filter) { paint.setColorFilter(filter); }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    private static Field field(Class<?> owner, String name, Class<?> type) throws ReflectiveOperationException {
        Field field = owner.getDeclaredField(name);
        if (field.getType() != type) throw new NoSuchFieldException(name);
        field.setAccessible(true);
        return field;
    }
}
