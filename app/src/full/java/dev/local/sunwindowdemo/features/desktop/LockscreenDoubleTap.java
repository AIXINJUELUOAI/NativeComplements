package dev.local.sunwindowdemo;

import android.app.Application;
import android.app.KeyguardManager;
import android.content.*;
import android.graphics.Rect;
import android.os.*;
import android.view.*;
import android.widget.EditText;
import dev.local.sunwindowdemo.core.HostSnapshot;
import dev.local.sunwindowdemo.features.shade.ShadeStore;
import io.github.libxposed.api.*;
import java.lang.reflect.Method;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;
import java.util.WeakHashMap;
import java.util.function.Consumer;

/** Observes native dispatch without consuming input. Only unoccupied keyguard touches may sleep. */
final class LockscreenDoubleTap {
    private static final WeakHashMap<View, DesktopDoubleTap.Taps> gestures = new WeakHashMap<>();
    private static final List<Rect> fingerprintAreas = new ArrayList<>();
    private static boolean enabled, connected, fingerprintKnown;
    private static PowerManager power;
    private static KeyguardManager keyguard;
    static final class KeyguardAccess {
        private final Field interaction, status, primary, alternate, launching, cancelled, upcoming;
        private final Class<?> controllerType;
        private Class<?> handlerType;
        private Field owner;
        private final Method state, nextState, dozing, dreaming, primaryShowing, alternateShowing;

        KeyguardAccess(Class<?> root, Class<?> controller) throws ReflectiveOperationException {
            interaction = field(root, "mInteractionEventHandler");
            controllerType = controller;
            if (!interaction.getType().isInterface()) {
                handlerType = interaction.getType();
                owner = ownerField(handlerType);
            }
            status = field(controller, "mStatusBarStateController");
            primary = field(controller, "mPrimaryBouncerInteractor");
            alternate = field(controller, "mAlternateBouncerInteractor");
            launching = field(controller, "mExpandAnimationRunning");
            cancelled = field(controller, "mTouchCancelled");
            if (launching.getType() != boolean.class || cancelled.getType() != boolean.class)
                throw new NoSuchFieldException("shade touch state");
            Class<?> type = status.getType();
            state = getter(type, "getState", int.class);
            dozing = getter(type, "isDozing", boolean.class);
            dreaming = getter(type, "isDreaming", boolean.class);
            Method next = null;
            Field value = null;
            try { next = getter(type, "getCurrentOrUpcomingState", int.class); }
            catch (NoSuchMethodException absent) {
                value = field(type, "mUpcomingState");
                if (value.getType() != int.class) throw new NoSuchFieldException("mUpcomingState");
            }
            nextState = next;
            upcoming = value;
            primaryShowing = getter(primary.getType(), "isBouncerShowing", boolean.class);
            alternateShowing = getter(alternate.getType(), "isVisibleState", boolean.class);
        }

        private static Field field(Class<?> type, String name) throws NoSuchFieldException {
            Field value = type.getDeclaredField(name);
            if (Modifier.isStatic(value.getModifiers())) throw new NoSuchFieldException(name);
            value.setAccessible(true);
            return value;
        }

        private static Method getter(Class<?> type, String name, Class<?> result) throws NoSuchMethodException {
            Method method = type.getMethod(name);
            if (method.getReturnType() != result || Modifier.isStatic(method.getModifiers()))
                throw new NoSuchMethodException(name);
            method.setAccessible(true);
            return method;
        }

        private Field ownerField(Class<?> handler) throws NoSuchFieldException {
            Field outer = field(handler, "this$0");
            if (outer.getType() != controllerType) throw new NoSuchFieldException("interaction owner");
            return outer;
        }

        boolean showing(Object view) throws ReflectiveOperationException {
            Object handler = interaction.get(view);
            if (handler == null) return false;
            if (interaction.getType().isInterface() && handler.getClass() != handlerType) {
                // Resolve the actual LOS callback once, independent of anonymous-class numbering.
                handlerType = handler.getClass();
                owner = null;
                if (handlerType.getClassLoader() == controllerType.getClassLoader()
                        && handlerType.getName().startsWith(controllerType.getName() + "$")) {
                    try { owner = ownerField(handlerType); }
                    catch (NoSuchFieldException unknown) { return false; }
                }
            }
            if (owner == null || !owner.getDeclaringClass().isInstance(handler)) return false;
            Object controller = owner.get(handler), current = status.get(controller);
            return (Integer)state.invoke(current) == 1
                    && (nextState != null ? (Integer)nextState.invoke(current) : upcoming.getInt(current)) == 1
                    && !(Boolean)dozing.invoke(current) && !(Boolean)dreaming.invoke(current)
                    && !(Boolean)primaryShowing.invoke(primary.get(controller))
                    && !(Boolean)alternateShowing.invoke(alternate.get(controller))
                    && !launching.getBoolean(controller) && !cancelled.getBoolean(controller);
        }
    }

