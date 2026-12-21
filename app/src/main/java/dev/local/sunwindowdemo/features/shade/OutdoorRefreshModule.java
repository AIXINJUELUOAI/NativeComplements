package dev.local.sunwindowdemo.features.shade;

import dev.local.sunwindowdemo.hook.bridge.Hooks;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.database.ContentObserver;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.hardware.display.DisplayManager;
import android.os.Handler;
import android.os.HandlerThread;
import android.util.Log;
import android.util.SparseArray;
import android.view.Display;
import dev.local.sunwindowdemo.features.shade.OutdoorRefreshPolicy.Trigger;
import dev.local.sunwindowdemo.features.shade.OutdoorRefreshSettings.Options;
import dev.local.sunwindowdemo.core.ModuleIdentity;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.List;

public final class OutdoorRefreshModule {
    private final Hooks module;
    private static final String TAG = "PixelOSOutdoorRefresh";
    private static final String MODE_PACKAGE = "com.android.server.display.mode.";
    private static final String APP_PACKAGE = ModuleIdentity.CURRENT.packageName();
    private static final int DISPLAY = Display.DEFAULT_DISPLAY;
    private static final float TARGET_HZ = 120f;

    private volatile Session session;

    public static void install(Hooks module, ClassLoader loader) {
        if (OutdoorRefreshSettings.supportedDevice()) new OutdoorRefreshModule(module).installHooks(loader);
    }

    private OutdoorRefreshModule(Hooks module) { this.module = module; }

    private void installHooks(ClassLoader loader) {
        try {
            var director = Class.forName(MODE_PACKAGE + "DisplayModeDirector", false, loader);
            var vote = Class.forName(MODE_PACKAGE + "Vote", false, loader);
            var combinedVote = Class.forName(MODE_PACKAGE + "CombinedVote", false, loader)
                    .getDeclaredConstructor(List.class);
            combinedVote.setAccessible(true);
            var contextField = director.getField("mContext");
            var lockField = director.getField("mLock");
            var storageField = director.getField("mVotesStorage");
            var physical = vote.getMethod("forPhysicalRefreshRates", float.class, float.class);
            var supported = vote.getMethod("forSupportedModes", List.class);
            var priorityName = vote.getMethod("priorityToString", int.class);
            int priority = findFlickerSwitchPriority(priorityName);
            var notifyChanged = director.getMethod("notifyDesiredDisplayModeSpecsChangedLocked");
            var getVotes = storageField.getType().getMethod("getVotes", int.class);
            if (getVotes.getReturnType() != SparseArray.class) throw new NoSuchMethodException("display votes");
            var start = director.getMethod("start", SensorManager.class);
            if (!module.deoptimize(director.getMethod("getDesiredDisplayModeSpecs", int.class)))
                throw new IllegalStateException("display vote dispatch");
            try (var hooks = module.group()) {
                hooks.hook(getVotes).intercept(chain -> {
                    Object result = chain.proceed();
                    var current = session;
                    if (current == null || chain.getThisObject() != current.storage
                            || (int) chain.getArg(0) != DISPLAY) return result;
                    Object activeVote = current.activeVote;
                    if (activeVote == null || result == null) return result;
                    @SuppressWarnings("unchecked")
                    var votes = (SparseArray<Object>) result;
                    if (votes.indexOfKey(priority) >= 0) return result;
                    var scopedVotes = votes.clone();
                    scopedVotes.put(priority, activeVote);
                    return scopedVotes;
                });
                hooks.hook(start).intercept(chain -> {
                    Object result = chain.proceed();
                    synchronized (this) {
                        if (session != null) return result;
                        HandlerThread worker = null;
                        try {
                            var instance = chain.getThisObject();
                            var context = (Context) contextField.get(instance);
                            if (!PixelOsShade.supports(context)) return result;
                            worker = new HandlerThread(TAG);
                            worker.start();
                            var handler = new Handler(worker.getLooper());
                            var current = new Session(context, handler, (SensorManager) chain.getArg(0),
                                    instance, lockField.get(instance), storageField.get(instance), notifyChanged,
                                    physical, supported, combinedVote);
                            session = current;
                            if (!handler.post(current::start)) throw new IllegalStateException("display worker stopped");
                        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
                            session = null;
                            if (worker != null) worker.quit();
                            Log.w(TAG, "Could not attach display policy", error);
                        }
                    }
                    return result;
                });
                hooks.commit();
            }
            Log.i(TAG, "Outdoor refresh hook installed, priority " + priority);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            Log.w(TAG, "Outdoor refresh unavailable", error);
        }
    }

