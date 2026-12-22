package dev.local.sunwindowdemo.features.background;

import dev.local.sunwindowdemo.hook.bridge.Hooks;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.database.ContentObserver;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Process;
import android.os.RemoteException;
import android.os.SystemClock;
import dev.local.sunwindowdemo.core.HostSnapshot;
import dev.local.sunwindowdemo.core.ModuleIdentity;
import dev.local.sunwindowdemo.features.background.BackgroundStore.WakeLockRule;
import dev.local.sunwindowdemo.features.background.StartupControl.Path;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

import dev.local.sunwindowdemo.background.runtime.ProtectionPool;
import dev.local.sunwindowdemo.contracts.BackgroundProtection;

/** Owns immutable host snapshots. Package, audio and configuration queries stay off AM/WM locks. */
public final class BackgroundHost {
    private record Snapshot(Map<Integer, String> apps, Map<Integer, WakeLockRule> wakeLocks) {}
    private static final Snapshot EMPTY = new Snapshot(Map.of(), Map.of());
    private static volatile BackgroundHost live;
    private volatile Snapshot state = EMPTY;
    final BackgroundStartup startup;
    private Consumer<Set<Integer>> refreshJobs = uids -> {};
    private Consumer<Set<Integer>> refreshAlarms = uids -> {};
    private Consumer<Set<Integer>> refreshProcesses = uids -> {};
    private Consumer<Set<Integer>> refreshNetwork = uids -> {};
    private Consumer<Set<Integer>> refreshServiceTimeouts = uids -> {};
    private final Set<Integer> changedStartupUids = new HashSet<>();
    private boolean startupRefreshPending; // guarded by changedStartupUids
    private Set<StartupControl.Identity> protectedApps = Set.of(); // worker only
    private volatile Set<Integer> visibleWindows = Set.of();
    private final ProtectionPool claims = new ProtectionPool(this::publishWindows,
            this::parking, this::protectedUid);
    private volatile Set<Integer> playback = Set.of();
    private volatile Set<Integer> gps = Set.of();
    private final Map<Integer, Integer> uidStates = new ConcurrentHashMap<>();
    private record VisibleProcess(int uid, int pid) {}
    private final Map<Object, VisibleProcess> nativeVisible = new ConcurrentHashMap<>();
    private final Map<Integer, VisibleProcess> nativeVisiblePids = new ConcurrentHashMap<>();
    private final Map<Integer, Integer> nativeVisibleCount = new ConcurrentHashMap<>();
    private final Map<Integer, Long> foregroundChanges = new ConcurrentHashMap<>();
    private final Consumer<String> log;
    final Handler worker;
    private volatile Object manager;
    private volatile Context context;
    private HostSnapshot config;
    private Bundle loadedConfig;
    private final Map<Integer, String> installedApps = new HashMap<>();
    private IBinder providerSession;
    private IBinder.DeathRecipient providerDeath;
    private boolean configLive; // worker only; callbacks use StartupControl's published policy
    private BackgroundFreezerAccess freezerAccess;
    private volatile BackgroundWakeLockAccess wakeLockAccess;
    private volatile boolean uidStateReady;
    private volatile boolean visibilityReady;
    private volatile boolean playbackReady;
    private volatile boolean gpsReady;
    private final Runnable refreshStartup = this::refreshStartup;
    private final Runnable reload = this::reload;
    private record LaunchEvent(StartupControl.User owner, StartupControl.User target, Bundle row) {}
    private final ArrayDeque<LaunchEvent> launchQueue = new ArrayDeque<>();
    private static final int MAX_PENDING_LAUNCHES = 256;
    private static final int PHASE_THIRD_PARTY_APPS_CAN_START = 600;
    private static final String EXTRA_USER_HANDLE = "android.intent.extra.user_handle";
    private boolean launchFlushScheduled; // guarded by launchQueue

    private BackgroundHost(Consumer<String> log, StartupControl startupControl) {
        this.log = log;
        startup = new BackgroundStartup(this, startupControl);
        HandlerThread thread = new HandlerThread("NativeComplements-Background", android.os.Process.THREAD_PRIORITY_BACKGROUND);
        thread.start();
        try { worker = new Handler(thread.getLooper()); }
        catch (RuntimeException | LinkageError failure) { thread.quit(); throw failure; }
    }

