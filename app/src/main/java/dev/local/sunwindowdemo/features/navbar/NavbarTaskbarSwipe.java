package dev.local.sunwindowdemo.features.navbar;

import android.app.KeyguardManager;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Point;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.ColorDrawable;
import android.hardware.display.DisplayManager;
import android.os.Looper;
import android.os.Handler;
import android.view.Display;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowManager;
import io.github.libxposed.api.XposedModule;

/** Stationary landscape handle; dismissed as soon as Quickstep owns an upward gesture. */
final class NavbarTaskbarSwipe implements DisplayManager.DisplayListener {
    private static final int NAVIGATION_BAR_PANEL = 2024;
    private final NavbarTaskbarHost host;
    private final XposedModule module;
    private final NavbarTaskbarSampling sampling;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable sync = this::syncResting;
    private DisplayManager displays;
    private WindowManager manager;
    private boolean failedResting;
    private SwipeView panel;
    private int rotation;
    private Integer lastColor;

    void connect(Context context) {
        displays = context.getSystemService(DisplayManager.class);
        if (displays != null) try {
            displays.registerDisplayListener(this, main);
        } catch (RuntimeException failure) {
            NavbarHost.log(module, "IMMERSIVE_TASKBAR_DISPLAY_LISTENER_UNAVAILABLE", failure);
        }
    }

    void requestSync() {
        failedResting = false;
        main.removeCallbacks(sync);
        main.post(sync);
    }

    static Context panelContext(Context context, Display display) {
        return context.getApplicationContext().createWindowContext(display, NAVIGATION_BAR_PANEL, null);
    }

    NavbarTaskbarSwipe(XposedModule module, NavbarTaskbarHost host, ClassLoader loader) {
        this.host = host;
        this.module = module;
        sampling = NavbarTaskbarSampling.resolve(module, loader);
    }

    static NavbarTaskbarSwipe install(XposedModule module, ClassLoader loader, NavbarTaskbarHost host) {
        return new NavbarTaskbarSwipe(module, host, loader);
    }

    private boolean show(NavbarTaskbarHost.SwipeSource owner) {
        View source = owner.view();
        Context context = panelContext(source.getContext(), source.getDisplay());
        KeyguardManager keyguard = context.getSystemService(KeyguardManager.class);
        manager = context.getSystemService(WindowManager.class);
        if (keyguard == null || keyguard.isKeyguardLocked() || displays == null || manager == null) return false;
        rotation = source.getDisplay().getRotation();
        int flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                | WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED;
        // Reserve the supported maximum so live height changes never clip or resize the surface.
        int height = Math.max(1, Math.round(NavbarStore.MAX_HEIGHT * source.getResources().getDisplayMetrics().density));
        var params = new WindowManager.LayoutParams(-1, height,
                NAVIGATION_BAR_PANEL, flags, PixelFormat.TRANSLUCENT);
        params.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        params.setFitInsetsTypes(0);
        params.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
        params.setTitle("Taskbar immersive handle");
        panel = new SwipeView(context, source);
        manager.addView(panel, params);
        NavbarHost.log(module, "IMMERSIVE_TASKBAR_SWIPE_PANEL_SHOWN", null);
        return true;
    }

    void syncResting() {
        if (panel != null && !panel.source.isAttachedToWindow()) dismiss();
        if (!host.wantsRestingHandle()) {
            failedResting = false;
            dismiss();
            return;
        }
        if (failedResting) return;
        try {
            NavbarTaskbarHost.SwipeSource source = host.handleForSwipe();
            if (source == null) { dismiss(); return; }
            if (panel != null && panel.source != source.view()) dismiss();
            if (panel == null) show(source);
            else {
                panel.invalidate();
            }
        } catch (ReflectiveOperationException | RuntimeException failure) {
            dismiss();
            failedResting = true;
            NavbarHost.log(module, "IMMERSIVE_TASKBAR_RESTING_HANDLE_UNAVAILABLE", failure);
        }
    }

    void dismiss() {
        SwipeView previous = panel;
        if (previous == null) return;
        panel = null;
        previous.stopSampling();
        host.setSwipeHandleReplaced(previous.source, false);
        WindowManager previousManager = manager;
        manager = null;
        try {
            previousManager.removeViewImmediate(previous);
        } catch (IllegalArgumentException ignored) {
            // WindowManager may already have detached the panel.
        }
    }

    @Override public void onDisplayAdded(int id) {}
    @Override public void onDisplayRemoved(int id) { if (id == Display.DEFAULT_DISPLAY) dismiss(); }
    @Override public void onDisplayChanged(int id) {
        if (id != Display.DEFAULT_DISPLAY || displays == null) return;
        Display display = displays.getDisplay(id);
        if (panel != null && (display == null || display.getState() != Display.STATE_ON || display.getRotation() != rotation))
            dismiss();
        // Remain subscribed after dismissal: rotation can leave the SysUI flags unchanged.
        failedResting = false;
        if (display != null && display.getState() == Display.STATE_ON) requestSync();
    }

