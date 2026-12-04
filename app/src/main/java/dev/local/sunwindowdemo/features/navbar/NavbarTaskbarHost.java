package dev.local.sunwindowdemo.features.navbar;

import android.app.Application;
import android.app.Activity;
import android.app.Instrumentation;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.database.ContentObserver;
import android.graphics.Canvas;
import android.graphics.Insets;
import android.graphics.drawable.Drawable;
import android.os.*;
import android.view.Display;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowManager;
import io.github.libxposed.api.*;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.concurrent.Executor;
import java.util.*;

/** The verified Pixel launcher, not SystemUI, owns the phone navigation source on this target. */
public final class NavbarTaskbarHost {
    private static final long NAV_BAR_HIDDEN = 1L << 1;
    // Native QuickStep flags for pinning, shade, keyguard, disabled Home, IME, doze and dreams.
    private static final long VISUAL_BLOCKS = (1L << 0) | (1L << 2) | (1L << 3) | (1L << 6) | (1L << 8)
            | (1L << 9) | (1L << 11) | (1L << 18) | (1L << 21) | (1L << 27) | (1L << 30);
    private static volatile NavbarTaskbarHost connectedHost;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Set<Object> controllers = Collections.newSetFromMap(new WeakHashMap<>());
    private final Set<View> observedLayers = Collections.newSetFromMap(new WeakHashMap<>());
    private final Map<Object, WeakReference<Object>> backgrounds = new WeakHashMap<>();
    private final Field context, destroyed, dragLayer, renderer, ownerControllers, navButtons, transitions, background, windowManager, windowLayout;
    private final Method refreshInsets, gestureNav, providerType, setInsetsSize;
    private XposedModule module;
    private Application application;
    private Handler reader;
    private boolean enabled, bottomStyle, observing, transientNavigation;
    private Object activeSwipe;
    private long visualFlags;
    private boolean launcherReached;
    private boolean launcherVisible;
    private final Runnable dimAfterTransient = () -> updateTransientNavigation(false);
    private final Runnable expireSwipe = () -> updateSwipe(activeSwipe, false, false);
    private NavbarTaskbarHandleHost handleHost;
    private NavbarTaskbarSwipe swipePanel;
    private final Runnable reload = this::readSettings;
    private final Runnable refresh = this::refreshControllers;

    NavbarTaskbarHost(Class<?> controller, Class<?> provider) throws ReflectiveOperationException {
        context = field(controller, "context");
        Class<?> owner = context.getType();
        destroyed = field(owner, "mIsDestroyed");
        dragLayer = field(owner, "mDragLayer");
        windowManager = field(owner, "mWindowManager");
        windowLayout = field(owner, "mWindowLayoutParams");
        renderer = field(dragLayer.getType(), "mBackgroundRenderer");
        ownerControllers = field(owner, "mControllers");
        navButtons = field(ownerControllers.getType(), "navbarButtonsViewController");
        transitions = field(navButtons.getType(), "mTaskbarTransitions");
        background = field(transitions.getType().getSuperclass(), "mBarBackground");
        gestureNav = owner.getDeclaredMethod("isGestureNav");
        gestureNav.setAccessible(true);
        refreshInsets = controller.getDeclaredMethod("onTaskbarOrBubblebarWindowHeightOrInsetsChanged");
        refreshInsets.setAccessible(true);
        providerType = provider.getMethod("getType");
        setInsetsSize = provider.getMethod("setInsetsSize", Insets.class);
    }

