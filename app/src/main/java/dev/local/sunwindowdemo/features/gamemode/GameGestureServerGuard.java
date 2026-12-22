package dev.local.sunwindowdemo.features.gamemode;

import android.app.BroadcastOptions;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ApplicationInfo;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.os.SystemClock;
import android.os.UserHandle;
import android.view.Display;
import android.view.WindowManager;
import dev.local.sunwindowdemo.Rules;
import dev.local.sunwindowdemo.core.ReflectiveAccess;
import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * Lock-safe triple-swipe guard on DisplayPolicy.requestTransientBars.
 * Blocks transient system bars and status-bar touch transfer without dropping game input.
 * Zero IPC is executed inside the DisplayPolicy hook (which runs under WMS.mGlobalLock).
 */
public final class GameGestureServerGuard {
    private static final String SYSTEM_UI = "com.android.systemui";
    private static final long LEASE_TIMEOUT_MS = 3000L;

    private final GameGestureGuardPolicy policy = new GameGestureGuardPolicy();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final AtomicBoolean receiverRegistered = new AtomicBoolean(false);

    private volatile boolean active;
    private volatile String activePkg = "";
    private volatile int activeUid = -1;
    private volatile long seenAt;
    private volatile Context appContext;

    private final Runnable expire = () -> {
        if (active && SystemClock.uptimeMillis() - seenAt >= LEASE_TIMEOUT_MS - 100L) {
            clearState();
        }
    };

    private GameGestureServerGuard() {}

    public static void install(XposedModule module, ClassLoader loader, Consumer<String> note) {
        List<XposedInterface.HookHandle> handles = new ArrayList<>();
        try {
            Class<?> dp = Class.forName("com.android.server.wm.DisplayPolicy", false, loader);
            Class<?> dc = Class.forName("com.android.server.wm.DisplayContent", false, loader);
            Class<?> ws = Class.forName("com.android.server.wm.WindowState", false, loader);
            Class<?> taskType = Class.forName("com.android.server.wm.Task", false, loader);

            Method systemReady = ReflectiveAccess.method(dp, "systemReady");
            Method requestTransient = ReflectiveAccess.method(dp, "requestTransientBars", ws, boolean.class);
            Method isAwake = ReflectiveAccess.method(dp, "isAwake");
            Method isKeyguardShowing = ReflectiveAccess.method(dp, "isKeyguardShowing");
            if (systemReady.getReturnType() != void.class || requestTransient.getReturnType() != void.class
                    || isAwake.getReturnType() != boolean.class || isKeyguardShowing.getReturnType() != boolean.class) {
                throw new NoSuchMethodException("DisplayPolicy signature mismatch");
            }

            Field contextField = field(dp, "mContext", Context.class);
            Field displayField = field(dp, "mDisplayContent", dc);
            Field topHost = field(dp, "mTopGestureHost", ws);
            Field bottomHost = field(dp, "mBottomGestureHost", ws);
            Field leftHost = field(dp, "mLeftGestureHost", ws);
            Field rightHost = field(dp, "mRightGestureHost", ws);

            Method getDisplayId = ReflectiveAccess.method(dc, "getDisplayId");
            Field currentFocus = field(dc, "mCurrentFocus", ws);
            Method getImeWindow = ReflectiveAccess.method(dc, "getImeWindow");
            Method isVisible = ReflectiveAccess.method(ws, "isVisible");
            Method getTask = ReflectiveAccess.method(ws, "getTask");
            Method getOwningUid = ReflectiveAccess.method(ws, "getOwningUid");
            Field attrsField = field(ws, "mAttrs", WindowManager.LayoutParams.class);
            Method getWindowingMode = ReflectiveAccess.method(taskType, "getWindowingMode");
            if (getDisplayId.getReturnType() != int.class || getImeWindow.getReturnType() != ws
                    || isVisible.getReturnType() != boolean.class || getTask.getReturnType() != taskType
                    || getOwningUid.getReturnType() != int.class || getWindowingMode.getReturnType() != int.class) {
                throw new NoSuchMethodException("DisplayPolicy window signature mismatch");
            }

            GameGestureServerGuard guard = new GameGestureServerGuard();
            handles.add(module.hook(systemReady).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                Object result = chain.proceed();
                Object owner = chain.getThisObject();
                Object display = displayField.get(owner);
                if (display != null && (Integer) getDisplayId.invoke(display) == Display.DEFAULT_DISPLAY) {
                    Object ctx = contextField.get(owner);
                    if (ctx instanceof Context context) guard.register(context);
                }
                return result;
            }));