    static void install(XposedModule module, ClassLoader loader, Consumer<String> note) {
        try {
            Class<?> root = Class.forName("com.android.systemui.shade.NotificationShadeWindowView", false, loader);
            Class<?> controller = Class.forName("com.android.systemui.shade.NotificationShadeWindowViewController", false, loader);
            KeyguardAccess access = new KeyguardAccess(root, controller);
            Method dispatch = root.getMethod("dispatchTouchEvent", MotionEvent.class);
            Method sleep = PowerManager.class.getDeclaredMethod("goToSleep", long.class, int.class, int.class);
            sleep.setAccessible(true);
            module.hook(dispatch).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                View view = root.isInstance(chain.getThisObject()) ? (View)chain.getThisObject() : null;
                MotionEvent event = (MotionEvent)chain.getArg(0);
                boolean blankBefore = false;
                try {
                    blankBefore = view != null && ready(view, access) && blank(view, event.getRawX(), event.getRawY(), true);
                } catch (ReflectiveOperationException | RuntimeException ignored) {}
                Object result = chain.proceed();
                if (view == null) return result;
                try {
                    boolean allowed = blankBefore && ready(view, access) && blank(view, event.getRawX(), event.getRawY(), true)
                            && outsideFingerprint(view.getDisplay(), event.getRawX(), event.getRawY());
                    DesktopDoubleTap.Taps taps = gestures.computeIfAbsent(view, unused -> new DesktopDoubleTap.Taps());
                    ViewConfiguration config = ViewConfiguration.get(view.getContext());
                    if (taps.event(event.getActionMasked(), event.getEventTime(), event.getRawX(), event.getRawY(),
                            event.getPointerCount(), allowed, config.getScaledTouchSlop(),
                            config.getScaledDoubleTapSlop(), ViewConfiguration.getDoubleTapTimeout(),
                            ViewConfiguration.getLongPressTimeout()) && ready(view, access)) {
                        sleep.invoke(power, SystemClock.uptimeMillis(), 4, 0);
                    }
                } catch (ReflectiveOperationException | RuntimeException failure) {
                    gestures.clear();
                }
                return result;
            });
            note.accept("LOCKSCREEN_DOUBLE_TAP_READY");
        } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
            note.accept("LOCKSCREEN_DOUBLE_TAP_UNAVAILABLE " + failure.getClass().getSimpleName());
        }
    }

    static void connect(Application app, Consumer<String> note) {
        if (connected) return;
        power = app.getSystemService(PowerManager.class);
        keyguard = app.getSystemService(KeyguardManager.class);
        fingerprintKnown = readFingerprintAreas(app);
        Handler main = new Handler(Looper.getMainLooper());
        HostSnapshot snapshot = HostSnapshot.open(app, "lockscreen_sleep");
        HandlerThread thread = new HandlerThread("NativeLockscreenSettings");
        thread.start();
        Handler worker = new Handler(thread.getLooper());
        Runnable reload = new Runnable() {
            private int revision;
            @Override public void run() {
                main.removeCallbacks(this);
                enabled = false;
                gestures.clear();
                if (!fingerprintKnown) {
                    fingerprintAreas.clear();
                    fingerprintKnown = readFingerprintAreas(app);
                }
                int request = ++revision;
                worker.post(() -> {
                    HostSnapshot.Result read = snapshot.read(() -> app.getContentResolver().call(
                            android.net.Uri.parse("content://" + ShadeStore.AUTHORITY), "read", null, null));
                    if (read.report()) note.accept("LOCKSCREEN_SLEEP_SETTINGS " + read.summary());
                    main.post(() -> {
                        if (request != revision) return;
                        enabled = configEnabled(read);
                        if (!read.live()) main.postDelayed(this, snapshot.retryDelay(3000));
                    });
                });
            }
        };
        BroadcastReceiver settings = new BroadcastReceiver() {
            @Override public void onReceive(Context context, Intent intent) {
                try {
                    if (getSentFromUid() == app.getPackageManager().getApplicationInfo(Wire.PKG, 0).uid) reload.run();
                } catch (android.content.pm.PackageManager.NameNotFoundException | RuntimeException ignored) {}
            }
        };
        boolean registered = false;
        try {
            app.registerReceiver(settings, new IntentFilter(ShadeStore.CHANGED), null, main, Context.RECEIVER_EXPORTED);
            registered = true;
            IntentFilter state = new IntentFilter(Intent.ACTION_SCREEN_OFF);
            state.addAction(Intent.ACTION_USER_PRESENT);
            app.registerReceiver(new BroadcastReceiver() {
                @Override public void onReceive(Context context, Intent intent) { gestures.clear(); }
            }, state, null, main, Context.RECEIVER_NOT_EXPORTED);
        } catch (RuntimeException | LinkageError failure) {
            if (registered) app.unregisterReceiver(settings);
            thread.quitSafely();
            throw failure;
        }
        connected = true;
        reload.run();
    }

    static boolean configEnabled(HostSnapshot.Result read) {
        return read != null && read.live() && read.config() != null
                && read.config().getBoolean("lockscreenDoubleTapSleep", false);
    }

    private static boolean ready(View view, KeyguardAccess access) throws ReflectiveOperationException {
        return enabled && fingerprintKnown && power != null && keyguard != null && power.isInteractive()
                && keyguard.isKeyguardLocked() && view.isAttachedToWindow() && view.hasWindowFocus()
                && view.getDisplay() != null && view.getDisplay().getDisplayId() == 0
                && access.showing(view);
    }

    private static boolean outsideFingerprint(Display display, float x, float y) {
        android.graphics.Point size = new android.graphics.Point();
        display.getRealSize(size);
        int rotation = display.getRotation();
        int width = rotation % 2 == 0 ? size.x : size.y;
        int height = rotation % 2 == 0 ? size.y : size.x;
        int physicalWidth = width, physicalHeight = height;
        for (Display.Mode mode : display.getSupportedModes()) {
            if (mode.getPhysicalWidth() > physicalWidth) {
                physicalWidth = mode.getPhysicalWidth();
                physicalHeight = mode.getPhysicalHeight();
            }
        }
        float scale = Math.min((float)width/physicalWidth, (float)height/physicalHeight);
        for (Rect area : fingerprintAreas) {
            Rect mapped = fingerprintArea(area, scale, width, height, rotation);
            if (mapped.contains((int)x, (int)y)) return false;
        }
        return true;
    }

    static Rect fingerprintArea(Rect area, float scale, int width, int height, int rotation) {
        int left = (int)Math.floor(area.left*scale), top = (int)Math.floor(area.top*scale);
        int right = (int)Math.ceil(area.right*scale), bottom = (int)Math.ceil(area.bottom*scale);
        return switch (rotation) {
            case Surface.ROTATION_90 -> new Rect(top, width-right, bottom, width-left);
            case Surface.ROTATION_180 -> new Rect(width-right, height-bottom, width-left, height-top);
            case Surface.ROTATION_270 -> new Rect(height-bottom, left, height-top, right);
            default -> new Rect(left, top, right, bottom);
        };
    }

    private static boolean readFingerprintAreas(Context context) {
        try {
            if (!context.getPackageManager().hasSystemFeature(android.content.pm.PackageManager.FEATURE_FINGERPRINT)) return true;
            Object manager = context.getSystemService(Class.forName("android.hardware.fingerprint.FingerprintManager"));
            if (manager == null) return false;
            var properties = (List<?>) manager.getClass().getMethod("getSensorPropertiesInternal").invoke(manager);
            if (properties == null || properties.isEmpty()) return false;
            for (Object property : properties) {
                int type = property.getClass().getField("sensorType").getInt(property);
                // Under-display optical/ultrasonic sensors need explicit touch exclusion.
                if (type != 2 && type != 3) continue;
                var locations = (List<?>) property.getClass().getMethod("getAllLocations").invoke(property);
                if (locations == null || locations.isEmpty()) return false;
                for (Object location : locations) {
                    Class<?> c = location.getClass();
                    int x = c.getField("sensorLocationX").getInt(location);
                    int y = c.getField("sensorLocationY").getInt(location);
                    int radius = c.getField("sensorRadius").getInt(location);
                    if (radius <= 0) return false;
                    fingerprintAreas.add(new Rect(x-radius, y-radius, x+radius+1, y+radius+1));
                }
            }
            return true;
        } catch (ReflectiveOperationException | RuntimeException failure) { return false; }
    }

    static boolean protectedView(String name) {
        return name.contains("NotificationRow") || name.contains("MediaHost")
                || name.contains("MediaContainer") || name.contains("Udfps")
                || name.contains("Bouncer") || name.contains("KeyguardSecurity")
                || name.contains("KeyguardPassword") || name.contains("KeyguardPIN")
                || name.contains("KeyguardPattern") || name.contains("Affordance")
                || name.contains("ComposeView");
    }

    static boolean blank(View view, float x, float y, boolean root) {
        if (!view.isShown() || view.getAlpha() <= 0f) return true;
        Rect bounds = new Rect();
        if (!view.getGlobalVisibleRect(bounds) || !bounds.contains((int)x, (int)y)) return !root;
        if (root && view.getRootWindowInsets() != null) {
            android.graphics.Insets safe = view.getRootWindowInsets().getInsetsIgnoringVisibility(
                    WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            bounds.inset(safe.left, safe.top, safe.right, safe.bottom);
            if (!bounds.contains((int)x, (int)y)) return false;
        }
        if (!root && (protectedView(view.getClass().getName()) || view instanceof EditText
                || view.isClickable() || view.isLongClickable() || view.isFocusable())) return false;
        if (view instanceof ViewGroup group) {
            for (int i=group.getChildCount()-1; i>=0; i--)
                if (!blank(group.getChildAt(i), x, y, false)) return false;
        }
        return true;
    }
}
