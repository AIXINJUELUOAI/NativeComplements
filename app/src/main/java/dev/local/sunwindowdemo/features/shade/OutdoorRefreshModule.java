package dev.local.sunwindowdemo.features.shade;

import dev.local.sunwindowdemo.hook.bridge.Hooks;
import android.app.ActivityManager;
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
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.util.Log;
import android.util.SparseArray;
import android.view.Display;
import dev.local.sunwindowdemo.features.shade.OutdoorRefreshPolicy.Trigger;
import dev.local.sunwindowdemo.features.shade.OutdoorRefreshSettings.Options;
import dev.local.sunwindowdemo.core.ModuleIdentity;
import dev.local.sunwindowdemo.core.ReflectiveAccess;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;

public final class OutdoorRefreshModule {
    private final Hooks module;
    private static final String TAG = "PixelOSOutdoorRefresh";
    private static final String MODE_PACKAGE = "com.android.server.display.mode.";
    private static final String APP_PACKAGE = ModuleIdentity.CURRENT.packageName();
    private static final int DISPLAY = Display.DEFAULT_DISPLAY;
    private static final float TARGET_HZ = 120f;
    private static final String USER_SWITCHED = "android.intent.action.USER_SWITCHED";
    private static final Set<String> PROTECTIVE_VOTES = Set.of(
            "PRIORITY_FLICKER_REFRESH_RATE", "PRIORITY_HIGH_BRIGHTNESS_MODE", "PRIORITY_REJECTED_MODES",
            "PRIORITY_SYNCHRONIZED_REFRESH_RATE", "PRIORITY_SYNCHRONIZED_RENDER_FRAME_RATE", "PRIORITY_LIMIT_MODE",
            "PRIORITY_AUTH_OPTIMIZER_RENDER_FRAME_RATE", "PRIORITY_LAYOUT_LIMITED_REFRESH_RATE",
            "PRIORITY_LAYOUT_LIMITED_FRAME_RATE", "PRIORITY_SYSTEM_REQUESTED_MODES", "PRIORITY_LOW_POWER_MODE_MODES",
            "PRIORITY_LOW_POWER_MODE_RENDER_RATE", "PRIORITY_SKIN_TEMPERATURE", "PRIORITY_PROXIMITY", "PRIORITY_UDFPS");

    private record VotePriorities(int outdoor, List<Integer> protective) {}
    private record ModeVote(Display.Mode mode, Object vote) {}

    private volatile Session session;

    public static void install(Hooks module, ClassLoader loader) {
        if (Build.VERSION.SDK_INT == 37) new OutdoorRefreshModule(module).installHooks(loader);
    }

    private OutdoorRefreshModule(Hooks module) { this.module = module; }

