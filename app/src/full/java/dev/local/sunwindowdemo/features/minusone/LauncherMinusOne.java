package dev.local.sunwindowdemo.features.minusone;

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Canvas;
import android.graphics.Point;
import android.graphics.RectF;
import android.os.Build;
import android.os.Bundle;
import android.os.UserManager;
import android.content.BroadcastReceiver;
import android.content.IntentFilter;
import android.view.View;
import dev.local.sunwindowdemo.core.LauncherTargets;
import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.WeakHashMap;
import java.lang.ref.WeakReference;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

public final class LauncherMinusOne {
    private static final String ACTION = "com.android.launcher3.WINDOW_OVERLAY";
    private static final String PACKAGE = "dev.nativecomplements.module";
    private static final String ACTIVITY = PACKAGE + ".MinusOneOverlay";
    private static final String DISCOVER = "com.google.android.googlequicksearchbox";
    private static final long LAUNCHER_VERSION = 907;
    private static final String OVERLAY_PERMISSION = "android.permission.SYSTEM_APPLICATION_OVERLAY";
    private static volatile WeakReference<Object> oseManager = new WeakReference<>(null);

    private LauncherMinusOne() {}

    public static boolean supported(Context context) {
        if (Build.VERSION.SDK_INT != 37 || !LauncherTargets.PIXEL.equals(LauncherTargets.home(context))) return false;
        try {
            return context.getPackageManager().getPackageInfo(LauncherTargets.PIXEL, 0)
                    .getLongVersionCode() == LAUNCHER_VERSION;
        } catch (PackageManager.NameNotFoundException | RuntimeException unavailable) {
            return false;
        }
    }

