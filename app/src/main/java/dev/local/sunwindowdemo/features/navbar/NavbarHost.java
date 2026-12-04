package dev.local.sunwindowdemo.features.navbar;

import android.app.Application;
import android.app.Instrumentation;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.database.ContentObserver;
import android.graphics.Canvas;
import android.graphics.Insets;
import android.graphics.Point;
import android.graphics.drawable.Drawable;
import android.hardware.display.DisplayManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.view.Display;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import io.github.libxposed.api.*;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Map;
import java.util.WeakHashMap;

/** Immersive layout for the native navigation bar and its optional handle hooks. */
final class NavbarHost {
    private static final String TAG = "NativeNavbar";
    private final Handler main = new Handler(Looper.getMainLooper());
    // All controller access, configuration publication and layout mutation stay on the main thread.
    private final Map<Object, Context> bars = new WeakHashMap<>();
    private final Map<Drawable, java.lang.ref.WeakReference<Object>> backgrounds = new WeakHashMap<>();
    private final Field context, navigationMode, transitions, background, providedInsets;
    private final Method reposition, providerType, setInsetsSize;
    private Handler reader;
    private Application application;
    private XposedModule module;
    private boolean enabled, bottomStyle, observing;
    private NavbarHandleHost handleHost;
    private NavbarShadeVisibility shadeVisibility;
    private final Runnable reload = this::readSettings;
    private final Runnable refresh = this::refreshBars;
    private final Runnable redrawHandles = () -> {
        if (bottomStyle() && handleHost != null) new ArrayList<>(bars.keySet()).forEach(handleHost::redraw);
    };

    NavbarHost(Class<?> bar, Class<?> provider) throws ReflectiveOperationException {
        context = bar.getDeclaredField("mContext");
        navigationMode = bar.getDeclaredField("mNavBarMode");
        transitions = bar.getDeclaredField("mNavigationBarTransitions");
        background = transitions.getType().getSuperclass().getDeclaredField("mBarBackground");
        transitions.setAccessible(true);
        background.setAccessible(true);
        reposition = bar.getDeclaredMethod("repositionNavigationBar", int.class);
        context.setAccessible(true);
        navigationMode.setAccessible(true);
        reposition.setAccessible(true);
        providedInsets = WindowManager.LayoutParams.class.getField("providedInsets");
        providerType = provider.getMethod("getType");
        setInsetsSize = provider.getMethod("setInsetsSize", Insets.class);
    }