    public static void install(Hooks module, ClassLoader loader, Consumer<String> log, StartupControl startupControl) {
        BackgroundHost host = new BackgroundHost(log, startupControl);
        // Every policy needs the AM context. Do not install observers or publish a host
        // when the only connection point is absent.
        if (!host.installConnection(module, loader)) {
            host.worker.getLooper().quit();
            return;
        }
        live = host;
        host.installUidState(module, loader);
        host.installVisibleActivities(module, loader);
        if (android.os.Build.VERSION.SDK_INT == 37) {
            try { ThanoxAccess.observePublication(module, loader, host.startup); }
            catch (ReflectiveOperationException | RuntimeException | LinkageError failure) { host.unavailable("STARTUP_THANOX", failure); }
            host.installPath(Path.STOP_OBSERVATION, "STARTUP_STOPS", () -> StartupStopAccess.install(module, loader, host));
            host.installPath(Path.RECENTS, "STARTUP_RECENTS", () -> StartupLifecycleAccess.install(module, loader, host));
            host.installPath(Path.SERVICE_RESTART, "STARTUP_SERVICE_RESTART", () -> StartupServiceRestartAccess.install(module, loader, host));
            host.installPath(Path.JOB_ADMISSION, "STARTUP_JOB_ADMISSION", () -> StartupScheduleAccess.installJobAdmission(module, loader, host));
            host.installPath(Path.JOB_PROTECTION, "STARTUP_JOB_PROTECTION", () -> host.refreshJobs = StartupScheduleAccess.installJobs(module, loader, host));
            host.installPath(Path.ALARM_ADMISSION, "STARTUP_ALARM_ADMISSION", () -> StartupScheduleAccess.installAlarmAdmission(module, loader, host));
            host.installPath(Path.ALARM_PROTECTION, "STARTUP_ALARM_PROTECTION", () -> host.refreshAlarms = StartupScheduleAccess.installAlarms(module, loader, host));
            host.installPath(Path.SERVICE_POLICY, "STARTUP_SERVICE_POLICY", () -> StartupRestrictionAccess.install(module, loader, host));
            host.installPath(Path.SERVICE_TIMEOUT, "STARTUP_SERVICE_TIMEOUT", () -> host.refreshServiceTimeouts = StartupServiceTimeoutAccess.install(module, loader, host));
            host.installPath(Path.NETWORK, "STARTUP_NETWORK", () -> host.refreshNetwork = StartupNetworkAccess.install(module, loader, host));
            try { StartupInputMethod.install(module, loader, host); }
            catch (ReflectiveOperationException | RuntimeException | LinkageError failure) { host.unavailable("STARTUP_INPUT_METHOD", failure); }
        }
        try { host.wakeLockAccess = BackgroundWakeLockAccess.install(module, loader, host); }
        catch (ReflectiveOperationException | RuntimeException | LinkageError failure) { host.unavailable("WAKE_LOCK", failure); }
        host.installPath(Path.BOOT, "AUTOSTART_BOOT", () -> BackgroundBootAccess.install(module, loader, host));
        BackgroundStartAccess.install(module, loader, host);
        host.installPath(Path.ACCOUNT, "LAUNCH_ACCOUNT", () -> StartupAccountAccess.install(module, loader, host));
        host.installPath(Path.SERVICE_BIND, "LAUNCH", () -> BackgroundBindAccess.install(module, loader, host));
        host.installPath(Path.COMPANION_BIND, "LAUNCH_COMPANION", () -> StartupCompanionAccess.install(module, loader, host));
        BackgroundProcessAccess.install(module, loader, host, log);
        try { BackgroundProviderAccess.install(module, loader, host); }
        catch (ReflectiveOperationException | RuntimeException | LinkageError failure) { host.unavailable("PROVIDER_RECOVERY", failure); }
        BackgroundGpsAccess.install(module, loader, host, log);
    }

