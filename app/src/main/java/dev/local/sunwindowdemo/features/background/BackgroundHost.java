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
import android.os.SystemClock;
import dev.local.sunwindowdemo.core.HostSnapshot;
import dev.local.sunwindowdemo.core.ModuleIdentity;
import dev.local.sunwindowdemo.features.background.BackgroundStore.WakeLockRule;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

import static dev.local.sunwindowdemo.features.background.BackgroundPolicy.*;
import dev.local.sunwindowdemo.background.runtime.ProtectionPool;
import dev.local.sunwindowdemo.contracts.BackgroundProtection;

/** Owns immutable host snapshots. Package, audio and configuration queries stay off AM/WM locks. */
public final class BackgroundHost {
    private record Snapshot(Settings settings, Map<Integer, String> apps,
                            Map<Integer, WakeLockRule> wakeLocks) {}
    private static final Settings DISABLED = new Settings(false, false, Map.of());
    private static final Snapshot EMPTY = new Snapshot(DISABLED, Map.of(), Map.of());
    private static volatile BackgroundHost live;
    private volatile Snapshot state = EMPTY;
    private volatile Set<Integer> visibleWindows = Set.of();
    private final ProtectionPool claims = new ProtectionPool(this::publishWindows,
            this::parking, this::protectedUid);
    private volatile Set<Integer> playback = Set.of();
    private volatile Set<Integer> gps = Set.of();
    private final Map<Integer, Integer> uidStates = new ConcurrentHashMap<>();
    private final Map<Object, Integer> nativeVisible = new ConcurrentHashMap<>();
    private record WorkChange(long wakeLock, long playbackReview) {}
    private final Map<Integer, WorkChange> foregroundChanges = new ConcurrentHashMap<>();
    private final Map<String, Set<String>> reportedProcesses = new ConcurrentHashMap<>();
    private final Consumer<String> log;
    final Handler worker;
    private volatile Object manager;
    private Method recompute;
    private Context context;
    private HostSnapshot config;
    private volatile boolean configLive;
    private BackgroundFreezerAccess freezerAccess;
    private volatile BackgroundWakeLockAccess wakeLockAccess;
    private volatile BackgroundPlaybackAccess playbackAccess;
    private volatile boolean uidStateReady;
    private volatile boolean visibilityReady;
    private volatile boolean playbackReady;
    private volatile boolean gpsReady;
    private final Runnable recalculate = this::recalculate;
    private final Runnable reload = this::reload;
    private final ArrayDeque<Bundle> launchQueue = new ArrayDeque<>();
    private static final int MAX_PENDING_LAUNCHES = 256;
    private boolean launchFlushScheduled; // guarded by launchQueue
    private int launchFlushFailures; // worker only

    private BackgroundHost(Consumer<String> log) {
        this.log = log;
        HandlerThread thread = new HandlerThread("NativeComplements-Background", android.os.Process.THREAD_PRIORITY_BACKGROUND);
        thread.start();
        try { worker = new Handler(thread.getLooper()); }
        catch (RuntimeException | LinkageError failure) { thread.quit(); throw failure; }
    }

    public static void install(Hooks module, ClassLoader loader, Consumer<String> log) {
        BackgroundHost host = new BackgroundHost(log);
        // Every policy needs the AM context. Do not install observers or publish a host
        // when the only connection point is absent.
        if (!host.installConnection(module, loader)) {
            host.worker.getLooper().quit();
            return;
        }
        live = host;
        host.installUidState(module, loader);
        host.installVisibleActivities(module, loader);
        try { host.wakeLockAccess = BackgroundWakeLockAccess.install(module, loader, host); }
        catch (ReflectiveOperationException | RuntimeException | LinkageError failure) { host.unavailable("WAKE_LOCK", failure); }
        try { BackgroundBootAccess.install(module, loader, host); }
        catch (ReflectiveOperationException | RuntimeException | LinkageError failure) { host.unavailable("AUTOSTART_BOOT", failure); }
        try { BackgroundStartAccess.install(module, loader, host); }
        catch (ReflectiveOperationException | RuntimeException | LinkageError failure) { host.unavailable("AUTOSTART_PROCESS", failure); }
        try { BackgroundBindAccess.install(module, loader, host); }
        catch (ReflectiveOperationException | RuntimeException | LinkageError failure) { host.unavailable("LAUNCH", failure); }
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
        for (int uid : previous) if (!next.contains(uid)) recordForegroundChange(uid);
        for (int uid : next) if (!previous.contains(uid)) recordForegroundChange(uid);
        if (enabled()) protectionChanged();
    }