    static NavbarHost install(XposedModule module, ClassLoader loader) {
        var hooks = new ArrayList<XposedInterface.HookHandle>();
        try {
            Class<?> bar = Class.forName("com.android.systemui.navigationbar.views.NavigationBar", false, loader);
            NavbarHost host = new NavbarHost(bar,
                    Class.forName("android.view.InsetsFrameProvider", false, loader));
            Method layout = bar.getDeclaredMethod("getBarLayoutParamsForRotation", int.class);
            layout.setAccessible(true);
            if (layout.getReturnType() != WindowManager.LayoutParams.class)
                throw new NoSuchMethodException("NavigationBar layout return type");
            Method init = bar.getDeclaredMethod("onInit");
            Method draw = host.background.getType().getDeclaredMethod("draw", Canvas.class);
            Method applicationCreate = Instrumentation.class.getDeclaredMethod("callApplicationOnCreate", Application.class);
            host.module = module;
            log(module, "IMMERSIVE_PREFLIGHT_READY", null);
            for (Method caller : new Method[]{host.reposition, init}) {
                boolean result = module.deoptimize(caller);
                log(module, "IMMERSIVE_DEOPT method=" + caller.getName() + " result=" + result, null);
                if (!result) throw new IllegalStateException("Navigation caller deoptimize failed: " + caller.getName());
            }
            hooks.add(module.hook(layout).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                Object result = chain.proceed();
                host.onLayout(chain.getThisObject(), (WindowManager.LayoutParams) result, (int) chain.getArg(0));
                return result;
            }));
            hooks.add(module.hook(draw).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                Drawable drawable = (Drawable) chain.getThisObject();
                if (!host.hideBackground(drawable)) return chain.proceed();
                Canvas canvas = (Canvas) chain.getArg(0);
                int save = canvas.save();
                try {
                    canvas.clipRect(0, 0, 0, 0);
                    // Run native animation/time/invalidation logic without painting the backdrop.
                    return chain.proceed();
                } finally { canvas.restoreToCount(save); }
            }));
            hooks.add(module.hook(applicationCreate).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                Object result = chain.proceed();
                host.connect((Application) chain.getArg(0));
                return result;
            }));
            host.handleHost = NavbarHandleHost.install(module, loader, bar, host);
            host.shadeVisibility = NavbarShadeVisibility.install(module, loader, host, hooks);
            NavbarTransientBars.install(module, loader, () -> host.application);
            log(module, "IMMERSIVE_HOOK_READY hooks=" + hooks.size(), null);
            return host;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            for (var hook : hooks) try { hook.unhook(); } catch (RuntimeException ignored) {}
            log(module, "IMMERSIVE_INSTALL_FAILED rolledBack=" + hooks.size(), error);
            return null;
        }
    }

    static boolean eligible(boolean enabled, Display display, int navigationMode) {
        return enabled && display != null && display.getDisplayId() == Display.DEFAULT_DISPLAY
                && navigationMode == 2;
    }

    Object handleOwner(View handle, NavbarHandleHost handles, boolean secondary) throws ReflectiveOperationException {
        for (Object controller : bars.keySet()) {
            if (controller != null && immersive(controller) && handles.ownsHandle(controller, handle, secondary))
                return controller;
        }
        return null;
    }

    Object ownerOf(View view, NavbarHandleHost handles) throws IllegalAccessException {
        for (Object controller : bars.keySet()) {
            if (controller != null && handles.navigationView(controller) == view) return controller;
        }
        return null;
    }

    boolean immersive(Object controller) throws ReflectiveOperationException {
        Context owner = bars.get(controller);
        return owner != null && eligible(enabled, owner.getDisplay(), navigationMode.getInt(controller));
    }

    private NavbarStore.HandleSize handleSize = NavbarStore.DEFAULT_SIZE;
    NavbarStore.HandleSize handleSize() { return handleSize; }
    private NavbarStore.HandleOpacity handleOpacity = NavbarStore.DEFAULT_OPACITY;
    NavbarStore.HandleOpacity handleOpacity() { return handleOpacity; }
    boolean bottomStyle() { return enabled && bottomStyle; }

    void onLayout(Object controller, WindowManager.LayoutParams params, int rotation) throws ReflectiveOperationException {
        if (Looper.myLooper() != Looper.getMainLooper()) return;
        Context owner = (Context) context.get(controller);
        if (bars.put(controller, owner) == null) log(module, "IMMERSIVE_BAR_SEEN mode="
                + navigationMode.getInt(controller), null);
        Drawable drawable = (Drawable) background.get(transitions.get(controller));
        if (drawable != null) backgrounds.put(drawable, new java.lang.ref.WeakReference<>(controller));
        if (eligible(enabled, owner.getDisplay(), navigationMode.getInt(controller))) {
            applyNavigationInset(params, immersiveNavigationInsets(owner.getDisplay(), rotation, params.gravity));
            if (handleHost != null) handleHost.keepGestureInNavigationWindow(controller, params);
        }
    }

    boolean hideBackground(Drawable drawable) throws ReflectiveOperationException {
        if (Looper.myLooper() != Looper.getMainLooper()) return false;
        var reference = backgrounds.get(drawable);
        Object controller = reference == null ? null : reference.get();
        return controller != null && eligible(enabled, ((Context) context.get(controller)).getDisplay(),
                navigationMode.getInt(controller));
    }

    // Each native call builds fresh params, including all rotations. Disabled calls return them untouched.
    @SuppressWarnings("deprecation")
    static Insets immersiveNavigationInsets(Display display, int rotation, int gravity) {
        if ((gravity & Gravity.VERTICAL_GRAVITY_MASK) != Gravity.BOTTOM) return Insets.NONE;
        var size = new Point();
        display.getRealSize(size);
        if (size.x == size.y) return Insets.NONE;
        // Each provider may be for the next rotation, while Display still describes the current one.
        boolean perpendicular = ((display.getRotation() ^ rotation) & 1) != 0;
        boolean landscape = perpendicular ? size.y > size.x : size.x > size.y;
        // An empty frame loses the side used by the native show/hide animation.
        return landscape ? Insets.of(0, 0, 0, 1) : Insets.NONE;
    }

    void applyNavigationInset(WindowManager.LayoutParams params, Insets size) throws ReflectiveOperationException {
        Object[] providers = (Object[]) providedInsets.get(params);
        if (providers == null) return;
        for (Object provider : providers) {
            if (provider != null && (Integer) providerType.invoke(provider) == WindowInsets.Type.navigationBars()) {
                // Keep IME InsetsSizeOverrides, minimal cutout policy, source flags and gesture providers intact.
                setInsetsSize.invoke(provider, size);
            }
        }
    }

    void connect(Application app) {
        if (!"com.android.systemui".equals(app.getPackageName())) return;
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post(() -> connect(app));
            return;
        }
        if (application != null) return;
        application = app;
        if (handleHost != null) watchWakeAndUnlock(app, main, redrawHandles, module);
        log(module, "IMMERSIVE_CONNECTED", null);
        HandlerThread thread = new HandlerThread("NativeNavbarConfig");
        thread.start();
        reader = new Handler(thread.getLooper());
        reader.post(reload);
    }

    static void watchWakeAndUnlock(Application app, Handler main, Runnable redraw, XposedModule module) {
        DisplayManager displays = app.getSystemService(DisplayManager.class);
        if (displays == null) return;
        try {
            Display initial = displays.getDisplay(Display.DEFAULT_DISPLAY);
            displays.registerDisplayListener(new DisplayManager.DisplayListener() {
                private boolean screenOn = initial != null && initial.getState() == Display.STATE_ON;
                @Override public void onDisplayAdded(int displayId) {}
                @Override public void onDisplayRemoved(int displayId) {}
                @Override public void onDisplayChanged(int displayId) {
                    if (displayId != Display.DEFAULT_DISPLAY) return;
                    Display display = displays.getDisplay(displayId);
                    boolean wasOn = screenOn;
                    screenOn = display != null && display.getState() == Display.STATE_ON;
                    if (screenOn && !wasOn) redraw.run();
                }
            }, main);
            app.registerReceiver(new BroadcastReceiver() {
                @Override public void onReceive(Context context, Intent intent) {
                    if (!Intent.ACTION_USER_PRESENT.equals(intent.getAction())) return;
                    Display display = displays.getDisplay(Display.DEFAULT_DISPLAY);
                    if (display != null && display.getState() == Display.STATE_ON) redraw.run();
                }
            }, new IntentFilter(Intent.ACTION_USER_PRESENT), null, main, Context.RECEIVER_EXPORTED);
        } catch (RuntimeException failure) {
            log(module, "IMMERSIVE_HANDLE_WAKE_REDRAW_UNAVAILABLE", failure);
        }
    }

    private void readSettings() {
        reader.removeCallbacks(reload);
        boolean next = false, nextBottomStyle = false;
        NavbarStore.HandleSize nextSize = NavbarStore.DEFAULT_SIZE;
        NavbarStore.HandleOpacity nextOpacity = NavbarStore.DEFAULT_OPACITY;
        try {
            if (!observing) {
                application.getContentResolver().registerContentObserver(NavbarProvider.URI, false,
                        new ContentObserver(reader) {
                            @Override public void onChange(boolean selfChange) {
                                reader.removeCallbacks(reload);
                                reader.post(reload);
                            }
                        });
                observing = true;
            }
            Bundle settings = application.getContentResolver().call(NavbarProvider.URI, "system", null, null);
            if (settings == null) throw new IllegalStateException("No navbar system snapshot");
            next = settings.getBoolean("enabled", false);
            nextBottomStyle = settings.getBoolean(NavbarStore.BOTTOM_STYLE, false);
            nextSize = NavbarStore.handleSize(settings);
            nextOpacity = NavbarStore.handleOpacity(settings);
            log(module, "IMMERSIVE_CONFIG enabled=" + next + " observing=" + observing, null);
        } catch (RuntimeException error) {
            // Provider restart/unlock failure must restore native layout rather than leave stale immersion on.
            log(module, "IMMERSIVE_CONFIG_UNAVAILABLE", error);
            reader.postDelayed(reload, 5000);
        }
        boolean desired = next, desiredBottomStyle = nextBottomStyle;
        NavbarStore.HandleSize size = nextSize;
        NavbarStore.HandleOpacity opacity = nextOpacity;
        main.post(() -> applySettings(desired, desiredBottomStyle, size, opacity));
    }

    void applySettings(boolean desired, boolean desiredBottomStyle, NavbarStore.HandleSize size, NavbarStore.HandleOpacity opacity) {
        if (Looper.myLooper() != Looper.getMainLooper())
            throw new IllegalStateException("Navigation layout requires main thread");
        if (enabled == desired && bottomStyle == desiredBottomStyle && handleSize.equals(size) && handleOpacity.equals(opacity)) return;
        handleSize = size;
        handleOpacity = opacity;
        boolean layoutChanged = enabled != desired;
        enabled = desired;
        bottomStyle = desiredBottomStyle;
        if (!layoutChanged) {
            if (handleHost != null) bars.keySet().forEach(handleHost::redraw);
            return;
        }
        log(module, "IMMERSIVE_APPLY enabled=" + enabled + " bars=" + bars.size(), null);
        refreshBars();
        if (desired) syncShadeVisibility(null);
    }

    void syncShadeVisibility(WindowInsetsController requestingController) {
        if (!enabled || shadeVisibility == null || Looper.myLooper() != Looper.getMainLooper()) return;
        try {
            if (shadeVisibility.sync(requestingController) && bottomStyle() && handleHost != null) {
                main.removeCallbacks(redrawHandles);
                main.post(redrawHandles);
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            log(module, "IMMERSIVE_SHADE_SYNC_UNAVAILABLE", error);
        }
    }

    private void refreshBars() {
        main.removeCallbacks(refresh);
        boolean retry = false;
        int updated = 0;
        for (var entry : new ArrayList<>(bars.entrySet())) {
            Context owner = entry.getValue();
            Display display = owner.getDisplay();
            if (display == null || display.getDisplayId() != Display.DEFAULT_DISPLAY) continue;
            try {
                // Native reposition rebuilds the current params and paramsForRotation[0..3], on BOTH edges.
                reposition.invoke(entry.getKey(), display.getRotation());
                if (handleHost != null) handleHost.refresh(entry.getKey());
                updated++;
            } catch (ReflectiveOperationException | RuntimeException error) {
                retry = true;
                log(module, "IMMERSIVE_UPDATE_UNAVAILABLE", error);
            }
        }
        for (Drawable drawable : new ArrayList<>(backgrounds.keySet())) drawable.invalidateSelf();
        log(module, "IMMERSIVE_REFRESH updated=" + updated + " retry=" + retry, null);
        if (retry) main.postDelayed(refresh, 5000);
    }

    static void log(XposedModule module, String event, Throwable error) {
        // Use the framework logger so startup failures survive logcat buffer rotation in LSP exports.
        if (module == null) return;
        try {
            if (error == null) module.log(android.util.Log.INFO, TAG, event);
            else module.log(android.util.Log.ERROR, TAG, event, error);
        } catch (RuntimeException ignored) {}
    }
}