    static NavbarTaskbarHost install(XposedModule module, ClassLoader loader) {
        var hooks = new ArrayList<XposedInterface.HookHandle>();
        try {
            Class<?> controller = Class.forName("com.android.launcher3.taskbar.TaskbarInsetsController", false, loader);
            Class<?> provider = Class.forName("android.view.InsetsFrameProvider", false, loader);
            NavbarTaskbarHost host = new NavbarTaskbarHost(controller, provider);
            host.module = module;
            NavbarRotationRecovery.install(module, loader);
            // Both archived launchers retain provider at argument zero; QPR2 adds gravity/cutout inputs.
            Method setter = providerSetter(controller, provider);
            setter.setAccessible(true);
            Method rendererDraw = host.renderer.getType().getDeclaredMethod("draw", Canvas.class);
            Method backgroundDraw = host.background.getType().getDeclaredMethod("draw", Canvas.class);
            Method dispatchDraw = host.dragLayer.getType().getDeclaredMethod("dispatchDraw", Canvas.class);
            dispatchDraw.setAccessible(true);
            if (!module.deoptimize(host.refreshInsets) || !module.deoptimize(dispatchDraw))
                throw new IllegalStateException("Taskbar native caller deoptimize failed");
            int gravityArgument = setter.getParameterCount() - 2;
            hooks.add(module.hook(setter).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                Object result = chain.proceed();
                host.onProvider(chain.getThisObject(), chain.getArg(0),
                        (int) chain.getArg(gravityArgument), (int) chain.getArg(gravityArgument + 1));
                return result;
            }));
            for (Method draw : new Method[]{rendererDraw, backgroundDraw}) {
                hooks.add(module.hook(draw).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                    if (!host.hideBackground(chain.getThisObject())) return chain.proceed();
                    Canvas canvas = (Canvas) chain.getArg(0);
                    int save = canvas.save();
                    try {
                        canvas.clipRect(0, 0, 0, 0);
                        return chain.proceed();
                    } finally { canvas.restoreToCount(save); }
                }));
            }
            hooks.add(module.hook(Instrumentation.class.getDeclaredMethod("callApplicationOnCreate", Application.class))
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                        Object result = chain.proceed();
                        host.connect((Application) chain.getArg(0));
                        return result;
                    }));
            host.handleHost = NavbarTaskbarHandleHost.install(module, loader, host, host.dragLayer.getType(),
                    host.context.getType(), host.ownerControllers.getType());
            if (host.handleHost != null) {
                host.swipePanel = NavbarTaskbarSwipe.install(module, loader, host);
                if (host.swipePanel != null) host.watchVisualFlags();
            }
            NavbarHost.log(module, "IMMERSIVE_TASKBAR_READY hooks=" + hooks.size(), null);
            return host;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            for (var hook : hooks) try { hook.unhook(); } catch (RuntimeException ignored) {}
            NavbarHost.log(module, "IMMERSIVE_TASKBAR_INSTALL_FAILED", error);
            return null;
        }
    }

    static Method providerSetter(Class<?> controller, Class<?> provider) throws NoSuchMethodException {
        try { return controller.getDeclaredMethod("setProviderInsets", provider, int.class, int.class); }
        catch (NoSuchMethodException qpr2) {
            return controller.getDeclaredMethod("setProviderInsets", provider, int.class, int.class, int.class, int.class);
        }
    }

    private static Field field(Class<?> owner, String name) throws ReflectiveOperationException {
        Field result = owner.getDeclaredField(name);
        result.setAccessible(true);
        return result;
    }

    Object ownerFor(View child) throws IllegalAccessException {
        if (child == null) return null;
        for (Object controller : controllers) {
            if (controller == null) continue;
            Object owner = context.get(controller);
            View layer = (View) dragLayer.get(owner);
            if (layer != null && layer.getRootView() == child.getRootView()) return owner;
        }
        return null;
    }

    Object ownerForInsets(Object listener, Field insetsComputer) throws IllegalAccessException {
        for (Object controller : controllers) {
            if (controller == null) continue;
            Object owner = context.get(controller);
            Object layer = dragLayer.get(owner);
            if (layer != null && insetsComputer.get(layer) == listener) return owner;
        }
        return null;
    }

    View layer(Object owner) throws IllegalAccessException { return (View) dragLayer.get(owner); }
    Object nativeControllers(Object owner) throws IllegalAccessException { return ownerControllers.get(owner); }
    WindowManager.LayoutParams nativeParams(Object owner) throws IllegalAccessException {
        return (WindowManager.LayoutParams) windowLayout.get(owner);
    }
    WindowManager manager(Object owner) throws IllegalAccessException { return (WindowManager) windowManager.get(owner); }
    private NavbarStore.HandleSize handleSize = NavbarStore.DEFAULT_SIZE;
    NavbarStore.HandleSize handleSize() { return handleSize; }
    private NavbarStore.HandleOpacity handleOpacity = NavbarStore.DEFAULT_OPACITY;
    NavbarStore.HandleOpacity handleOpacity() { return handleOpacity; }
    boolean bottomStyle() { return enabled && bottomStyle; }
    boolean navigationHighlighted() { return transientNavigation || activeSwipe != null; }
    boolean canDrawLandscapePanel() { return bottomStyle() && handleSize.heightDp() > 0 && (visualFlags & VISUAL_BLOCKS) == 0; }
    boolean suppressLandscapeHandle() { return activeSwipe != null || launcherVisible || launcherReached; }
    boolean wantsRestingHandle() { return !suppressLandscapeHandle() && canDrawLandscapePanel()
            && showRestingHandle(visualFlags, transientNavigation); }

    static boolean showRestingHandle(long flags, boolean transientNavigation) {
        return (flags & VISUAL_BLOCKS) == 0 && ((flags & NAV_BAR_HIDDEN) != 0 || transientNavigation);
    }

    Executor samplingExecutor() { return command -> reader.post(command); }

    private void watchVisualFlags() {
        try {
            Method update = context.getType().getDeclaredMethod("updateSysuiStateFlags", long.class, boolean.class);
            if (update.getReturnType() != void.class) throw new NoSuchMethodException("Taskbar SysUI flags");
            module.hook(update).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                Object result = chain.proceed();
                Display display = ((Context) chain.getThisObject()).getDisplay();
                if (Looper.myLooper() == Looper.getMainLooper() && display != null
                        && display.getDisplayId() == Display.DEFAULT_DISPLAY) {
                    long flags = (long) chain.getArg(0) & (NAV_BAR_HIDDEN | VISUAL_BLOCKS);
                    if (flags != visualFlags) {
                        visualFlags = flags;
                        redrawHandle();
                    }
                }
                return result;
            });
        } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
            NavbarHost.log(module, "IMMERSIVE_TASKBAR_VISUAL_STATE_UNAVAILABLE", failure);
        }
    }

    record SwipeSource(View view, WindowManager manager) {}

    SwipeSource handleForSwipe() throws ReflectiveOperationException {
        for (Object controller : controllers) {
            Object owner = context.get(controller);
            View handle = handleHost.landscapeSwipeHandle(owner);
            if (handle != null) return new SwipeSource(handle, manager(owner));
        }
        return null;
    }

    void setSwipeHandleReplaced(View view, boolean replaced) {
        handleHost.setSwipeHandleReplaced(view, replaced);
    }

    public static void onNativeSwipe(Object gesture, boolean started, boolean toLauncher) {
        NavbarTaskbarHost host = connectedHost;
        if (host == null) return;
        if (Looper.myLooper() == Looper.getMainLooper()) host.updateSwipe(gesture, started, toLauncher);
        else host.main.post(() -> host.updateSwipe(gesture, started, toLauncher));
    }

    boolean eligible(Object owner) throws ReflectiveOperationException {
        if (!enabled || destroyed.getBoolean(owner) || !(Boolean) gestureNav.invoke(owner)) return false;
        Display display = ((Context) owner).getDisplay();
        return display != null && display.getDisplayId() == Display.DEFAULT_DISPLAY;
    }

    void onProvider(Object controller, Object provider, int gravity, int rotation) throws ReflectiveOperationException {
        if (Looper.myLooper() != Looper.getMainLooper()) return;
        Object owner = context.get(controller);
        if (destroyed.getBoolean(owner)) { controllers.remove(controller); return; }
        if (controllers.add(controller)) {
            NavbarHost.log(module, "IMMERSIVE_TASKBAR_SEEN", null);
            if (swipePanel != null) main.post(swipePanel::syncResting);
        }
        View layer = (View) dragLayer.get(owner);
        if (layer != null && swipePanel != null && observedLayers.add(layer)) {
            layer.addOnLayoutChangeListener((view, l, t, r, b, oldL, oldT, oldR, oldB) -> swipePanel.requestSync());
            layer.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
                @Override public void onViewAttachedToWindow(View view) { swipePanel.requestSync(); }
                @Override public void onViewDetachedFromWindow(View view) { swipePanel.requestSync(); }
            });
        }
        if (layer != null) backgrounds.put(renderer.get(layer), new WeakReference<>(owner));
        Object buttons = navButtons.get(ownerControllers.get(owner));
        Object barTransitions = buttons == null ? null : transitions.get(buttons);
        if (barTransitions != null) backgrounds.put(background.get(barTransitions), new WeakReference<>(owner));
        if (eligible(owner) && (Integer) providerType.invoke(provider) == WindowInsets.Type.navigationBars())
            setInsetsSize.invoke(provider, NavbarHost.immersiveNavigationInsets(((Context) owner).getDisplay(), rotation, gravity));
    }

    boolean hideBackground(Object drawable) throws ReflectiveOperationException {
        if (Looper.myLooper() != Looper.getMainLooper()) return false;
        WeakReference<Object> reference = backgrounds.get(drawable);
        Object owner = reference == null ? null : reference.get();
        return owner != null && eligible(owner);
    }

    void connect(Application app) {
        if (!dev.local.sunwindowdemo.core.LauncherTargets.isLauncher(app.getPackageName())) return;
        if (Looper.myLooper() != Looper.getMainLooper()) { main.post(() -> connect(app)); return; }
        if (application != null) return;
        application = app;
        if (swipePanel != null) swipePanel.connect(app);
        if (handleHost != null) {
            connectedHost = this;
            watchLauncherVisibility(app);
            NavbarHost.watchWakeAndUnlock(app, main, this::redrawHandle, module);
            try {
                registerTransientReceiver(app);
            } catch (RuntimeException failure) {
                NavbarHost.log(module, "IMMERSIVE_TASKBAR_TRANSIENT_RECEIVER_UNAVAILABLE", failure);
            }
        }
        HandlerThread thread = new HandlerThread("NativeTaskbarConfig");
        thread.start();
        reader = new Handler(thread.getLooper());
        NavbarHost.log(module, "IMMERSIVE_TASKBAR_CONNECTED", null);
        reader.post(reload);
    }

    private void watchLauncherVisibility(Application app) {
        Set<Activity> started = Collections.newSetFromMap(new WeakHashMap<>());
        app.registerActivityLifecycleCallbacks(new Application.ActivityLifecycleCallbacks() {
            @Override public void onActivityStarted(Activity activity) {
                started.add(activity);
                updateLauncherVisibility(true);
            }
            @Override public void onActivityStopped(Activity activity) {
                started.remove(activity);
                // Coalesce activity replacement, including rotation, before handing back to the app.
                main.post(() -> updateLauncherVisibility(!started.isEmpty()));
            }
            @Override public void onActivityCreated(Activity activity, Bundle state) {}
            @Override public void onActivityResumed(Activity activity) {}
            @Override public void onActivityPaused(Activity activity) {}
            @Override public void onActivitySaveInstanceState(Activity activity, Bundle state) {}
            @Override public void onActivityDestroyed(Activity activity) { started.remove(activity); }
        });
    }

    void updateLauncherVisibility(boolean visible) {
        launcherVisible = visible;
        if (!visible && activeSwipe == null) launcherReached = false;
        redrawHandle();
    }

    private void registerTransientReceiver(Application app) {
        app.registerReceiver(new BroadcastReceiver() {
            @Override public void onReceive(Context context, Intent intent) {
                if (!NavbarTransientBars.ACTION.equals(intent.getAction())) return;
                try {
                    int systemUi = app.getPackageManager().getApplicationInfo("com.android.systemui", 0).uid;
                    if (getSentFromUid() != systemUi) return;
                } catch (PackageManager.NameNotFoundException unavailable) {
                    return;
                }
                boolean showing = intent.getBooleanExtra(NavbarTransientBars.SHOWING, false);
                main.removeCallbacks(dimAfterTransient);
                updateTransientNavigation(showing);
                if (showing) main.postDelayed(dimAfterTransient, 5000);
            }
        }, new IntentFilter(NavbarTransientBars.ACTION), Context.RECEIVER_EXPORTED);
    }

    private void updateTransientNavigation(boolean showing) {
        if (transientNavigation == showing) return;
        transientNavigation = showing;
        redrawHandle();
    }

    private void updateSwipe(Object gesture, boolean started, boolean toLauncher) {
        if (started ? !bottomStyle() || handleSize.heightDp() == 0 : activeSwipe != gesture) return;
        if (started) launcherReached = false;
        if (toLauncher) {
            launcherReached = true;
            transientNavigation = false;
        } else if (!started && !launcherVisible) {
            launcherReached = false;
        }
        main.removeCallbacks(expireSwipe);
        activeSwipe = started ? gesture : null;
        if (started) main.postDelayed(expireSwipe, 15000);
        redrawHandle();
    }

    private void redrawHandle() {
        if (bottomStyle()) invalidateHandle();
        if (swipePanel != null) swipePanel.syncResting();
    }

    private void invalidateHandle() {
        if (handleHost == null) return;
        for (Object controller : new ArrayList<>(controllers)) {
            if (controller == null) continue;
            try {
                Object owner = context.get(controller);
                if (eligible(owner)) handleHost.redraw(owner);
            } catch (ReflectiveOperationException | RuntimeException failure) {
                NavbarHost.log(module, "IMMERSIVE_TASKBAR_TRANSIENT_REDRAW_FAILED", failure);
            }
        }
    }

    private void readSettings() {
        reader.removeCallbacks(reload);
        boolean next = false, nextBottomStyle = false;
        NavbarStore.HandleSize nextSize = NavbarStore.DEFAULT_SIZE;
        NavbarStore.HandleOpacity nextOpacity = NavbarStore.DEFAULT_OPACITY;
        try {
            if (!observing) {
                application.getContentResolver().registerContentObserver(NavbarProvider.URI, false, new ContentObserver(reader) {
                    @Override public void onChange(boolean selfChange) {
                        reader.removeCallbacks(reload);
                        reader.post(reload);
                    }
                });
                observing = true;
            }
            Bundle settings = application.getContentResolver().call(NavbarProvider.URI, "system", null, null);
            if (settings == null) throw new IllegalStateException("No taskbar settings");
            next = settings.getBoolean("enabled", false);
            nextBottomStyle = settings.getBoolean(NavbarStore.BOTTOM_STYLE, false);
            nextSize = NavbarStore.handleSize(settings);
            nextOpacity = NavbarStore.handleOpacity(settings);
            NavbarHost.log(module, "IMMERSIVE_TASKBAR_CONFIG enabled=" + next, null);
        } catch (RuntimeException error) {
            NavbarHost.log(module, "IMMERSIVE_TASKBAR_CONFIG_UNAVAILABLE", error);
            reader.postDelayed(reload, 5000);
        }
        boolean desired = next, style = nextBottomStyle;
        NavbarStore.HandleSize size = nextSize;
        NavbarStore.HandleOpacity opacity = nextOpacity;
        main.post(() -> applySettings(desired, style, size, opacity));
    }

    void applySettings(boolean desired, boolean style, NavbarStore.HandleSize size, NavbarStore.HandleOpacity opacity) {
        if (Looper.myLooper() != Looper.getMainLooper()) throw new IllegalStateException("Taskbar requires main thread");
        if (enabled == desired && bottomStyle == style && handleSize.equals(size) && handleOpacity.equals(opacity)) return;
        boolean layoutChanged = enabled != desired;
        handleSize = size;
        handleOpacity = opacity;
        enabled = desired;
        bottomStyle = style;
        if (!bottomStyle() || size.heightDp() == 0) {
            launcherReached = false;
            main.removeCallbacks(expireSwipe);
            activeSwipe = null;
            if (swipePanel != null) swipePanel.dismiss();
        }
        if (layoutChanged) refreshControllers();
        else invalidateHandle();
        if (swipePanel != null) swipePanel.syncResting();
    }

    private void refreshControllers() {
        main.removeCallbacks(refresh);
        int updated = 0;
        boolean retry = false;
        for (Object controller : new ArrayList<>(controllers)) {
            try {
                Object owner = context.get(controller);
                if (destroyed.getBoolean(owner)) { controllers.remove(controller); continue; }
                Display display = ((Context) owner).getDisplay();
                if (display == null || display.getDisplayId() != Display.DEFAULT_DISPLAY) continue;
                // Native method resets EVERY provider for current params and all four rotations before notifying WM.
                // On disable it recomputes original sizes; no restoration from already-mutated params.
                refreshInsets.invoke(controller);
                View layer = (View) dragLayer.get(owner);
                // Native notify compares shallow provider references and can skip a changed source size.
                // Submit its freshly recomputed params on this config edge, never mutate the native cache.
                if (layer.isAttachedToWindow()) ((WindowManager) windowManager.get(owner))
                        .updateViewLayout(layer.getRootView(), (WindowManager.LayoutParams) windowLayout.get(owner));
                if (handleHost != null) handleHost.refresh(owner);
                layer.invalidate();
                updated++;
            } catch (ReflectiveOperationException | RuntimeException error) {
                retry = true;
                NavbarHost.log(module, "IMMERSIVE_TASKBAR_UPDATE_UNAVAILABLE", error);
            }
        }
        for (Object drawable : new ArrayList<>(backgrounds.keySet())) {
            if (drawable instanceof Drawable) ((Drawable) drawable).invalidateSelf();
        }
        NavbarHost.log(module, "IMMERSIVE_TASKBAR_REFRESH enabled=" + enabled + " updated=" + updated + " retry=" + retry, null);
        if (retry) main.postDelayed(refresh, 5000);
    }
}