    private void installHooks(ClassLoader loader) {
        try {
            var director = Class.forName(MODE_PACKAGE + "DisplayModeDirector", false, loader);
            var vote = Class.forName(MODE_PACKAGE + "Vote", false, loader);
            var combinedVote = Class.forName(MODE_PACKAGE + "CombinedVote", false, loader)
                    .getDeclaredConstructor(List.class);
            combinedVote.setAccessible(true);
            var contextField = ReflectiveAccess.field(director, "mContext");
            var lockField = ReflectiveAccess.field(director, "mLock");
            var storageField = ReflectiveAccess.field(director, "mVotesStorage");
            var modes = ReflectiveAccess.field(director, "mSupportedModesByDisplay");
            var physical = ReflectiveAccess.method(vote, "forPhysicalRefreshRates", float.class, float.class);
            var supported = ReflectiveAccess.method(vote, "forSupportedModes", List.class);
            var priorityName = ReflectiveAccess.method(vote, "priorityToString", int.class);
            var priorities = votePriorities(priorityName);
            var currentUser = ActivityManager.class.getMethod("getCurrentUser");
            var notifyChanged = ReflectiveAccess.method(director, "notifyDesiredDisplayModeSpecsChangedLocked");
            var getVotes = ReflectiveAccess.method(storageField.getType(), "getVotes", int.class);
            var start = ReflectiveAccess.method(director, "start", SensorManager.class);
            if (contextField.getType() != Context.class || lockField.getType() != Object.class
                    || Modifier.isStatic(contextField.getModifiers()) || Modifier.isStatic(lockField.getModifiers())
                    || Modifier.isStatic(storageField.getModifiers()) || Modifier.isStatic(start.getModifiers())
                    || Modifier.isStatic(modes.getModifiers()) || modes.getType() != SparseArray.class
                    || start.getReturnType() != void.class || notifyChanged.getReturnType() != void.class
                    || Modifier.isStatic(notifyChanged.getModifiers()) || Modifier.isStatic(getVotes.getModifiers())
                    || getVotes.getReturnType() != SparseArray.class || physical.getReturnType() != vote
                    || supported.getReturnType() != vote || !vote.isAssignableFrom(combinedVote.getDeclaringClass())
                    || !Modifier.isStatic(physical.getModifiers()) || !Modifier.isStatic(supported.getModifiers()))
                throw new NoSuchMethodException("display votes");
            if (!module.deoptimize(ReflectiveAccess.method(director, "getDesiredDisplayModeSpecs", int.class)))
                throw new IllegalStateException("display vote dispatch");
            try (var hooks = module.group()) {
                hooks.hook(getVotes).intercept(chain -> {
                    Object result = chain.proceed();
                    var current = session;
                    if (current == null || chain.getThisObject() != current.storage
                            || (int) chain.getArg(0) != DISPLAY || !Thread.holdsLock(current.lock)) return result;
                    var voteForMode = current.activeVote;
                    if (voteForMode == null || result == null || !current.nativeModePresent(voteForMode.mode())) return result;
                    @SuppressWarnings("unchecked") var votes = (SparseArray<Object>) result;
                    return scopedVotes(votes, priorities.outdoor(), priorities.protective(), voteForMode.vote());
                });
                hooks.hook(start).intercept(chain -> {
                    Object result = chain.proceed();
                    synchronized (this) {
                        if (session != null) return result;
                        HandlerThread worker = null;
                        try {
                            var instance = chain.getThisObject();
                            var context = (Context) contextField.get(instance);
                            worker = new HandlerThread(TAG);
                            worker.start();
                            var handler = new Handler(worker.getLooper());
                            var current = new Session(context, handler, (SensorManager) chain.getArg(0),
                                    instance, lockField.get(instance), storageField.get(instance), notifyChanged,
                                    physical, supported, combinedVote, modes, currentUser);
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
            Log.i(TAG, "Outdoor refresh hook installed, priority " + priorities.outdoor());
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            Log.w(TAG, "Outdoor refresh unavailable", error);
        }
    }

    private static VotePriorities votePriorities(Method priorityName) throws ReflectiveOperationException {
        if (!Modifier.isStatic(priorityName.getModifiers()) || priorityName.getReturnType() != String.class)
            throw new NoSuchMethodException("display vote priority");
        int outdoor = -1;
        var protective = new ArrayList<Integer>();
        for (int priority = 0; priority < 64; priority++) {
            var name = (String) priorityName.invoke(null, priority);
            if ("PRIORITY_FLICKER_REFRESH_RATE_SWITCH".equals(name)) outdoor = priority;
            else if (name != null && PROTECTIVE_VOTES.contains(name)) protective.add(priority);
        }
        if (outdoor < 0 || protective.size() != PROTECTIVE_VOTES.size())
            throw new NoSuchFieldException("display vote priorities");
        return new VotePriorities(outdoor, List.copyOf(protective));
    }

    static SparseArray<Object> scopedVotes(SparseArray<Object> votes, int priority, List<Integer> protective, Object vote) {
        if (votes.indexOfKey(priority) >= 0) return votes;
        // Conflicts would otherwise discard lower-priority native votes, including low power and rejected modes.
        for (int protectedPriority : protective) {
            if (votes.indexOfKey(protectedPriority) >= 0) return votes;
        }
        var scoped = votes.clone();
        scoped.put(priority, vote);
        return scoped;
    }

    private static final class Session implements DisplayManager.DisplayListener, SensorEventListener {
        private static final Options DEFAULTS = Options.from(new android.os.Bundle());

        private final Context context;
        private final Handler handler;
        private final SensorManager sensors;
        private final DisplayManager displays;
        private final Object director, lock, storage;
        private final Method notifyChanged, physical, supported, currentUser;
        private final Field modes;
        private final Constructor<?> combined;
        private final Runnable readSettings = this::readSettings;
        private ModeVote fixedVote;
        private volatile ModeVote activeVote;
        private Options options = DEFAULTS;
        private boolean started, listeningToLight, screenOn, ownerForeground, refreshPending;
        private float lastLux = Float.NaN;

        Session(Context context, Handler handler, SensorManager sensors, Object director, Object lock,
                Object storage, Method notifyChanged, Method physical, Method supported, Constructor<?> combined,
                Field modes, Method currentUser) {
            this.context = context;
            this.handler = handler;
            this.sensors = Objects.requireNonNull(sensors);
            this.director = director;
            this.lock = Objects.requireNonNull(lock);
            this.storage = Objects.requireNonNull(storage);
            this.notifyChanged = notifyChanged;
            this.physical = physical;
            this.supported = supported;
            this.combined = combined;
            this.modes = modes;
            this.currentUser = currentUser;
            displays = Objects.requireNonNull(context.getSystemService(DisplayManager.class));
        }

        void start() {
            try {
                var lifecycle = new IntentFilter(Intent.ACTION_BOOT_COMPLETED);
                lifecycle.addAction(USER_SWITCHED);
                context.registerReceiver(new BroadcastReceiver() {
                    @Override public void onReceive(Context context, Intent intent) {
                        if (Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction())) startMonitoring();
                        else if (started) update(true);
                    }
                }, lifecycle, null, handler, Context.RECEIVER_NOT_EXPORTED);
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
            if (started) {
                try { ShadeHostStatus.observeDisplay(context, handler, this::support); }
                catch (RuntimeException error) { Log.w(TAG, "Cannot report outdoor refresh qualification", error); }
                readSettings();
            }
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
                ownerForeground = (Integer) currentUser.invoke(null) == 0;
                var display = displays.getDisplay(DISPLAY);
                screenOn = display != null && display.getState() == Display.STATE_ON;
                updateMode(ownerForeground && screenOn && options.enabled() ? display : null);
            } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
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
            Display.Mode next = fixedMode(display);
            if (next == null) fixedVote = null;
            else if (fixedVote == null || !next.equals(fixedVote.mode())) {
                float rate = next.getRefreshRate();
                fixedVote = new ModeVote(next, combined.newInstance(List.of(physical.invoke(null, rate, rate),
                        supported.invoke(null, List.of(next.getModeId())))));
            }
        }

        private int support() {
            var candidate = fixedMode(displays.getDisplay(DISPLAY));
            synchronized (lock) {
                if (candidate == null || !nativeModePresent(candidate)) return 0;
            }
            return ShadeHostStatus.FIXED_REFRESH
                    | (sensors.getDefaultSensor(Sensor.TYPE_LIGHT) != null ? ShadeHostStatus.AMBIENT_LIGHT : 0);
        }

        private boolean nativeModePresent(Display.Mode candidate) {
            try {
                var entries = (SparseArray<?>) modes.get(director);
                if (entries != null && entries.get(DISPLAY) instanceof Display.Mode[] currentModes) {
                    for (var mode : currentModes) {
                        if (mode.getModeId() == candidate.getModeId()
                                && mode.getPhysicalWidth() == candidate.getPhysicalWidth()
                                && mode.getPhysicalHeight() == candidate.getPhysicalHeight()
                                && mode.getRefreshRate() == candidate.getRefreshRate()
                                && mode.getAlternativeRefreshRates().length == 0) return true;
                    }
                }
            } catch (IllegalAccessException unavailable) {
                return false;
            }
            return false;
        }

        private static Display.Mode fixedMode(Display display) {
            if (display == null) return null;
            var current = display.getMode();
            for (var mode : display.getSupportedModes()) {
                if (mode.getPhysicalWidth() == current.getPhysicalWidth()
                        && mode.getPhysicalHeight() == current.getPhysicalHeight()
                        && Math.abs(mode.getRefreshRate() - TARGET_HZ) < 0.01f
                        && mode.getAlternativeRefreshRates().length == 0) return mode;
            }
            return null;
        }

        private void evaluate(boolean reset) {
            var trigger = options.trigger();
            float sample = lastLux;
            if (options.enabled() && ownerForeground && screenOn && trigger == Trigger.BRIGHTNESS) sample = readBrightness();
            int threshold = trigger == Trigger.BRIGHTNESS ? options.brightness() : options.light();
            boolean active = !refreshPending && OutdoorRefreshPolicy.vote(options.enabled(), ownerForeground && screenOn, fixedVote != null,
                    trigger, sample, threshold, !reset && activeVote == fixedVote);
            var vote = active ? fixedVote : null;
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