    private BackgroundProtection.Eligibility parking(int uid) {
        if (!strictSignalsReady() || !playbackReady || !gpsReady) return BackgroundProtection.Eligibility.UNKNOWN;
        Snapshot snapshot = state;
        return snapshot.settings.enabled() && snapshot.apps.containsKey(uid) && !playback.contains(uid) && !gps.contains(uid)
                ? BackgroundProtection.Eligibility.ALLOWED : BackgroundProtection.Eligibility.DENIED;
    }

    private boolean protectedUid(int uid) {
        Snapshot snapshot = state;
        String pkg = snapshot.apps.get(uid);
        return foreground(uid) || gps.contains(uid) || playback.contains(uid)
            || snapshot.settings.enabled() && pkg != null && snapshot.settings.rule(pkg).keepActive();
    }

    private boolean installConnection(Hooks module, ClassLoader loader) {
        try {
            Class<?> am = target(loader, "am.ActivityManagerService");
            Method ready = method(am, "systemReady", void.class, Runnable.class, type(loader, "com.android.server.utils.TimingsTraceAndSlog"));
            Field ctx = field(am, "mContext", Context.class);
            recompute = method(am, "updateOomAdjLocked", void.class, int.class);
            hook(module, ready, chain -> {
                Object service = chain.getThisObject();
                Context system = (Context) ctx.get(service);
                worker.post(() -> connect(service, system));
                return chain.proceed();
            });
            return true;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
            unavailable("CONFIG", failure);
            return false;
        }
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
                if (uid >= 10000 && uid < 100000) {
                    int current = (Integer) chain.getArg(1);
                    Integer previous = uidStates.put(uid, current);
                    if ((previous != null && previous <= 2) != (current <= 2) && recordForegroundChange(uid)) {
                        protectionChanged();
                    }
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
                if (previous != null && previous <= 2 && recordForegroundChange(uid)) protectionChanged();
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
            hook(group, visible, chain -> {
                Object result = chain.proceed();
                Object windowProcess = chain.getArg(0);
                int owner = uid.getInt(windowProcess);
                if (owner >= 10000 && owner < 100000 && nativeVisible.put(windowProcess, owner) == null
                        && recordForegroundChange(owner)) protectionChanged();
                return result;
            });
            Hooks.Hooker clear = chain -> {
                Object result = chain.proceed();
                Integer owner = nativeVisible.remove(chain.getArg(0));
                if (owner != null && recordForegroundChange(owner)) protectionChanged();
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
        try {
            config = HostSnapshot.open(system, "background_management");
            system.getContentResolver().registerContentObserver(BackgroundStore.URI, false, observer);
            IntentFilter filter = new IntentFilter(Intent.ACTION_PACKAGE_ADDED);
            filter.addAction(Intent.ACTION_PACKAGE_REMOVED);
            filter.addAction(Intent.ACTION_PACKAGE_CHANGED);
            filter.addDataScheme("package");
            system.registerReceiver(new BroadcastReceiver() {
                @Override public void onReceive(Context context, Intent intent) { requestReload(); }
            }, filter, null, worker, Context.RECEIVER_NOT_EXPORTED);
        } catch (RuntimeException failure) {
            try { system.getContentResolver().unregisterContentObserver(observer); } catch (RuntimeException ignored) {}
            unavailable("CONNECT", failure);
            worker.postDelayed(() -> connect(service, system), 5000);
            return;
        }
        manager = service;
        context = system;
        // Seed the boot gate off the AM lock before the provider can be reached after reboot.
        try {
            Bundle cached = config.cached();
            if (cached != null && moduleInstalled()) publish(cached);
        } catch (RuntimeException failure) { unavailable("AUTOSTART_BOOT_CACHE", failure); }
        reload();
        if (freezerAccess != null) freezerAccess.recoverLegacySignals(HostSnapshot.directory(system));
        BackgroundCpuQuotaRecovery.restore(this, system, HostSnapshot.directory(system));
        if (wakeLockAccess != null) wakeLockAccess.connect(system);
        try {
            playbackAccess = new BackgroundPlaybackAccess(this);
            playbackAccess.connect(system);
        } catch (ReflectiveOperationException | RuntimeException failure) { unavailable("PLAYBACK", failure); }
    }

    private void requestReload() {
        worker.removeCallbacks(reload);
        worker.post(reload);
    }

    private void reload() {
        worker.removeCallbacks(reload);
        try {
            HostSnapshot.Result result = config.read(() -> {
                Bundle extras = new Bundle();
                return context.getContentResolver().call(BackgroundStore.URI, "read", null, extras);
            });
            if (result.report()) log.accept("BACKGROUND_CONFIG " + result.summary());
            if (!result.live()) configLive = false;
            if (!result.live() && !moduleInstalled()) {
                publish(null);
                return;
            }
            publish(result.config());
            configLive = result.live();
            if (!result.live()) worker.postDelayed(reload, config.retryDelay(3000));
        } catch (RuntimeException failure) {
            configLive = false;
            state = EMPTY;
            refreshWakeLocks();
            foregroundChanges.clear();
            refreshPlayback();
            if (freezerAccess != null) freezerAccess.reconcile();
            recomputeLater();
            unavailable("CONFIG_READ", failure);
            worker.postDelayed(reload, 10000);
        }
    }

    private boolean moduleInstalled() {
        try {
            context.getPackageManager().getApplicationInfo(ModuleIdentity.CURRENT.packageName(), 0);
            return true;
        } catch (PackageManager.NameNotFoundException removed) { return false; }
    }

    private void publish(Bundle configuration) {
        Settings settings = BackgroundStore.settings(configuration);
        var wakeLockSettings = BackgroundStore.wakeLockSettings(configuration);
        Map<Integer, String> apps = new HashMap<>();
        Set<Integer> shared = new HashSet<>();
        if (settings.enabled() || wakeLockSettings.enabled()) {
            int flags = PackageManager.MATCH_DIRECT_BOOT_AWARE | PackageManager.MATCH_DIRECT_BOOT_UNAWARE;
            Set<Integer> seen = new HashSet<>();
            for (ApplicationInfo app : context.getPackageManager().getInstalledApplications(flags)) {
                if (!seen.add(app.uid)) shared.add(app.uid);
                if (!BackgroundStore.eligible(app)) continue;
                apps.put(app.uid, app.packageName);
            }
            shared.forEach(apps::remove);
        }
        boolean wasEnabled = enabled();
        Map<Integer, WakeLockRule> wakeLocks = new HashMap<>();
        if (wakeLockSettings.enabled()) {
            apps.forEach((uid, pkg) -> {
                WakeLockRule rule = wakeLockSettings.rule(pkg);
                if (rule != null) wakeLocks.put(uid, rule);
            });
        }
        Snapshot previous = state;
        state = configuration == null ? EMPTY : new Snapshot(settings, Map.copyOf(apps), Map.copyOf(wakeLocks));
        apps.forEach((uid, pkg) -> {
            if (previous.settings.enabled() != settings.enabled()
                    || !pkg.equals(previous.apps.get(uid))
                    || !previous.settings.rule(pkg).equals(settings.rule(pkg))) recordForegroundChange(uid);
        });
        refreshWakeLocks();
        foregroundChanges.keySet().retainAll(apps.keySet());
        refreshPlayback();
        reportedProcesses.keySet().retainAll(Set.copyOf(apps.values()));
        if (freezerAccess != null && wasEnabled) freezerAccess.reconcile();
        if (wasEnabled || settings.enabled()) protectionChanged();
    }

    void playback(Set<Integer> uids) {
        if (playback.equals(uids)) return;
        Set<Integer> previous = playback;
        playback = Set.copyOf(uids);
        // This is the review's output, not a new observation of playback or foreground state.
        workChanged(previous, playback, false);
        refreshWakeLocks();
        if (enabled()) protectionChanged();
    }

    void playbackReady(boolean ready) {
        if (playbackReady == ready) return;
        playbackReady = ready;
        refreshWakeLocks();
        if (ready) refreshPlayback();
    }

    void gpsReady() { gpsReady = true; refreshWakeLocks(); }

    void gps(Set<Integer> uids) {
        if (gps.equals(uids)) return;
        Set<Integer> previous = gps;
        gps = Set.copyOf(uids);
        workChanged(previous, gps, true);
        refreshWakeLocks();
        if (enabled()) protectionChanged();
    }

    private void workChanged(Set<Integer> previous, Set<Integer> current, boolean reviewPlayback) {
        for (int uid : previous) if (!current.contains(uid)) recordWorkChange(uid, reviewPlayback);
        for (int uid : current) if (!previous.contains(uid)) recordWorkChange(uid, reviewPlayback);
    }

    boolean canReviewPlayback(int uid) {
        Snapshot current = state;
        String pkg = current.apps.get(uid);
        if (pkg == null || !playbackReady || !strictSignalsReady() || foreground(uid)) return false;
        return reviewPlayback(current.settings, pkg, current.wakeLocks.containsKey(uid));
    }

    private boolean recordForegroundChange(int uid) { return recordWorkChange(uid, true); }

    private boolean recordWorkChange(int uid, boolean reviewPlayback) {
        if (!state.apps.containsKey(uid)) return false;
        foregroundChanges.compute(uid, (key, previous) -> {
            long next = Math.max(SystemClock.uptimeMillis(), previous == null ? 1 : previous.wakeLock + 1);
            long review = previous == null ? 0 : previous.playbackReview;
            return new WorkChange(next, reviewPlayback ? next : review);
        });
        refreshWakeLocks(uid);
        if (reviewPlayback) refreshPlayback();
        return true;
    }

    private void refreshPlayback() {
        BackgroundPlaybackAccess access = playbackAccess;
        if (access != null) access.refreshLater();
    }

    long foregroundChange(int uid) {
        WorkChange change = foregroundChanges.get(uid);
        return change == null ? 0 : change.wakeLock;
    }

    long playbackReviewChange(int uid) {
        WorkChange change = foregroundChanges.get(uid);
        return change == null ? 0 : change.playbackReview;
    }

    boolean strictSignalsReady() { return uidStateReady && visibilityReady; }

    boolean foreground(int uid) {
        return visibleWindows.contains(uid) || nativeVisible.containsValue(uid)
            || uidStates.getOrDefault(uid, Integer.MAX_VALUE) <= 2;
    }

    boolean visibleWindow(int uid) { return visibleWindows.contains(uid); }

    boolean working(int uid, AppRule rule) {
        return gps.contains(uid) || (rule.playbackProtected() && playback.contains(uid));
    }

    boolean canLimitWakeLock(int uid) {
        return strictSignalsReady() && playbackReady && gpsReady && !foreground(uid)
            && !gps.contains(uid) && !playback.contains(uid);
    }

    boolean enabled() { return state.settings.enabled(); }

    boolean wakeLocksConfigured() { return !state.wakeLocks.isEmpty(); }

    Set<Integer> activeUids() { return uidStates.keySet(); }

    WakeLockRule wakeLockRule(int uid, String pkg) {
        Snapshot current = state;
        WakeLockRule rule = current.wakeLocks.get(uid);
        return rule != null && (pkg == null || pkg.equals(current.apps.get(uid)))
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

    AppRule rule(ApplicationInfo info) {
        Snapshot current = state;
        return managed(current, info) ? current.settings.rule(info.packageName) : null;
    }

    boolean bootPolicyConfigured() { return state != EMPTY; }

    boolean coldPolicyReady() { return configLive && enabled(); }

    private final BackgroundAccountPolicy accountPolicy = new BackgroundAccountPolicy();

    String accountDecision(int sourceUid, ApplicationInfo target, String route, boolean expectsUi) {
        Snapshot current = state;
        String source = current.apps.get(sourceUid);
        if (expectsUi) return "ALLOWED_ACCOUNT_UI";
        if (!configLive || !current.settings.managesAutostart() || !strictSignalsReady()
                || !playbackReady || !gpsReady || source == null || !managed(current, target)) return "ALLOWED_NATIVE";
        AppRule targetRule = current.settings.rule(target.packageName), sourceRule = current.settings.rule(source);
        if (targetRule.autostart() || exemptAssociation(sourceRule, targetRule)
                || foreground(target.uid) || working(target.uid, targetRule)
                || working(sourceUid, sourceRule)) return "ALLOWED_NATIVE";
        long now = SystemClock.uptimeMillis(), targetChanged = foregroundChange(target.uid);
        return accountPolicy.decide(sourceUid, target.uid, route, foreground(sourceUid),
            foregroundChange(sourceUid), targetChanged, now).name();
    }

    boolean systemAutostartReady() { return configLive && state.settings.managesAutostart(); }

    boolean protectsColdTarget(int uid) { return !strictSignalsReady() || foreground(uid); }

    AppRule bootAutostartRule(ApplicationInfo info) {
        Snapshot current = state;
        return current.settings.managesAutostart() && managed(current, info) ? current.settings.rule(info.packageName) : null;
    }

    private boolean backgroundAssociation(Snapshot current, ApplicationInfo source, ApplicationInfo target) {
        // Keep recently visible callers and observed active work native, even if an OOM update says cached.
        if (!configLive || !strictSignalsReady() || !managed(current, source) || !managed(current, target)
                || source.uid == target.uid || foreground(source.uid) || foreground(target.uid)
                || playback.contains(source.uid) || gps.contains(source.uid)
                || playback.contains(target.uid) || gps.contains(target.uid)) return false;
        AppRule sourceRule = current.settings.rule(source.packageName), targetRule = current.settings.rule(target.packageName);
        if (exemptAssociation(sourceRule, targetRule)) return false;
        long changed = foregroundChange(source.uid);
        return changed == 0 || !recent(changed, SystemClock.uptimeMillis());
    }

    boolean blocksColdStart(ApplicationInfo source, ApplicationInfo target) {
        return playbackReady && gpsReady && backgroundAssociation(state, source, target);
    }

    void observeProcess(String pkg, String process) {
        Set<String> names = reportedProcesses.computeIfAbsent(pkg, key -> ConcurrentHashMap.newKeySet());
        if (names.size() >= BackgroundStore.MAX_OBSERVED_PROCESSES || !names.add(process)) return;
        worker.post(() -> {
            Bundle report = new Bundle();
            report.putString("name", process);
            try { context.getContentResolver().call(BackgroundStore.URI, "process", pkg, report); }
            catch (RuntimeException failure) { names.remove(process); }
        });
    }

    private static boolean managed(Snapshot snapshot, ApplicationInfo info) {
        return snapshot.settings.enabled() && BackgroundStore.eligible(info) && info.packageName.equals(snapshot.apps.get(info.uid));
    }

    void recomputeLater() {
        // Repeated lifecycle callbacks must not postpone recovery indefinitely.
        if (!worker.hasCallbacks(recalculate)) worker.postDelayed(recalculate, 350);
    }

    private void protectionChanged() {
        worker.removeCallbacks(recalculate);
        worker.postAtFrontOfQueue(recalculate);
    }

    private void recalculate() {
        if (manager == null) return;
        try {
            if (freezerAccess != null) freezerAccess.reconcile();
            synchronized (manager) { recompute.invoke(manager, 0); }
        } catch (ReflectiveOperationException | RuntimeException failure) { unavailable("RECALCULATE", failure); }
    }

    void unavailable(String feature, Throwable failure) {
        log.accept("BACKGROUND_" + feature + "_UNAVAILABLE " + failure.getClass().getSimpleName());
    }


    void freezerEvent(String event) { log.accept("BACKGROUND_FREEZER_" + event); }
    void launchEvent(String event) { log.accept("BACKGROUND_LAUNCH_" + event); }

    void recordLaunch(String route, String result, int source, ApplicationInfo target,
            String component, String process, int pid) {
        Bundle event = BackgroundLaunchLog.event(route, result, source, target.packageName,
            target.uid, component, process, pid, System.currentTimeMillis());
        synchronized (launchQueue) {
            if (launchQueue.size() == MAX_PENDING_LAUNCHES) launchQueue.removeFirst();
            launchQueue.addLast(event);
            if (!launchFlushScheduled) {
                launchFlushScheduled = true;
                worker.postDelayed(this::flushLaunches, 1000);
            }
        }
    }

    private void flushLaunches() {
        var batch = new ArrayList<Bundle>(BackgroundLaunchLog.MAX_BATCH_EVENTS);
        synchronized (launchQueue) {
            while (!launchQueue.isEmpty() && batch.size() < BackgroundLaunchLog.MAX_BATCH_EVENTS) {
                batch.add(launchQueue.removeFirst());
            }
        }
        boolean saved = batch.isEmpty() || context != null && BackgroundLaunchLog.report(context, batch);
        launchFlushFailures = saved ? 0 : launchFlushFailures + 1;
        synchronized (launchQueue) {
            // Leave newer observations intact when the provider is temporarily unavailable.
            if (!saved) for (int i = batch.size() - 1; i >= 0 && launchQueue.size() < MAX_PENDING_LAUNCHES; i--) {
                launchQueue.addFirst(batch.get(i));
            }
            launchFlushScheduled = !launchQueue.isEmpty() && launchFlushFailures < 6;
            if (launchFlushScheduled) worker.postDelayed(this::flushLaunches, saved ? 0 : 5000);
            else launchFlushFailures = 0;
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