    public static void install(XposedModule module, ClassLoader loader, Consumer<String> note) {
        if (Build.VERSION.SDK_INT != 37) return;
        try {
            var application = Class.forName("com.android.launcher3.LauncherApplication", false, loader);
            module.hook(application.getDeclaredMethod("onCreate"))
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                        var app = (Application) chain.getThisObject();
                        if (LauncherTargets.PIXEL.equals(app.getPackageName())
                                && supported(app)) {
                            connect(module, loader, app, note);
                        }
                        return chain.proceed();
                    });
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            note.accept("MINUS_ONE_UNAVAILABLE " + unavailable.getClass().getSimpleName());
        }
    }

    private static void connect(XposedModule module, ClassLoader loader, Application app, Consumer<String> note) {
        var hooks = new ArrayList<XposedInterface.HookHandle>();
        var ready = new AtomicBoolean();
        try {
            var manager = Class.forName("android.app.ApplicationPackageManager", false, loader);
            var resolve = manager.getMethod("resolveActivity", Intent.class, int.class);
            var oseType = Class.forName("com.android.launcher3.qsb.OSEManager", false, loader);
            var reload = oseType.getDeclaredMethod("reloadOse");
            var launcher = Class.forName("com.android.launcher3.Launcher", false, loader);
            Method recreateOverlay;
            try { recreateOverlay = launcher.getMethod("recreateOverlay"); }
            catch (NoSuchMethodException absent) { recreateOverlay = null; }
            var nexus = Class.forName("com.google.android.apps.nexuslauncher.NexusLauncherActivity", false, loader);
            var chooseOverlay = nexus.getDeclaredMethod("getDefaultOverlay");
            var stock = recreateOverlay == null ? StockOverlay.resolve(loader, launcher, chooseOverlay, oseType) : null;
            var item = Class.forName("com.android.launcher3.Item", false, loader);
            var prefKey = item.getMethod("getSharedPrefKey");
            var prefs = Class.forName("com.android.launcher3.LauncherPrefs", false, loader);
            var readPreference = prefs.getMethod("getInner", item, Object.class);
            if (!module.deoptimize(chooseOverlay) || !module.deoptimize(reload)) {
                throw new IllegalStateException("overlay deoptimize");
            }
            ThreadLocal<Boolean> selectingOwnOverlay = new ThreadLocal<>();
            ThreadLocal<Boolean> reloadingOse = new ThreadLocal<>();
            hooks.add(module.hook(chooseOverlay).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                if (!ready.get()) return chain.proceed();
                Boolean previous = selectingOwnOverlay.get();
                selectingOwnOverlay.set(stock == null ? enabled(app)
                        : stock.isOurTarget(oseManager.get()) && stockEnabled(app));
                try { return chain.proceed(); }
                finally {
                    if (previous == null) selectingOwnOverlay.remove();
                    else selectingOwnOverlay.set(previous);
                }
            }));
            hooks.add(module.hook(readPreference).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                if (Boolean.TRUE.equals(selectingOwnOverlay.get())
                        && "pref_enable_minus_one".equals(prefKey.invoke(chain.getArg(0)))) return true;
                return chain.proceed();
            }));
            hooks.add(module.hook(reload).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                if (!ready.get()) return chain.proceed();
                oseManager = new WeakReference<>(chain.getThisObject());
                if (stock == null || Boolean.TRUE.equals(reloadingOse.get())) return chain.proceed();
                reloadingOse.set(true);
                try { return chain.proceed(); }
                finally { reloadingOse.remove(); }
            }));
            hooks.add(module.hook(resolve).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                if (!ready.get() || (stock != null && !Boolean.TRUE.equals(reloadingOse.get()))) return chain.proceed();
                var intent = (Intent) chain.getArg(0);
                if (intent == null || !ACTION.equals(intent.getAction()) || intent.getComponent() != null
                        || (intent.getPackage() != null && !DISCOVER.equals(intent.getPackage()))) {
                    return chain.proceed();
                }
                var nativeResult = (ResolveInfo) chain.proceed();
                if (!(stock == null ? enabled(app) : stockEnabled(app))) return nativeResult;
                if (nativeResult != null && nativeResult.activityInfo != null
                        && !DISCOVER.equals(nativeResult.activityInfo.packageName)) return nativeResult;
                try {
                    var redirect = new Intent(intent).setPackage(PACKAGE);
                    var target = app.getPackageManager().resolveActivity(redirect,
                            PackageManager.ResolveInfoFlags.of(Integer.toUnsignedLong((Integer) chain.getArg(1))));
                    if (target != null && isOurOverlay(target.activityInfo)) {
                        note.accept("MINUS_ONE_TARGET_RESOLVED");
                        return target;
                    }
                    note.accept("MINUS_ONE_TARGET_MISSING");
                } catch (RuntimeException unavailable) {
                    note.accept("MINUS_ONE_RESOLVE_FAILED");
                }
                return nativeResult;
            }));
            watchGrid(app, loader, reload, recreateOverlay, stock, ready, note);
            ready.set(true);
            LauncherWidgetPicker.install(module, loader, app, note);
            installTransparentStartingView(module, loader, stock != null, note);
            installTopShadowHandoff(module, loader, stock, note);
            if (stock == null) MinusOneGestures.install(module, loader, app, note);
            note.accept("MINUS_ONE_READY");
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            ready.set(false);
            for (var hook : hooks) hook.unhook();
            note.accept("MINUS_ONE_CONNECT_FAILED " + unavailable.getClass().getSimpleName());
        }
    }

    private static boolean enabled(Application app) {
        return supported(app) && MinusOneSettings.enabledForLauncher(app);
    }

    private static boolean stockEnabled(Application app) {
        var users = app.getSystemService(UserManager.class);
        return users != null && users.isUserUnlocked()
                && app.checkSelfPermission(OVERLAY_PERMISSION) == PackageManager.PERMISSION_GRANTED && enabled(app);
    }

    private record StockOverlay(Field manager, Field host, Field activity, Field executor, Field info,
            Field value, Field target) {
        static StockOverlay resolve(ClassLoader loader, Class<?> launcher, Method chooseOverlay, Class<?> oseType)
                throws ReflectiveOperationException {
            // CP4A: Launcher -> BaseFragmentOverlayManager -> its native OverlayHost (q9.c).
            var base = Class.forName("com.android.launcher3.overlay.BaseFragmentOverlayManager", false, loader);
            var hostType = Class.forName("q9.c", false, loader).asSubclass(ContextWrapper.class);
            var manager = field(launcher, "mOverlayManager");
            var host = field(base, "overlayHost");
            var activity = field(hostType, "activity$1");
            var executor = field(oseType, "executor");
            var info = field(oseType, "oseInfo");
            var value = field(info.getType(), "value");
            var oseInfo = Class.forName(oseType.getName() + "$OSEInfo", false, loader);
            var target = field(oseInfo, "overlayTarget");
            if (manager.getType() != base || chooseOverlay.getReturnType() != base
                    || !host.getType().isAssignableFrom(hostType) || activity.getType() != chooseOverlay.getDeclaringClass()
                    || !Executor.class.isAssignableFrom(executor.getType()) || target.getType() != ActivityInfo.class
                    || base.getDeclaredMethod("onOseChanged", oseInfo).getReturnType() != void.class
                    || hostType.getDeclaredMethod("recreateOverlay").getReturnType() != void.class) {
                throw new NoSuchMethodException("stock overlay ABI");
            }
            return new StockOverlay(manager, host, activity, executor, info, value, target);
        }

        boolean owns(Activity expected) throws IllegalAccessException {
            Object nativeManager = manager.get(expected);
            Object nativeHost = nativeManager == null ? null : host.get(nativeManager);
            return activity.getDeclaringClass().isInstance(nativeHost) && activity.get(nativeHost) == expected;
        }

        boolean isOurTarget(Object ose) throws IllegalAccessException {
            Object ref = ose == null ? null : info.get(ose);
            Object current = ref == null ? null : value.get(ref);
            return target.getDeclaringClass().isInstance(current) && isOurOverlay((ActivityInfo) target.get(current));
        }
    }

    static boolean isOurOverlay(ActivityInfo target) {
        return target != null && PACKAGE.equals(target.packageName) && ACTIVITY.equals(target.name);
    }

    private static void installTopShadowHandoff(XposedModule module, ClassLoader loader, StockOverlay stock,
            Consumer<String> note) {
        var hooks = new ArrayList<XposedInterface.HookHandle>();
        try {
            var manager = Class.forName(stock == null
                    ? "com.google.android.apps.nexuslauncher.overlay.TaskFragmentOverlayManager"
                    : "com.android.launcher3.overlay.TaskFragmentOverlayManager", false, loader);
            var rootType = Class.forName("com.android.launcher3.LauncherRootView", false, loader);
            var scrimType = Class.forName("com.android.launcher3.graphics.SysUiScrim", false, loader);
            var target = field(manager, stock == null ? "k" : "targetActivity");
            var activity = stock == null ? field(manager.getSuperclass(), "c") : stock.activity;
            var getRoot = activity.getType().getMethod("getRootView");
            var scrim = field(rootType, "mSysUiScrim");
            var topBounds = field(scrimType, "mTopMaskRect");
            var coverage = new WeakHashMap<View, Float>();
            hooks.add(module.hook(manager.getDeclaredMethod("onOverlayScrollChanged", float.class))
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                        Object owner = chain.getThisObject();
                        if (isOurOverlay((ActivityInfo) target.get(owner))) {
                            var root = overlayRoot(owner, stock, activity, getRoot);
                            if (root != null) {
                                float progress = (Float) chain.getArg(0);
                                if (Float.isFinite(progress) && progress > 0) coverage.put(root, progress);
                                else coverage.remove(root);
                                root.invalidate();
                            }
                        }
                        return chain.proceed();
                    }));
            hooks.add(module.hook(manager.getDeclaredMethod("onActivityDestroyed"))
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                        Object owner = chain.getThisObject();
                        var root = isOurOverlay((ActivityInfo) target.get(owner))
                                ? overlayRoot(owner, stock, activity, getRoot) : null;
                        try { return chain.proceed(); }
                        finally { if (root != null && coverage.remove(root) != null) root.invalidate(); }
                    }));
            hooks.add(module.hook(rootType.getDeclaredMethod("dispatchDraw", Canvas.class))
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                        var root = (View) chain.getThisObject();
                        Float progress = coverage.get(root);
                        if (progress == null) return chain.proceed();
                        var bounds = (RectF) topBounds.get(scrim.get(root));
                        float left = bounds.left, right = bounds.right;
                        // The feed draws its own top shadow. Leave the uncovered desktop's native shadow in place.
                        limitTopShadow(bounds, progress, root.getLayoutDirection() == View.LAYOUT_DIRECTION_RTL);
                        try { return chain.proceed(); }
                        finally { bounds.left = left; bounds.right = right; }
                    }));
            note.accept("MINUS_ONE_SCRIM_READY");
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            for (var hook : hooks) hook.unhook();
            note.accept("MINUS_ONE_SCRIM_UNAVAILABLE " + unavailable.getClass().getSimpleName());
        }
    }

    private static View overlayRoot(Object owner, StockOverlay stock, Field activity, Method getRoot)
            throws ReflectiveOperationException {
        Object host = stock == null ? owner : stock.host.get(owner);
        if (!activity.getDeclaringClass().isInstance(host)) return null;
        Object launcher = activity.get(host);
        if (launcher == null || (stock != null && stock.manager.get(launcher) != owner)) return null;
        return (View) getRoot.invoke(launcher);
    }

    static void limitTopShadow(RectF bounds, float coverage, boolean rtl) {
        if (!Float.isFinite(coverage) || coverage <= 0 || bounds.isEmpty()) return;
        float covered = bounds.width() * Math.min(1, coverage);
        if (rtl) bounds.right -= covered;
        else bounds.left += covered;
    }

    private static void watchGrid(Application app, ClassLoader loader, Method reload, Method recreateOverlay,
            StockOverlay stock, AtomicBoolean ready, Consumer<String> note) {
        var applied = new WeakHashMap<Activity, Boolean>();
        var resumed = new java.util.concurrent.atomic.AtomicReference<>(new WeakReference<Activity>(null));
        Consumer<Activity> refresh = activity -> {
            var users = app.getSystemService(UserManager.class);
            if (!ready.get() || activity == null || activity.isDestroyed() || activity.isFinishing()
                    || users == null || !users.isUserUnlocked()) return;
            Object ose = oseManager.get();
            if (ose == null) return;
            try {
                if (stock != null) {
                    if (!stock.owns(activity)) return;
                    // OSE publishes on its own executor; its UI listener performs the native rebuild.
                    ((Executor) stock.executor.get(ose)).execute(() -> {
                        try {
                            if (ready.get() && stockEnabled(app) != stock.isOurTarget(ose)) {
                                reload.invoke(ose);
                                note.accept("MINUS_ONE_OVERLAY_REFRESH_REQUESTED");
                            }
                        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
                            note.accept("MINUS_ONE_REFRESH_UNAVAILABLE " + unavailable.getClass().getSimpleName());
                        }
                    });
                    return;
                }
                boolean enabled = MinusOneSettings.enabledForLauncher(app);
                Boolean previous = applied.get(activity);
                if (Boolean.valueOf(enabled).equals(previous)) return;
                if (enabled || Boolean.TRUE.equals(previous)) {
                    reload.invoke(ose);
                    recreateOverlay.invoke(activity);
                    note.accept("MINUS_ONE_OVERLAY_REFRESHED enabled=" + enabled);
                }
                applied.put(activity, enabled);
            } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
                note.accept("MINUS_ONE_REFRESH_UNAVAILABLE " + unavailable.getClass().getSimpleName());
            }
        };
        app.registerReceiver(new BroadcastReceiver() {
            @Override public void onReceive(Context context, Intent intent) {
                Activity activity = resumed.get().get();
                if (activity != null) activity.getWindow().getDecorView().post(() -> refresh.accept(activity));
            }
        }, new IntentFilter(Intent.ACTION_USER_UNLOCKED), Context.RECEIVER_NOT_EXPORTED);
        app.registerActivityLifecycleCallbacks(new Application.ActivityLifecycleCallbacks() {
            @Override public void onActivityResumed(Activity activity) {
                if (!activity.getClass().getName().equals(LauncherTargets.PIXEL + ".NexusLauncherActivity")) return;
                resumed.set(new WeakReference<>(activity));
                activity.getWindow().getDecorView().post(() -> {
                    if (!ready.get()) return;
                    publishGrid(activity, loader, note);
                    refresh.accept(activity);
                });
            }

            @Override public void onActivityCreated(Activity a, Bundle state) {}
            @Override public void onActivityStarted(Activity a) {}
            @Override public void onActivityPaused(Activity a) {}
            @Override public void onActivityStopped(Activity a) {}
            @Override public void onActivitySaveInstanceState(Activity a, Bundle state) {}
            @Override public void onActivityDestroyed(Activity a) {}
        });
    }

    private static void publishGrid(Activity activity, ClassLoader loader, Consumer<String> note) {
        try {
            var base = Class.forName("com.android.launcher3.BaseActivity", false, loader);
            var profile = method(base, "getDeviceProfile").invoke(activity);
            var inv = field(profile.getClass(), "inv").get(profile);
            int columns = field(inv.getClass(), "numColumns").getInt(inv);
            int rows = field(inv.getClass(), "numRows").getInt(inv);
            var workspace = workspaceProfile(profile);
            var type = workspace.getClass();
            var gap = (Point) field(type, "cellLayoutBorderSpacePx").get(workspace);
            var cell = (Point) field(type, "cellSize").get(workspace);
            var padding = (android.graphics.Rect) field(type, "widgetPadding").get(workspace);
            MinusOneSettings.publishWidgetGrid(activity,
                    new WidgetGrid(columns, rows, cell.x, cell.y, gap.x, gap.y,
                            padding.left, padding.top, padding.right, padding.bottom));
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            note.accept("MINUS_ONE_GRID_UNAVAILABLE " + unavailable.getClass().getSimpleName());
        }
    }

    static Object workspaceProfile(Object profile) throws ReflectiveOperationException {
        var type = profile.getClass();
        try { return method(type, "getWorkspaceProfile").invoke(profile); }
        catch (NoSuchMethodException absent) { return field(type, "workspaceProfile").get(profile); }
    }

    private static Method method(Class<?> type, String name) throws NoSuchMethodException {
        var member = type.getDeclaredMethod(name);
        member.setAccessible(true);
        return member;
    }

    private static Field field(Class<?> type, String name) throws NoSuchFieldException {
        var member = type.getDeclaredField(name);
        member.setAccessible(true);
        return member;
    }

    private static void installTransparentStartingView(XposedModule module, ClassLoader loader, boolean stock,
            Consumer<String> note) {
        XposedInterface.HookHandle drawHook = null;
        try {
            var type = Class.forName(stock ? "com.android.launcher3.overlay.StartingWindowView" : "f7.n",
                    false, loader).asSubclass(View.class);
            var loadTheme = type.getDeclaredMethod(stock ? "loadBackgroundColor" : "a", ActivityInfo.class);
            var draw = type.getDeclaredMethod("onDraw", Canvas.class);
            var transparent = Collections.newSetFromMap(new WeakHashMap<View, Boolean>());
            drawHook = module.hook(draw).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> transparent.contains(chain.getThisObject()) ? null : chain.proceed());
            module.hook(loadTheme).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                var view = (View) chain.getThisObject();
                if (isOurOverlay((ActivityInfo) chain.getArg(0))) {
                    if (transparent.add(view)) view.invalidate();
                    if (!stock) return null;
                } else if (transparent.remove(view)) view.invalidate();
                return chain.proceed();
            });
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            if (drawHook != null) drawHook.unhook();
            note.accept("MINUS_ONE_STARTING_VIEW_UNAVAILABLE " + unavailable.getClass().getSimpleName());
        }
    }
}