    public static BackgroundProtection windowProtection() {
        // Access keys are local to a single system_server. A failed backend may be replaced.
        return new BackgroundProtection() {
            private BackgroundHost owner;
            private BackgroundProtection lease;
            private volatile boolean closed;
            @Override public Eligibility parking(int uid) {
                BackgroundHost host = live;
                return closed || host == null ? Eligibility.UNKNOWN : host.parking(uid);
            }
            @Override public boolean protectsFromCleanup(int uid) {
                BackgroundHost host = live;
                return !closed && host != null && host.protectedUid(uid);
            }
            @Override public synchronized void replace(Set<Integer> uids) {
                if (closed) return;
                BackgroundHost host = live;
                if (owner != host) {
                    if (lease != null) lease.close();
                    owner = host;
                    lease = host == null ? null : host.claims.acquire();
                }
                if (lease != null) lease.replace(uids);
            }
            @Override public synchronized void close() {
                closed = true;
                if (lease != null) lease.close();
                owner = null;
                lease = null;
            }
        };
    }

    private void publishWindows(Set<Integer> next) {
        Set<Integer> previous = visibleWindows;
        if (previous.equals(next)) return;
        visibleWindows = next;
        for (int uid : previous) if (!next.contains(uid)) {
            recordForegroundChange(uid);
        }
        for (int uid : next) if (!previous.contains(uid)) {
            String pkg = state.apps.get(uid);
            if (pkg != null) startup.opened(uid, pkg);
            recordForegroundChange(uid);
        }
    }

    private BackgroundProtection.Eligibility parking(int uid) {
        if (!strictSignalsReady() || !playbackReady || !gpsReady) return BackgroundProtection.Eligibility.UNKNOWN;
        Snapshot snapshot = state;
        return snapshot.apps.containsKey(uid) && !playback.contains(uid) && !gps.contains(uid) && !startupRetains(uid)
                ? BackgroundProtection.Eligibility.ALLOWED : BackgroundProtection.Eligibility.DENIED;
    }

    private boolean protectedUid(int uid) {
        return foreground(uid) || gps.contains(uid) || playback.contains(uid)
                || startupRetains(uid);
    }

    private boolean startupRetains(int uid) {
        return startup.control.protectUid(uid);
    }