    private final class SwipeView extends View {
        private final View source;
        private final RectF shape = new RectF();
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        private final float[] radii = new float[8];
        private final Point displaySize = new Point();
        private final Rect samplingRegion = new Rect();
        private final int[] screenPosition = new int[2];
        private final Runnable sample = this::updateSampling;
        private Object sampler;
        private final NavbarColorTransition color;
        private boolean replacing, sampleQueued, samplingFailed;
        private float opacity = host.handleOpacity().value(true, host.navigationHighlighted());
        private float targetOpacity = opacity;
        private ValueAnimator opacityAnimator;

        SwipeView(Context context, View source) {
            super(context);
            this.source = source;
            int initial = lastColor != null ? lastColor : ((ColorDrawable) source.getBackground()).getColor();
            color = new NavbarColorTransition(initial);
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        }

        @Override public WindowInsets onApplyWindowInsets(WindowInsets insets) {
            if (insets.isVisible(WindowInsets.Type.ime())) post(() -> {
                if (panel == this) dismiss();
            });
            return super.onApplyWindowInsets(insets);
        }

        private void updateSampling() {
            sampleQueued = false;
            if (panel != this || !host.canDrawLandscapePanel() || !isAttachedToWindow()) return;
            try {
                if (sampler == null) {
                    sampler = sampling.create(this, host.samplingExecutor(), samplingRegion, dark -> {
                        if (panel == this) {
                            color.offer(dark ? Color.WHITE : Color.BLACK, android.os.SystemClock.uptimeMillis());
                            invalidate();
                        }
                    });
                }
                sampling.setRegion(sampler, samplingRegion);
            } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
                samplingFailed = true;
                NavbarHost.log(module, "IMMERSIVE_TASKBAR_LUMA_START_FAILED", failure);
            }
        }

        void stopSampling() {
            removeCallbacks(sample);
            if (opacityAnimator != null) opacityAnimator.cancel();
            // The native helper stops and destroys its listener when this view detaches.
            sampler = null;
        }

        @SuppressWarnings("deprecation")
        @Override protected void onDraw(Canvas canvas) {
            Display display = getDisplay();
            WindowInsets insets = source.getRootWindowInsets();
            if (panel != this || !host.wantsRestingHandle() || display == null || display.getState() != Display.STATE_ON
                    || display.getRotation() != rotation || (insets != null && insets.isVisible(WindowInsets.Type.ime()))
                    || !(source.getBackground() instanceof ColorDrawable background)) return;
            display.getRealSize(displaySize);
            if (displaySize.x <= displaySize.y) return;
            float density = getResources().getDisplayMetrics().density;
            if (!replacing) {
                replacing = true;
                host.setSwipeHandleReplaced(source, true);
            }
            float width = Math.min(getWidth(), Math.round(displaySize.y * host.handleSize().widthPercent(true) / 100f));
            float height = Math.round(density * host.handleSize().heightDp());
            shape.set((getWidth() - width) / 2f, getHeight() - height, (getWidth() + width) / 2f, getHeight());
            if (sampling != null && !samplingFailed) {
                getLocationOnScreen(screenPosition);
                samplingRegion.set((int) shape.left, (int) shape.top, (int) Math.ceil(shape.right),
                        (int) Math.ceil(shape.bottom));
                samplingRegion.offset(screenPosition[0], screenPosition[1]);
                if (!sampleQueued && !samplingRegion.isEmpty()) {
                    sampleQueued = post(sample);
                }
            }
            float radius = Math.min(shape.height(), shape.width() / 2f);
            int drawnColor = color.value(android.os.SystemClock.uptimeMillis());
            lastColor = drawnColor;
            if (color.isRunning()) postInvalidateOnAnimation();
            paint.setColor(drawnColor);
            updateOpacity();
            paint.setAlpha(Math.round(Color.alpha(drawnColor) * opacity));
            path.rewind();
            radii[0] = radii[1] = radii[2] = radii[3] = radius;
            path.addRoundRect(shape, radii, Path.Direction.CW);
            canvas.drawPath(path, paint);
        }

        private void updateOpacity() {
            float desired = host.handleOpacity().value(true, host.navigationHighlighted());
            if (desired == targetOpacity) return;
            targetOpacity = desired;
            if (opacityAnimator != null) opacityAnimator.cancel();
            opacityAnimator = ValueAnimator.ofFloat(opacity, desired);
            opacityAnimator.setDuration(120);
            opacityAnimator.addUpdateListener(animation -> {
                opacity = (float) animation.getAnimatedValue();
                invalidate();
            });
            opacityAnimator.start();
        }
    }
}