    private static int findFlickerSwitchPriority(Method priorityName) throws ReflectiveOperationException {
        for (int priority = 0; priority < 64; priority++) {
            if ("PRIORITY_FLICKER_REFRESH_RATE_SWITCH".equals(priorityName.invoke(null, priority))) {
                return priority;
            }
        }
        throw new NoSuchFieldException("PRIORITY_FLICKER_REFRESH_RATE_SWITCH");
    }

    private static final class Session implements DisplayManager.DisplayListener, SensorEventListener {
        private static final Options DEFAULTS = Options.from(new android.os.Bundle());

        private final Context context;
        private final Handler handler;
        private final SensorManager sensors;
        private final DisplayManager displays;
        private final Object director, lock, storage;
        private final Method notifyChanged, physical, supported;
        private final Constructor<?> combined;
        private final Runnable readSettings = this::readSettings;
        private Display.Mode fixedMode;
        private Object fixedVote;
        private volatile Object activeVote;
        private Options options = DEFAULTS;
        private boolean started, listeningToLight, screenOn, refreshPending;
        private float lastLux = Float.NaN;

        Session(Context context, Handler handler, SensorManager sensors, Object director, Object lock,
                Object storage, Method notifyChanged, Method physical, Method supported, Constructor<?> combined) {
            this.context = context;
            this.handler = handler;
            this.sensors = sensors;
            this.director = director;
            this.lock = lock;
            this.storage = storage;
            this.notifyChanged = notifyChanged;
            this.physical = physical;
            this.supported = supported;
            this.combined = combined;
            displays = context.getSystemService(DisplayManager.class);
        }

        void start() {
            try {
                context.registerReceiver(new BroadcastReceiver() {
                    @Override public void onReceive(Context context, Intent intent) { startMonitoring(); }
                }, new IntentFilter(Intent.ACTION_BOOT_COMPLETED), null, handler, Context.RECEIVER_NOT_EXPORTED);
                if (context.getSystemService(android.os.UserManager.class).isUserUnlocked()) startMonitoring();
            } catch (RuntimeException error) {
                Log.w(TAG, "Could not initialize outdoor refresh", error);
            }
        }

        private void startMonitoring() {
            if (started) return;
            boolean displayRegistered = false, packagesRegistered = false;
            var packagesChanged = new BroadcastReceiver() {
                @Override public void onReceive(Context context, Intent intent) {
                    if (intent.getBooleanExtra(Intent.EXTRA_REPLACING, false)
                            && Intent.ACTION_PACKAGE_REMOVED.equals(intent.getAction())) return;
                    readSettings();
                }
            };
            try {
                displays.registerDisplayListener(handler::post, DisplayManager.EVENT_TYPE_DISPLAY_ADDED
                        | DisplayManager.EVENT_TYPE_DISPLAY_REMOVED | DisplayManager.EVENT_TYPE_DISPLAY_CHANGED
                        | DisplayManager.EVENT_TYPE_DISPLAY_STATE | DisplayManager.EVENT_TYPE_DISPLAY_BRIGHTNESS, this);
                displayRegistered = true;
                var packages = new IntentFilter();
                packages.addAction(Intent.ACTION_PACKAGE_ADDED);
                packages.addAction(Intent.ACTION_PACKAGE_REMOVED);
                packages.addDataScheme("package");
                packages.addDataSchemeSpecificPart(APP_PACKAGE, android.os.PatternMatcher.PATTERN_LITERAL);
                context.registerReceiver(packagesChanged, packages, null, handler, Context.RECEIVER_NOT_EXPORTED);
                packagesRegistered = true;
                context.getContentResolver().registerContentObserver(OutdoorRefreshSettings.URI, false,
                        new ContentObserver(handler) {
                            @Override public void onChange(boolean selfChange) {
                                handler.removeCallbacks(readSettings);
                                handler.post(readSettings);
                            }
                        });
                started = true;
            } catch (RuntimeException error) {
                if (packagesRegistered) {
                    try { context.unregisterReceiver(packagesChanged); } catch (RuntimeException ignored) {}
                }
                if (displayRegistered) {
                    try { displays.unregisterDisplayListener(this); } catch (RuntimeException ignored) {}
                }
                Log.w(TAG, "Could not monitor outdoor refresh triggers", error);
            }
            if (started) readSettings();
        }

