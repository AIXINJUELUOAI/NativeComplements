package dev.local.sunwindowdemo.features.manualhbm;

import dev.local.sunwindowdemo.hook.bridge.Hooks;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Handler;
import android.os.PowerManager;
import android.os.SystemClock;
import android.provider.Settings;
import dev.local.sunwindowdemo.features.manualhbm.ManualHbmPolicy.Availability;
import android.util.Log;
import android.view.Display;
import java.util.function.Consumer;
import java.lang.reflect.Field;
import java.lang.reflect.Method;

public final class ManualHbmModule {
    private static final String TAG = "PixelOSManualHBM";
    private static final long MONITOR_MS = 5_000;

    private volatile DisplaySession display;
    private Method updateHbmMode;
    private Method updatePowerState;
    private Method supportsHbm;
    private Field hbmEnabled;
    private Field automatic;
    private Field timeAvailable;
    private Field lowPower;

    private ManualHbmModule() {}

    public static void install(Hooks module, ClassLoader loader, Consumer<String> note) {
        if (Build.VERSION.SDK_INT == 37 && "dada".equals(Build.DEVICE)) {
            new ManualHbmModule().installHooks(module, loader, note);
        }
    }

    private void installHooks(Hooks module, ClassLoader loader, Consumer<String> note) {
        try {
            Class<?> dpc = Class.forName("com.android.server.display.DisplayPowerController", false, loader);
            Field id = dpc.getField("mDisplayId");
            Field context = dpc.getField("mContext");
            Field handler = dpc.getField("mHandler");
            Field range = dpc.getField("mBrightnessRangeController");
            Field controller = range.getType().getField("mHbmController");
            Class<?> hbm = controller.getType();

            Method allowed = hbm.getMethod("isHbmCurrentlyAllowed");
            updateHbmMode = hbm.getMethod("updateHbmMode");
            updatePowerState = dpc.getMethod("sendUpdatePowerState");
            supportsHbm = hbm.getMethod("deviceSupportsHbm");
            Method stop = dpc.getMethod("stop");
            var constructors = dpc.getConstructors();
            if (constructors.length == 0) throw new NoSuchMethodException("default display constructor");
            hbmEnabled = hbm.getField("mHbmControllerIsEnabled");
            automatic = hbm.getField("mIsAutoBrightnessEnabled");
            timeAvailable = hbm.getField("mIsTimeAvailable");
            lowPower = hbm.getField("mIsBlockedByLowPowerMode");

            for (var caller : new Method[]{hbm.getMethod("getCurrentBrightnessMax"), hbm.getMethod("calculateHighBrightnessMode"),
                    range.getType().getMethod("getCurrentBrightnessMax")}) {
                if (!module.deoptimize(caller)) throw new IllegalStateException("HBM eligibility dispatch");
            }
            try (var group = module.group()) {
                // Preserve the native mode calculation and change only the manual eligibility gate.
                group.hook(allowed).intercept(chain -> {
                    boolean original = (Boolean) chain.proceed();
                    if (original) return true;
                    DisplaySession session = display;
                    return session != null && chain.getThisObject() == session.hbm
                            && ManualHbmPolicy.active(session.expiresAt, SystemClock.elapsedRealtime())
                            && nativeEligibility(session);
                });
                group.hook(stop).intercept(chain -> {
                    Object result = chain.proceed();
                    disconnect(chain.getThisObject());
                    return result;
                });
                for (var constructor : constructors) {
                    group.hook(constructor).intercept(chain -> {
                        Object result = chain.proceed();
                        try {
                            Object instance = chain.getThisObject();
                            if (id.getInt(instance) == Display.DEFAULT_DISPLAY) {
                                Object hbmController = controller.get(range.get(instance));
                                var displayContext = (Context) context.get(instance);
                                var displayHandler = (Handler) handler.get(instance);
                                attach(instance, hbmController, displayContext, displayHandler);
                            }
                        } catch (ReflectiveOperationException | RuntimeException error) {
                            Log.w(TAG, "Could not attach default display", error);
                        }
                        return result;
                    });
                }
                group.commit();
            }
            note.accept("MANUAL_HBM_READY");
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            note.accept("MANUAL_HBM_UNAVAILABLE " + error.getClass().getSimpleName());
        }
    }

    private synchronized void attach(Object dpc, Object hbm, Context context, Handler handler) {
        var previous = display;
        if (previous != null && previous.dpc == dpc && previous.hbm == hbm) return;
        display = null; // Revoke permission immediately; each display owner cleans its own resources.
        if (previous != null) previous.handler.post(previous::close);
        if (hbm == null) return;
        var next = new DisplaySession(dpc, hbm, context, handler);
        display = next;
        if (!handler.post(next::connect)) display = null;
    }

    private synchronized void disconnect(Object dpc) {
        var previous = display;
        if (previous == null || previous.dpc != dpc) return;
        display = null;
        previous.handler.post(previous::close);
    }