            handles.add(module.hook(requestTransient).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                if (!guard.active || SystemClock.uptimeMillis() - guard.seenAt >= LEASE_TIMEOUT_MS) {
                    return chain.proceed();
                }
                Object owner = chain.getThisObject();
                Object swipeTarget = chain.getArg(0);
                Object display = displayField.get(owner);
                if (swipeTarget == null || display == null
                        || (Integer) getDisplayId.invoke(display) != Display.DEFAULT_DISPLAY) {
                    return chain.proceed();
                }
                GameGestureGuardPolicy.Edge edge = mapEdge(owner, swipeTarget, topHost, bottomHost, leftHost, rightHost);
                if (edge == null) return chain.proceed();

                // Pure in-memory live check: NO IPC allowed while holding WMS.mGlobalLock.
                if (!liveGameAllowed(owner, display, isAwake, isKeyguardShowing, getImeWindow,
                        isVisible, currentFocus, getTask, getWindowingMode, getOwningUid, attrsField,
                        guard.activePkg, guard.activeUid)) {
                    guard.policy.reset();
                    return chain.proceed();
                }

                if (guard.policy.shouldBlockCallback(edge, SystemClock.uptimeMillis())) {
                    return null;
                }
                if (edge == GameGestureGuardPolicy.Edge.TOP_BAR) {
                    guard.notifyTopTransientAllowed();
                }
                return chain.proceed();
            }));

            note.accept("GAME_GESTURE_SERVER_READY");
        } catch (Throwable unavailable) {
            for (XposedInterface.HookHandle h : handles) try { h.unhook(); } catch (Throwable ignored) { }
            note.accept("GAME_GESTURE_SERVER_UNAVAILABLE " + unavailable.getClass().getSimpleName());
        }
    }

    private void register(Context context) {
        if (!receiverRegistered.compareAndSet(false, true)) return;
        Context app = context.getApplicationContext();
        appContext = app;
        IntentFilter filter = new IntentFilter(GameModeStore.GESTURE_GUARD_STATE);
        filter.addAction(Intent.ACTION_SCREEN_OFF);
        app.registerReceiver(new BroadcastReceiver() {
            @Override public void onReceive(Context c, Intent intent) {
                if (Intent.ACTION_SCREEN_OFF.equals(intent.getAction())) {
                    clearState();
                    return;
                }
                try {
                    int sysUiUid = app.getPackageManager().getApplicationInfo(SYSTEM_UI, 0).uid;
                    if (getSentFromUid() != sysUiUid) return;
                    boolean nextActive = intent.getBooleanExtra("active", false);
                    String pkg = intent.getStringExtra("package");
                    if (!nextActive || !Rules.validPackage(pkg)) {
                        clearState();
                        return;
                    }
                    ApplicationInfo info = app.getPackageManager().getApplicationInfo(pkg, 0);
                    if (!pkg.equals(info.packageName) || info.uid < 0
                            || !UserHandle.getUserHandleForUid(info.uid).equals(Process.myUserHandle())) {
                        clearState();
                        return;
                    }
                    if (!active || !pkg.equals(activePkg) || info.uid != activeUid) {
                        policy.reset();
                    }
                    activePkg = pkg;
                    activeUid = info.uid;
                    seenAt = SystemClock.uptimeMillis();
                    active = true;
                    main.removeCallbacks(expire);
                    main.postDelayed(expire, LEASE_TIMEOUT_MS);
                } catch (Exception unavailable) {
                    clearState();
                }
            }
        }, filter, null, main, Context.RECEIVER_EXPORTED);
    }

    private void clearState() {
        active = false;
        activePkg = "";
        activeUid = -1;
        policy.reset();
        main.removeCallbacks(expire);
    }

    private void notifyTopTransientAllowed() {
        Context app = appContext;
        if (app == null) return;
        main.post(() -> {
            try {
                app.sendBroadcast(new Intent(GameModeStore.TOP_TRANSIENT_ALLOWED).setPackage(SYSTEM_UI),
                        null, BroadcastOptions.makeBasic().setShareIdentityEnabled(true).toBundle());
            } catch (RuntimeException ignored) { }
        });
    }

    private static GameGestureGuardPolicy.Edge mapEdge(Object owner, Object target,
                                                       Field top, Field bottom, Field left, Field right)
            throws IllegalAccessException {
        if (target == top.get(owner)) return GameGestureGuardPolicy.Edge.TOP_BAR;
        if (target == bottom.get(owner)) return GameGestureGuardPolicy.Edge.BOTTOM_NAV;
        if (target == left.get(owner)) return GameGestureGuardPolicy.Edge.LEFT_BACK;
        if (target == right.get(owner)) return GameGestureGuardPolicy.Edge.RIGHT_BACK;
        return null;
    }

    private static boolean liveGameAllowed(Object dp, Object display, Method isAwake, Method isKeyguardShowing,
                                           Method getImeWindow, Method isVisible, Field currentFocus,
                                           Method getTask, Method getWindowingMode, Method getOwningUid,
                                           Field attrsField, String pkg, int uid)
            throws ReflectiveOperationException {
        if (uid < 0 || pkg == null || pkg.isEmpty()) return false;
        if (!Boolean.TRUE.equals(isAwake.invoke(dp)) || Boolean.TRUE.equals(isKeyguardShowing.invoke(dp))) {
            return false;
        }
        Object ime = getImeWindow.invoke(display);
        if (ime != null && Boolean.TRUE.equals(isVisible.invoke(ime))) return false;
        Object focus = currentFocus.get(display);
        if (focus == null) return false;
        Object task = getTask.invoke(focus);
        if (task == null || (Integer) getWindowingMode.invoke(task) != 1) return false;
        WindowManager.LayoutParams attrs = (WindowManager.LayoutParams) attrsField.get(focus);
        return attrs != null && pkg.equals(attrs.packageName) && uid == (Integer) getOwningUid.invoke(focus);
    }

    private static Field field(Class<?> owner, String name, Class<?> type) throws ReflectiveOperationException {
        Field f = ReflectiveAccess.field(owner, name);
        if (f.getType() != type || Modifier.isStatic(f.getModifiers())) throw new NoSuchFieldException(name);
        return f;
    }
}