        private void readSettings() {
            Options next = DEFAULTS;
            try {
                var values = context.getContentResolver().call(OutdoorRefreshSettings.URI, OutdoorRefreshSettings.READ, null, null);
                if (values != null) next = Options.from(values);
            } catch (RuntimeException error) {
                Log.w(TAG, "Outdoor refresh settings unavailable", error);
            }
            boolean reset = !options.equals(next);
            options = next;
            update(reset);
        }

        private void update(boolean reset) {
            try {
                var display = displays.getDisplay(DISPLAY);
                screenOn = display != null && display.getState() == Display.STATE_ON;
                updateMode(screenOn && options.enabled() ? display : null);
            } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
                fixedMode = null;
                fixedVote = null;
                Log.w(TAG, "Could not read the default display mode", error);
            }
            boolean useLight = fixedVote != null && options.trigger() == Trigger.LIGHT;
            if (useLight != listeningToLight) {
                lastLux = Float.NaN;
                try {
                    if (useLight) {
                        var sensor = sensors.getDefaultSensor(Sensor.TYPE_LIGHT);
                        listeningToLight = sensor != null && sensors.registerListener(this, sensor,
                                SensorManager.SENSOR_DELAY_NORMAL, handler);
                    } else {
                        listeningToLight = false;
                        sensors.unregisterListener(this);
                    }
                } catch (RuntimeException unavailable) {
                    listeningToLight = false;
                    Log.w(TAG, "Could not change ambient light observation", unavailable);
                }
            }
            evaluate(reset);
        }

        private void updateMode(Display display) throws ReflectiveOperationException {
            Display.Mode next = null;
            if (display != null) {
                var current = display.getMode();
                for (var mode : display.getSupportedModes()) {
                    if (mode.getPhysicalWidth() == current.getPhysicalWidth()
                            && mode.getPhysicalHeight() == current.getPhysicalHeight()
                            && Math.abs(mode.getRefreshRate() - TARGET_HZ) < 0.01f
                            && mode.getAlternativeRefreshRates().length == 0) {
                        next = mode;
                        break;
                    }
                }
            }
            if (java.util.Objects.equals(fixedMode, next)) return;
            fixedMode = next;
            if (next == null) fixedVote = null;
            else {
                float rate = next.getRefreshRate();
                fixedVote = combined.newInstance(List.of(physical.invoke(null, rate, rate),
                        supported.invoke(null, List.of(next.getModeId()))));
            }
        }

        private void evaluate(boolean reset) {
            var trigger = options.trigger();
            float sample = lastLux;
            if (options.enabled() && screenOn && trigger == Trigger.BRIGHTNESS) sample = readBrightness();
            int threshold = trigger == Trigger.BRIGHTNESS ? options.brightness() : options.light();
            boolean active = !refreshPending && OutdoorRefreshPolicy.vote(options.enabled(), screenOn, fixedVote != null,
                    trigger, sample, threshold, !reset && activeVote == fixedVote);
            Object vote = active ? fixedVote : null;
            if (!refreshPending && vote == activeVote) return;
            synchronized (lock) {
                activeVote = vote;
                try {
                    notifyChanged.invoke(director);
                    refreshPending = false;
                    Log.i(TAG, (active ? "Requested fixed 120 Hz" : "Restored default display policy")
                            + " (" + options.trigger() + ")");
                } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
                    activeVote = null;
                    // Native may have already consumed an override. Restore on the next display
                    // or configuration event even though this adapter no longer supplies a vote.
                    refreshPending = true;
                    Log.w(TAG, "Could not update display policy", error);
                }
            }
        }

        private float readBrightness() {
            try {
                return displays.getBrightness(DISPLAY, DisplayManager.BRIGHTNESS_UNIT_PERCENTAGE);
            } catch (RuntimeException error) {
                Log.w(TAG, "Could not read display brightness percentage", error);
                return Float.NaN;
            }
        }

        @Override public void onDisplayAdded(int id) { if (id == DISPLAY) update(false); }
        @Override public void onDisplayRemoved(int id) { if (id == DISPLAY) update(false); }
        @Override public void onDisplayChanged(int id) { if (id == DISPLAY) update(false); }
        @Override public void onAccuracyChanged(Sensor sensor, int accuracy) {}
        @Override public void onSensorChanged(SensorEvent event) {
            if (!listeningToLight || event.values.length == 0) return;
            lastLux = event.values[0];
            evaluate(false);
        }
    }
}