    private boolean installConnection(Hooks module, ClassLoader loader) {
        try {
            Class<?> am = target(loader, "am.ActivityManagerService");
            Method ready = method(am, "systemReady", void.class, Runnable.class, type(loader, "com.android.server.utils.TimingsTraceAndSlog"));
            Field ctx = field(am, "mContext", Context.class);
            hook(module, ready, chain -> {
                Object service = chain.getThisObject();
                Context system = (Context) ctx.get(service);
                worker.post(() -> connect(service, system));
                return chain.proceed();
            });
            if (android.os.Build.VERSION.SDK_INT == 37) {
                try { installBootReadiness(module, loader, am, ctx); }
                catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
                    unavailable("CONFIG_BOOT_PHASE", failure);
                }
            }
            return true;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
            unavailable("CONFIG", failure);
            return false;
        }
    }

    private void installBootReadiness(Hooks module, ClassLoader loader, Class<?> am, Field ctx) throws ReflectiveOperationException {
        var lifecycle = target(loader, "am.ActivityManagerService$Lifecycle");
        var phase = method(lifecycle, "onBootPhase", void.class, int.class);
        var owner = field(lifecycle, "mService", am);
        hook(module, phase, chain -> {
            Object result = chain.proceed();
            if ((Integer) chain.getArg(0) == PHASE_THIRD_PARTY_APPS_CAN_START) {
                Object service = owner.get(chain.getThisObject());
                Context system = (Context) ctx.get(service);
                worker.post(() -> {
                    if (context == null) connect(service, system);
                    else {
                        startup.refreshDirectory(-1);
                        if (!configLive) reload();
                    }
                });
            }
            return result;
        });
    }

    private void installUidState(Hooks module, ClassLoader loader) {
        try (var group = module.group()) {
            Class<?> mirror = target(loader, "wm.MirrorActiveUids");
            Method active = method(mirror, "onUidActive", void.class, int.class, int.class);
            Method change = method(mirror, "onUidProcStateChanged", void.class, int.class, int.class);
            Method inactive = method(mirror, "onUidInactive", void.class, int.class);
            Hooks.Hooker observe = chain -> {
                Object result = chain.proceed();
                int uid = (Integer) chain.getArg(0);
                if (Process.isApplicationUid(uid)) {
                    int current = (Integer) chain.getArg(1);
                    Integer previous = uidStates.put(uid, current);
                    if ((previous != null && previous <= 2) != (current <= 2)) recordForegroundChange(uid);
                    if (previous == null) refreshWakeLocks(uid);
                }
                return result;
            };
            hook(group, active, observe);
            hook(group, change, observe);
            hook(group, inactive, chain -> {
                Object result = chain.proceed();
                int uid = (Integer) chain.getArg(0);
                Integer previous = uidStates.remove(uid);
                if (previous != null && previous <= 2) {
                    recordForegroundChange(uid);
                }
                refreshWakeLocks(uid);
                return result;
            });
            group.commit();
            uidStateReady = true;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) { unavailable("UID_STATE", failure); }
    }

    private void installVisibleActivities(Hooks module, ClassLoader loader) {
        try (var group = module.group()) {
            Class<?> tracker = target(loader, "wm.VisibleActivityProcessTracker");
            Class<?> process = target(loader, "wm.WindowProcessController");
            Method visible = method(tracker, "onAnyActivityVisible", void.class, process);
            Method invisible = method(tracker, "onAllActivitiesInvisible", void.class, process);
            Method removed = method(tracker, "removeProcess", target(loader, "wm.VisibleActivityProcessTracker$CpuTimeRecord"), process);
            Field uid = field(process, "mUid", int.class);
            Method pid = method(process, "getPid", int.class);
            hook(group, visible, chain -> {
                Object result = chain.proceed();
                Object windowProcess = chain.getArg(0);
                int owner = uid.getInt(windowProcess);
                var visibleProcess = new VisibleProcess(owner, (Integer) pid.invoke(windowProcess));
                var old = nativeVisible.put(windowProcess, visibleProcess);
                if (old != null) nativeVisiblePids.remove(old.pid, old);
                if (visibleProcess.pid > 1 && visibleProcess.pid != Process.myPid() && owner >= 0) {
                    nativeVisiblePids.put(visibleProcess.pid, visibleProcess);
                }
                if (Process.isApplicationUid(owner) && old == null) {
                    nativeVisibleCount.merge(owner, 1, Integer::sum);
                    var app = startup.control.identity(owner);
                    if (app != null) startup.opened(owner, app.pkg());
                    recordForegroundChange(owner);
                }
                return result;
            });
            Hooks.Hooker clear = chain -> {
                Object result = chain.proceed();
                var previous = nativeVisible.remove(chain.getArg(0));
                if (previous != null) {
                    nativeVisiblePids.remove(previous.pid, previous);
                    nativeVisibleCount.computeIfPresent(previous.uid, (key, count) -> count == 1 ? null : count - 1);
                    recordForegroundChange(previous.uid);
                }
                return result;
            };
            hook(group, invisible, clear);
            hook(group, removed, clear);
            group.commit();
            visibilityReady = true;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) { unavailable("VISIBILITY", failure); }
    }

    private void connect(Object service, Context system) {
        if (context != null) return;
        ContentObserver observer = new ContentObserver(worker) {
            @Override public void onChange(boolean selfChange) { requestReload(); }
        };
        BroadcastReceiver lifecycle = new BroadcastReceiver() {
            @Override public void onReceive(Context context, Intent intent) {
                String action = intent.getAction();
                if (Intent.ACTION_USER_UNLOCKED.equals(action)) {
                    if (intent.getIntExtra(EXTRA_USER_HANDLE, 0) == 0) requestReload();
                    return;
                }
                if (intent.getData() == null) return;
                int uid = intent.getIntExtra(Intent.EXTRA_UID, -1);
                if (uid < 0 || uid >= 100000) return;
                String pkg = intent.getData().getSchemeSpecificPart();
                packageChanged(pkg, uid);
            }
        };
        try {
            config = HostSnapshot.open(system, "background_management", BackgroundStore.PROVIDER_SESSION);
            system.getContentResolver().registerContentObserver(BackgroundStore.URI, false, observer);
            IntentFilter filter = new IntentFilter(Intent.ACTION_PACKAGE_ADDED);
            filter.addAction(Intent.ACTION_PACKAGE_REMOVED);
            filter.addAction(Intent.ACTION_PACKAGE_CHANGED);
            filter.addAction(Intent.ACTION_PACKAGE_REPLACED);
            filter.addDataScheme("package");
            system.registerReceiver(lifecycle, filter, null, worker, Context.RECEIVER_NOT_EXPORTED);
        } catch (RuntimeException failure) {
            try { system.getContentResolver().unregisterContentObserver(observer); } catch (RuntimeException ignored) {}
            try { system.unregisterReceiver(lifecycle); } catch (RuntimeException ignored) {}
            unavailable("CONNECT", failure);
            return;
        }
        try {
            var ready = new IntentFilter(Intent.ACTION_USER_UNLOCKED);
            system.registerReceiver(lifecycle, ready, null, worker, Context.RECEIVER_NOT_EXPORTED);
        } catch (RuntimeException failure) { unavailable("CONFIG_USER_EVENTS", failure); }
        manager = service;
        context = system;
        startup.connect(system, startup.control.capability(Path.STOP_OBSERVATION) == StartupControl.Capability.READY);
        loadInventory();
        // Existing wake-lock settings can use their snapshot. Startup needs live settings after arbitration.
        try {
            Bundle cached = config.cached();
            if (cached != null && moduleInstalled()) publish(cached, false);
        } catch (RuntimeException failure) { unavailable("AUTOSTART_BOOT_CACHE", failure); }
        reload();
        if (freezerAccess != null) freezerAccess.recoverLegacySignals(HostSnapshot.directory(system));
        BackgroundCpuQuotaRecovery.restore(this, system, HostSnapshot.directory(system));
        if (wakeLockAccess != null) wakeLockAccess.connect(system);
        try {
            BackgroundPlaybackAccess.connect(system, this);
        } catch (ReflectiveOperationException | RuntimeException failure) { unavailable("PLAYBACK", failure); }
    }

    void requestReload() {
        worker.removeCallbacks(reload);
        worker.post(reload);
    }

    private void reload() {
        worker.removeCallbacks(reload);
        if (context == null) return;
        try {
            HostSnapshot.Result result = config.read(() -> {
                Bundle value = context.getContentResolver().call(BackgroundStore.URI, "read", null, null);
                if (value != null) watchProvider(value.getBinder(BackgroundStore.PROVIDER_SESSION));
                return value;
            });
            if (result.report()) log.accept("BACKGROUND_CONFIG " + result.summary());
            publish(result.live() || moduleInstalled() ? result.config() : null, result.live());
            requestLaunchFlush();
        } catch (RuntimeException failure) {
            publish(null, false);
            unavailable("CONFIG_READ", failure);
        }
    }

    private void watchProvider(IBinder session) throws RemoteException {
        if (session == null || session == providerSession) return;
        unlinkProvider();
        IBinder.DeathRecipient death = () -> worker.post(() -> {
            if (providerSession != session) return;
            unlinkProvider();
            // Keep the live-session settings already observed. The next publication or config change
            // supplies a new snapshot. Do not start the provider in response to its own death.
        });
        session.linkToDeath(death, 0);
        providerSession = session;
        providerDeath = death;
    }

    private void unlinkProvider() {
        if (providerSession != null) {
            try { providerSession.unlinkToDeath(providerDeath, 0); }
            catch (java.util.NoSuchElementException ignored) { /* Already dead. */ }
            providerSession = null;
            providerDeath = null;
        }
    }

    private boolean moduleInstalled() {
        try {
            context.getPackageManager().getApplicationInfo(ModuleIdentity.CURRENT.packageName(), 0);
            return true;
        } catch (PackageManager.NameNotFoundException removed) { return false; }
    }

    private static final int INSTALLED_FLAGS = PackageManager.MATCH_DIRECT_BOOT_AWARE | PackageManager.MATCH_DIRECT_BOOT_UNAWARE;

    private void loadInventory() {
        Set<Integer> shared = new HashSet<>();
        try {
            installedApps.clear();
            Set<Integer> seen = new HashSet<>();
            for (var info : context.getPackageManager().getInstalledPackages(INSTALLED_FLAGS)) {
                ApplicationInfo app = info.applicationInfo;
                if (app == null) continue;
                if (!seen.add(app.uid)) shared.add(app.uid);
                addInstalled(info);
            }
            shared.forEach(installedApps::remove);
        } catch (RuntimeException failure) {
            installedApps.clear();
            unavailable("STARTUP_PACKAGES", failure);
        }
    }

    private void addInstalled(android.content.pm.PackageInfo info) {
        ApplicationInfo app = info.applicationInfo;
        if (!BackgroundStore.eligible(app)) return;
        installedApps.put(app.uid, app.packageName);
    }

    private void packageChanged(String pkg, int uid) {
        installedApps.remove(uid);
        try {
            var pm = context.getPackageManager();
            String[] owners = pm.getPackagesForUid(uid);
            if (owners != null && owners.length == 1) {
                var found = pm.getPackageInfo(owners[0], INSTALLED_FLAGS);
                if (found.applicationInfo != null && found.applicationInfo.uid == uid) addInstalled(found);
            }
        } catch (PackageManager.NameNotFoundException ignored) { /* Removed during the callback. */ }
        catch (RuntimeException failure) { unavailable("STARTUP_PACKAGE", failure); }
        if (ModuleIdentity.CURRENT.packageName().equals(pkg)) {
            if (!moduleInstalled()) {
                unlinkProvider();
                publish(null, false);
            } else requestReload();
        } else {
            publish(loadedConfig, configLive);
        }
    }

    private void publish(Bundle configuration, boolean live) {
        loadedConfig = configuration;
        configLive = live;
        var wakeLockSettings = BackgroundStore.wakeLockSettings(configuration);
        Map<Integer, WakeLockRule> wakeLocks = new HashMap<>();
        if (wakeLockSettings.enabled()) {
            installedApps.forEach((uid, pkg) -> {
                WakeLockRule rule = wakeLockSettings.rule(pkg);
                if (rule != null) wakeLocks.put(uid, rule);
            });
        }
        Snapshot previous = state;
        state = configuration == null ? EMPTY : new Snapshot(Map.copyOf(installedApps), Map.copyOf(wakeLocks));
        state.apps.forEach((uid, pkg) -> {
            if (!pkg.equals(previous.apps.get(uid)) || !Objects.equals(previous.wakeLocks.get(uid), wakeLocks.get(uid))) {
                recordForegroundChange(uid);
            }
        });
        refreshWakeLocks();
        foregroundChanges.keySet().retainAll(state.apps.keySet());
    }

    boolean settingsUid(int uid) { return startup.settingsUid(uid); }
    boolean recentsCaller(int uid, int pid) { return pid > 1 && pid != Process.myPid() && startup.homeUid(uid); }

    void startupProcessRefresh(Consumer<Set<Integer>> refresh) {
        refreshProcesses = refresh;
    }

    void startupProtectionChanged() { startupProtectionChanged(-1); }

    void startupProtectionChanged(int uid) {
        synchronized (changedStartupUids) {
            if (uid >= 0) changedStartupUids.add(uid);
            if (startupRefreshPending) return;
            startupRefreshPending = true;
        }
        worker.post(refreshStartup);
    }

    private void refreshStartup() {
        Set<Integer> uids;
        synchronized (changedStartupUids) {
            uids = new HashSet<>(changedStartupUids);
            changedStartupUids.clear();
            startupRefreshPending = false;
        }
        var previous = protectedApps;
        var current = startup.control.protectedApps();
        protectedApps = current;
        for (var app : previous) if (!current.contains(app)) uids.add(app.uid());
        for (var app : current) if (!previous.contains(app)) uids.add(app.uid());
        if (uids.isEmpty()) return;
        var changed = Set.copyOf(uids);
        refresh("PROCESS", refreshProcesses, changed);
        refresh("SERVICE_TIMEOUT", refreshServiceTimeouts, changed);
        refresh("NETWORK", refreshNetwork, changed);
        refresh("JOB", refreshJobs, changed);
        refresh("ALARM", refreshAlarms, changed);
        var wake = wakeLockAccess;
        if (wake != null) wake.startupChanged();
    }

    private void refresh(String feature, Consumer<Set<Integer>> port, Set<Integer> uids) {
        try { port.accept(uids); }
        catch (RuntimeException | LinkageError failure) { unavailable("STARTUP_" + feature + "_REFRESH", failure); }
    }

    boolean startupLive() { return startup.control.enabled(); }
    StartupControl.Mode launch(Path path, ApplicationInfo target, String component, String process, StartupControl.Origin origin) {
        return startup.control.launch(path, startup.target(target), component, process, origin);
    }

    boolean protects(int uid, String pkg) {
        return startup.control.protect(startup.control.identity(uid, pkg), null, null);
    }

    boolean protects(int uid) { return startup.control.protectUid(uid); }

    boolean protects(ApplicationInfo info, String component, String process) {
        return startup.control.protect(startup.target(info), component, process);
    }

    boolean startupManaged(ApplicationInfo app) {
        return startup.target(app) != null;
    }

    void playback(Set<Integer> uids) {
        if (playback.equals(uids)) return;
        Set<Integer> previous = playback;
        playback = Set.copyOf(uids);
        workChanged(previous, playback);
        refreshWakeLocks();
    }

    void playbackReady(boolean ready) {
        if (playbackReady == ready) return;
        playbackReady = ready;
        refreshWakeLocks();
    }

    void gpsReady() { gpsReady = true; refreshWakeLocks(); }

    void gps(Set<Integer> uids) {
        if (gps.equals(uids)) return;
        Set<Integer> previous = gps;
        gps = Set.copyOf(uids);
        workChanged(previous, gps);
        refreshWakeLocks();
    }

    private void workChanged(Set<Integer> previous, Set<Integer> current) {
        for (int uid : previous) if (!current.contains(uid)) recordForegroundChange(uid);
        for (int uid : current) if (!previous.contains(uid)) recordForegroundChange(uid);
    }

    private void recordForegroundChange(int uid) {
        if (!state.apps.containsKey(uid)) return;
        foregroundChanges.compute(uid, (key, previous) ->
                Math.max(SystemClock.uptimeMillis(), previous == null ? 1 : previous + 1));
        refreshWakeLocks(uid);
    }

    long foregroundChange(int uid) {
        return foregroundChanges.getOrDefault(uid, 0L);
    }

    boolean strictSignalsReady() { return uidStateReady && visibilityReady; }

    boolean foreground(int uid) {
        return visibleWindows.contains(uid) || nativeVisibleCount.containsKey(uid)
            || uidStates.getOrDefault(uid, Integer.MAX_VALUE) <= 2;
    }

    boolean visibleCaller(int uid, int pid) {
        var process = nativeVisiblePids.get(pid);
        return process != null && process.uid == uid;
    }

    boolean canLimitWakeLock(int uid) {
        return strictSignalsReady() && playbackReady && gpsReady && !foreground(uid)
            && !gps.contains(uid) && !playback.contains(uid);
    }

    boolean wakeLocksConfigured() { return !state.wakeLocks.isEmpty(); }

    Set<Integer> activeUids() { return uidStates.keySet(); }

    WakeLockRule wakeLockRule(int uid, String pkg) {
        Snapshot current = state;
        WakeLockRule rule = current.wakeLocks.get(uid);
        String owner = current.apps.get(uid);
        return rule != null && (pkg == null || pkg.equals(owner))
            && !startup.control.protectUid(uid)
            && uidStates.containsKey(uid) && canLimitWakeLock(uid) ? rule : null;
    }

    private void refreshWakeLocks(int uid) {
        if (state.wakeLocks.containsKey(uid)) refreshWakeLocks();
    }

    private void refreshWakeLocks() {
        BackgroundWakeLockAccess access = wakeLockAccess;
        if (access != null) access.requestRefresh();
    }

    void freezerAccess(BackgroundFreezerAccess access) { freezerAccess = access; }

    Object manager() { return manager; }

    Context context() { return context; } // worker only

    boolean blocksBackgroundStart(Path path, int sourceUid, ApplicationInfo target, String component, String process) {
        if (!strictSignalsReady() || foreground(sourceUid)) return false;
        var origin = sourceUid == target.uid ? StartupControl.Origin.SELF_START : StartupControl.Origin.ASSOCIATED_WAKE;
        return launch(path, target, component, process, origin) == StartupControl.Mode.DENY;
    }

    @FunctionalInterface
    interface StartupInstallation { void install() throws ReflectiveOperationException; }

    void installPath(Path path, String diagnostic, StartupInstallation installation) {
        try {
            installation.install();
            startup.control.capability(path, StartupControl.Capability.READY);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
            startup.control.capability(path, StartupControl.Capability.UNAVAILABLE);
            unavailable(diagnostic, failure);
        }
        launchEvent("PATH " + path + " " + startup.control.capability(path));
    }

    void unavailable(String feature, Throwable failure) {
        log.accept("BACKGROUND_" + feature + "_UNAVAILABLE " + failure.getClass().getSimpleName());
    }


    void freezerEvent(String event) { log.accept("BACKGROUND_FREEZER_" + event); }
    void launchEvent(String event) { log.accept("BACKGROUND_LAUNCH_" + event); }

    void recordLaunch(String route, String result, int source, ApplicationInfo target,
            String component, String process, int pid) {
        recordLaunch(route, result, source, target.packageName, target.uid, component, process, pid);
    }

    void recordLaunch(String route, String result, int source, String target, int uid,
             String component, String process, int pid) {
        int targetUser = StartupUserAccess.userId(uid);
        var user = startup.user(targetUser);
        var owner = startup.configurationOwner(targetUser);
        if (owner == null || user == null) return;
        if (source != Process.SYSTEM_UID && source >= 0 && StartupUserAccess.userId(source) != targetUser
                && !owner.equals(startup.configurationOwner(StartupUserAccess.userId(source)))) source = -1;
        Bundle event = BackgroundLaunchLog.event(route, result, source, target,
            uid, component, process, pid, System.currentTimeMillis());
        synchronized (launchQueue) {
            if (launchQueue.size() == MAX_PENDING_LAUNCHES) launchQueue.removeFirst();
            launchQueue.addLast(new LaunchEvent(owner, user, event));
            requestLaunchFlush();
        }
    }

    void requestLaunchFlush() {
        synchronized (launchQueue) {
            if (context == null || launchQueue.isEmpty() || launchFlushScheduled) return;
            launchFlushScheduled = true;
            worker.post(this::flushLaunches);
        }
    }

    private void flushLaunches() {
        var pending = new HashMap<StartupControl.User, ArrayList<LaunchEvent>>();
        synchronized (launchQueue) {
            while (!launchQueue.isEmpty()) {
                var event = launchQueue.removeFirst();
                if (event.target.equals(startup.user(event.target.id()))
                        && event.owner.equals(startup.configurationOwner(event.target.id()))) {
                    pending.computeIfAbsent(event.owner, ignored -> new ArrayList<>()).add(event);
                }
            }
        }
        var retry = new ArrayList<LaunchEvent>();
        for (var entry : pending.entrySet()) {
            var owner = entry.getKey();
            Context destination = startup.userContext(owner.id());
            if (destination == null || !owner.equals(startup.user(owner.id()))) continue;
            var events = entry.getValue();
            for (int i = 0; i < events.size(); i += BackgroundLaunchLog.MAX_BATCH_EVENTS) {
                int end = Math.min(events.size(), i + BackgroundLaunchLog.MAX_BATCH_EVENTS);
                var batch = new ArrayList<Bundle>(end - i);
                for (int j = i; j < end; j++) batch.add(events.get(j).row);
                if (!BackgroundLaunchLog.report(destination, batch)) {
                    retry.addAll(events.subList(i, events.size()));
                    break;
                }
            }
        }
        synchronized (launchQueue) {
            // Leave newer observations intact when the provider is temporarily unavailable.
            for (int i = retry.size() - 1; i >= 0 && launchQueue.size() < MAX_PENDING_LAUNCHES; i--) {
                launchQueue.addFirst(retry.get(i));
            }
            launchFlushScheduled = false;
            if (retry.isEmpty()) requestLaunchFlush();
        }
    }

    static Class<?> target(ClassLoader loader, String name) throws ClassNotFoundException {
        return type(loader, "com.android.server." + name);
    }

    static Class<?> type(ClassLoader loader, String name) throws ClassNotFoundException {
        return Class.forName(name, false, loader);
    }

    static Method method(Class<?> type, String name, Class<?> result, Class<?>... args) throws NoSuchMethodException {
        Method method = type.getDeclaredMethod(name, args);
        if (method.getReturnType() != result) throw new NoSuchMethodException(type.getName() + "." + name);
        method.setAccessible(true);
        return method;
    }

    static Field field(Class<?> owner, String name, Class<?> type) throws NoSuchFieldException {
        Field field = owner.getDeclaredField(name);
        if (field.getType() != type) throw new NoSuchFieldException(owner.getName() + "." + name);
        field.setAccessible(true);
        return field;
    }

    static Hooks.HookHandle hook(Hooks module, Method method, Hooks.Hooker hooker) {
        return module.hook(method).intercept(hooker);
    }
}
