package dev.local.sunwindowdemo.features.manualhbm;

import dev.local.sunwindowdemo.hook.bridge.Hooks;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.provider.Settings;
import dev.local.sunwindowdemo.features.manualhbm.ManualHbmPolicy.Availability;
import dev.local.sunwindowdemo.core.ModuleIdentity;
import android.util.Log;
import android.view.Display;
import java.util.function.Consumer;

public final class ManualHbmModule {
    private static final String TAG = "PixelOSManualHBM";
    private static final String USER_SWITCHED = "android.intent.action.USER_SWITCHED";
    private static final long MONITOR_MS = 5_000;

    private volatile DisplaySession display;
    private ManualHbmAccess access;

    private ManualHbmModule() {}

    public static void install(Hooks module, ClassLoader loader, Consumer<String> note) {
        if (Build.VERSION.SDK_INT == 37) {
            new ManualHbmModule().installHooks(module, loader, note);
        }
    }

    private void installHooks(Hooks module, ClassLoader loader, Consumer<String> note) {
        try {
            Class<?> dpc = Class.forName("com.android.server.display.DisplayPowerController", false, loader);
            access = ManualHbmAccess.resolve(dpc);
            var constructors = dpc.getDeclaredConstructors();
            if (constructors.length == 0) throw new NoSuchMethodException("default display constructor");
            for (var caller : access.callers()) {
                if (!module.deoptimize(caller)) throw new IllegalStateException("HBM eligibility dispatch");
            }
            try (var group = module.group()) {
                // Preserve the native mode calculation and change only the manual eligibility gate.
                group.hook(access.allowed()).intercept(chain -> {
                    boolean original = (Boolean) chain.proceed();
                    if (original) return true;
                    DisplaySession session = display;
                    return session != null && chain.getThisObject() == session.hbm
                            && Looper.myLooper() == session.handler.getLooper()
                            && ManualHbmPolicy.active(session.expiresAt, SystemClock.elapsedRealtime())
                            && nativeEligibility(session);
                });
                group.hook(access.stop()).intercept(chain -> {
                    disconnect(chain.getThisObject());
                    return chain.proceed();
                });
                for (var constructor : constructors) {
                    group.hook(constructor).intercept(chain -> {
                        Object result = chain.proceed();
                        try {
                            Object instance = chain.getThisObject();
                            if (access.displayId().getInt(instance) == Display.DEFAULT_DISPLAY) {
                                Object hbmController = access.controller(instance);
                                var displayContext = (Context) access.context().get(instance);
                                var displayHandler = (Handler) access.handler().get(instance);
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
        if (previous != null) previous.handler.post(() -> previous.close(true));
        if (hbm == null) return;
        var next = new DisplaySession(dpc, hbm, context, handler);
        display = next;
        if (!next.handler.post(next::connect)) display = null;
    }

    private synchronized void disconnect(Object dpc) {
        var previous = display;
        if (previous == null || previous.dpc != dpc) return;
        display = null;
        previous.handler.post(() -> previous.close(false));
    }

    private Availability availability(DisplaySession session) {
        try {
            if (!access.limits().supported(session.hbm)) return Availability.UNAVAILABLE;
            if (!session.foreground()) return Availability.UNAVAILABLE;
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
            return (session.expiresAt == 0 || session.panel == access.panel().get(session.dpc))
                    && access.limits().eligible(session.hbm);
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            return false;
        }
    }

    private final class DisplaySession {
        final Object dpc, hbm;
        final Context context;
        final Handler handler;
        private PowerManager power;
        private BatteryManager battery;
        private Object panel;
        volatile long expiresAt;
        private boolean controlRegistered, screenRegistered;
        private final Runnable monitor = this::monitor;
        private final BroadcastReceiver controls = new BroadcastReceiver() {
            @Override public void onReceive(Context context, Intent intent) {
                if (display != DisplaySession.this || !isOrderedBroadcast() || !HbmControl.ACTION.equals(intent.getAction())) return;
                try {
                    if (getSentFromUid() != context.getPackageManager().getPackageUid(ModuleIdentity.CURRENT.packageName(), 0)
                            || !foreground()) return;
                    boolean stop = intent.getBooleanExtra(HbmControl.STOP, false);
                    boolean toggle = intent.getBooleanExtra(HbmControl.TOGGLE, false);
                    setResultCode(control(stop, toggle));
                    if (!stop && !toggle) {
                        var tile = new ComponentName(ModuleIdentity.CURRENT.packageName(), HbmTileService.class.getName());
                        String tiles = Settings.Secure.getString(context.getContentResolver(), "sysui_qs_tiles");
                        getResultExtras(true).putBoolean(HbmControl.LISTED, HbmControl.listed(tiles, tile));
                    }
                } catch (ReflectiveOperationException | android.content.pm.PackageManager.NameNotFoundException
                         | RuntimeException unavailable) {
                    // The HBM state remains meaningful if only the tile list cannot be read.
                }
            }
        };
        private final BroadcastReceiver screen = new BroadcastReceiver() {
            @Override public void onReceive(Context context, Intent intent) {
                if (display != DisplaySession.this) return;
                if (PowerManager.ACTION_POWER_SAVE_MODE_CHANGED.equals(intent.getAction())) monitor();
                else stop();
            }
        };

        DisplaySession(Object dpc, Object hbm, Context context, Handler handler) {
            this.dpc = dpc;
            this.hbm = hbm;
            this.context = context;
            // Native MSG_STOP clears its own Handler, including any callbacks posted after stop().
            this.handler = new Handler(handler.getLooper());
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
                var protection = new IntentFilter(Intent.ACTION_SCREEN_OFF);
                protection.addAction(USER_SWITCHED);
                protection.addAction(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED);
                context.registerReceiver(screen, protection, null, handler, Context.RECEIVER_NOT_EXPORTED);
                screenRegistered = true;
            } catch (RuntimeException error) {
                synchronized (ManualHbmModule.this) {
                    if (display == this) display = null;
                }
                Log.w(TAG, "Unable to register manual HBM Quick Settings control", error);
            }
            if (display != this) close(false);
        }

        void close(boolean restore) {
            if (restore) stop();
            else {
                expiresAt = 0;
                handler.removeCallbacks(monitor);
            }
            if (controlRegistered) unregister(controls);
            if (screenRegistered) unregister(screen);
            controlRegistered = screenRegistered = false;
        }

        private void unregister(BroadcastReceiver receiver) {
            try { context.unregisterReceiver(receiver); }
            catch (RuntimeException error) { Log.w(TAG, "Could not remove manual HBM receiver", error); }
        }

        boolean foreground() throws ReflectiveOperationException {
            // The receiver and brightness settings belong to the system user.
            return (Integer) access.currentUser().invoke(null) == 0;
        }

        private int control(boolean stopRequested, boolean toggle) {
            var current = availability(this);
            if (display != this) return HbmControl.UNAVAILABLE;
            boolean active = ManualHbmPolicy.active(expiresAt, SystemClock.elapsedRealtime());
            if (stopRequested) stop();
            else if (toggle) {
                if (active || expiresAt != 0) stop();
                else if (current == Availability.OFF) {
                    try {
                        panel = access.panel().get(dpc);
                    } catch (IllegalAccessException unavailable) {
                        return HbmControl.UNAVAILABLE;
                    }
                    if (panel == null) return HbmControl.UNAVAILABLE;
                    expiresAt = SystemClock.elapsedRealtime() + ManualHbmPolicy.SESSION_MS;
                    if (!recompute() || !handler.postDelayed(monitor, MONITOR_MS)) {
                        stop();
                        return HbmControl.UNAVAILABLE;
                    }
                    if (!sunlight()) {
                        stop();
                        return HbmControl.PROTECTED;
                    }
                }
            }
            if (display != this) return HbmControl.UNAVAILABLE;
            return switch (current) {
                case UNAVAILABLE -> HbmControl.UNAVAILABLE;
                case AUTO -> HbmControl.AUTO;
                case PROTECTED -> HbmControl.PROTECTED;
                case OFF -> ManualHbmPolicy.active(expiresAt, SystemClock.elapsedRealtime()) && sunlight()
                        ? HbmControl.ON : HbmControl.OFF;
            };
        }

        private void monitor() {
            handler.removeCallbacks(monitor);
            if (display != this || expiresAt == 0) return;
            long remaining = expiresAt - SystemClock.elapsedRealtime();
            if (remaining <= 0 || availability(this) != Availability.OFF) stop();
            else if (!handler.postDelayed(monitor, Math.min(MONITOR_MS, remaining))) stop();
        }

        private void stop() {
            if (expiresAt == 0) return;
            expiresAt = 0;
            panel = null;
            handler.removeCallbacks(monitor);
            recompute();
        }

        private boolean sunlight() {
            try {
                return (Integer) access.mode().invoke(hbm) == access.sunlight();
            } catch (ReflectiveOperationException | RuntimeException unavailable) {
                return false;
            }
        }

        private boolean recompute() {
            boolean requested = false;
            try {
                access.updateHbm().invoke(hbm);
                requested = true;
            } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
                Log.w(TAG, "Could not update manual HBM eligibility", error);
            }
            try {
                access.updatePower().invoke(dpc);
                return requested;
            } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
                Log.w(TAG, "Default display refresh failed", error);
                return false;
            }
        }
    }
}