    private Availability availability(DisplaySession session) {
        try {
            if (!Boolean.TRUE.equals(supportsHbm.invoke(session.hbm))
                    || !hbmEnabled.getBoolean(session.hbm)) return Availability.UNAVAILABLE;
            int mode = Settings.System.getInt(session.context.getContentResolver(),
                    Settings.System.SCREEN_BRIGHTNESS_MODE,
                    Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC);
            if (mode != Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL) return Availability.AUTO;
            return ManualHbmPolicy.availability(nativeEligibility(session), session.power.isInteractive(),
                    session.power.isPowerSaveMode(), session.power.getCurrentThermalStatus() >= PowerManager.THERMAL_STATUS_MODERATE,
                    session.battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY));
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            return Availability.UNAVAILABLE;
        }
    }

    private boolean nativeEligibility(DisplaySession session) {
        try {
            return hbmEnabled.getBoolean(session.hbm)
                    && !automatic.getBoolean(session.hbm)
                    && timeAvailable.getBoolean(session.hbm)
                    && !lowPower.getBoolean(session.hbm);
        } catch (IllegalAccessException | RuntimeException ignored) {
            return false;
        }
    }

    private final class DisplaySession {
        final Object dpc, hbm;
        final Context context;
        final Handler handler;
        private PowerManager power;
        private BatteryManager battery;
        volatile long expiresAt;
        private boolean controlRegistered, screenRegistered;
        private final Runnable monitor = this::monitor;
        private final BroadcastReceiver controls = new BroadcastReceiver() {
            @Override public void onReceive(Context context, Intent intent) {
                if (display != DisplaySession.this || !isOrderedBroadcast()) return;
                setResultCode(control(intent));
            }
        };
        private final BroadcastReceiver screen = new BroadcastReceiver() {
            @Override public void onReceive(Context context, Intent intent) {
                if (display == DisplaySession.this) stop();
            }
        };

        DisplaySession(Object dpc, Object hbm, Context context, Handler handler) {
            this.dpc = dpc;
            this.hbm = hbm;
            this.context = context;
            this.handler = handler;
        }

        void connect() {
            if (display != this) return;
            try {
                power = context.getSystemService(PowerManager.class);
                battery = context.getSystemService(BatteryManager.class);
                if (power == null || battery == null) throw new IllegalStateException("display safety services");
                context.registerReceiver(controls, new IntentFilter(HbmControl.ACTION),
                        HbmControl.PERMISSION, handler, Context.RECEIVER_EXPORTED);
                controlRegistered = true;
                context.registerReceiver(screen, new IntentFilter(Intent.ACTION_SCREEN_OFF),
                        null, handler, Context.RECEIVER_NOT_EXPORTED);
                screenRegistered = true;
            } catch (RuntimeException error) {
                synchronized (ManualHbmModule.this) {
                    if (display == this) display = null;
                }
                Log.w(TAG, "Unable to register manual HBM Quick Settings control", error);
            }
            if (display != this) close();
        }

        void close() {
            stop();
            if (controlRegistered) unregister(controls);
            if (screenRegistered) unregister(screen);
            controlRegistered = screenRegistered = false;
        }

        private void unregister(BroadcastReceiver receiver) {
            try { context.unregisterReceiver(receiver); }
            catch (RuntimeException error) { Log.w(TAG, "Could not remove manual HBM receiver", error); }
        }

        private int control(Intent intent) {
            var current = availability(this);
            if (display != this) return HbmControl.UNAVAILABLE;
            long now = SystemClock.elapsedRealtime();
            if (!ManualHbmPolicy.active(expiresAt, now) || current != Availability.OFF) stop();
            if (intent.getBooleanExtra(HbmControl.STOP, false)) stop();
            else if (intent.getBooleanExtra(HbmControl.TOGGLE, false)) {
                if (expiresAt != 0) stop();
                else if (current == Availability.OFF) {
                    expiresAt = now + ManualHbmPolicy.SESSION_MS;
                    if (!recompute() || !handler.postDelayed(monitor, MONITOR_MS)) stop();
                }
            }
            if (display != this) return HbmControl.UNAVAILABLE;
            return switch (current) {
                case UNAVAILABLE -> HbmControl.UNAVAILABLE;
                case AUTO -> HbmControl.AUTO;
                case PROTECTED -> HbmControl.PROTECTED;
                case OFF -> ManualHbmPolicy.active(expiresAt, SystemClock.elapsedRealtime()) ? HbmControl.ON : HbmControl.OFF;
            };
        }

        private void monitor() {
            if (display != this || expiresAt == 0) return;
            long remaining = expiresAt - SystemClock.elapsedRealtime();
            if (remaining <= 0 || availability(this) != Availability.OFF) stop();
            else if (!handler.postDelayed(monitor, Math.min(MONITOR_MS, remaining))) stop();
        }

        private void stop() {
            if (expiresAt == 0) return;
            expiresAt = 0;
            handler.removeCallbacks(monitor);
            recompute();
        }

        private boolean recompute() {
            boolean requested = false;
            try {
                updateHbmMode.invoke(hbm);
                requested = true;
            } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
                Log.w(TAG, "Could not update manual HBM eligibility", error);
            }
            try {
                updatePowerState.invoke(dpc);
                return requested;
            } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
                Log.w(TAG, "Default display refresh failed", error);
                return false;
            }
        }
    }
}
