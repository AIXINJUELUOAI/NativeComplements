package dev.local.sunwindowdemo.features.background;

import android.app.ApplicationExitInfo;
import android.content.pm.ApplicationInfo;
import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.function.Consumer;

import static dev.local.sunwindowdemo.features.background.BackgroundHost.*;
import static dev.local.sunwindowdemo.features.background.BackgroundPolicy.*;

/** Android 17's process-state controller. Keep Android's Binder/freezer transactions and scheduling. */
final class BackgroundProcessAccess {
    private static final int CACHED_MIN_ADJ = 900;
    private static final int CACHED_MAX_ADJ = 999;
    private static final int MAX_ORDINARY_CACHE_EXEMPTIONS = 6;
    private static final int RETAINED_ADJ = 850;
    private static final int SERVICE_STATE = 10;
    private static final int LAST_ACTIVITY_STATE = 15;
    private static final int LAST_CACHED_STATE = 19;
    static final long FREEZE_DELAY_MS = 5000;

    private record Decision(Action action, boolean message, boolean runningWork, Mode mode,
                            boolean keepActive, boolean inheritsSmart) {
        boolean keepRunnable() { return runningWork || action == Action.ALLOW; }
    }

    private record ProcessStart(int pid, long sequence) {}
    private record CacheStateAccess(Method getState, Method setState) {}
    private record IdleAccess(Field procLock, Field allowlist) {
        boolean exempt(Object am, int uid) throws IllegalAccessException {
            // This is the permanent list; broadcast/FGS temporary grants are not freezer exemptions.
            if (am == null || !Thread.holdsLock(procLock.get(am))) return false;
            int[] appIds = (int[]) allowlist.get(am);
            // Managed apps are owner-user only, so their UID is also their app ID.
            return appIds != null && java.util.Arrays.binarySearch(appIds, uid) >= 0;
        }
    }
    private record WorkAccess(Method direct, Method implicit) {
        boolean working(Object process) throws ReflectiveOperationException {
            return (Integer) direct.invoke(process) != 0 || (Integer) implicit.invoke(process) != 0;
        }
    }
    private final BackgroundHost host;
    private final Class<?> process;
    private final Field appInfo;
    private final Field realUid;
    private final Field name;
    private final Method getAdj;
    private final Method setAdj;
    private final Method getPid;
    private final Method getStartSequence;
    private final Method getThread;
    private final Method kill;
    private final CacheStateAccess cacheState;
    private final WorkAccess nativeWork;
    private volatile IdleAccess idleAccess;
    private volatile BackgroundIdleFreezeAccess idleFreeze;
    // Held under the process lock. The record key distinguishes PID reuse.
    private final Map<Object, ProcessStart> cacheExemptions = new WeakHashMap<>();
    private BackgroundProcessAccess(ClassLoader loader, BackgroundHost host) throws ReflectiveOperationException {
        this.host = host;
        process = target(loader, "am.ProcessRecord");
        Class<?> record = target(loader, "am.psc.ProcessRecordInternal");
        if (!record.isAssignableFrom(process)) throw new NoSuchMethodException("process state controller");
        appInfo = field(process, "info", ApplicationInfo.class);
        realUid = field(record, "uid", int.class);
        name = field(record, "processName", String.class);
        getAdj = method(record, "getCurAdj", int.class);
        setAdj = method(record, "setCurAdj", void.class, int.class);
        getPid = method(process, "getPid", int.class);
        getStartSequence = method(process, "getStartSeq", long.class);
        getThread = method(process, "getThread", type(loader, "android.app.IApplicationThread"));
        kill = method(process, "killLocked", void.class, String.class, String.class, int.class, int.class,
            type(loader, "android.app.ApplicationExitInfo$AnrInfo"), boolean.class, boolean.class);
        CacheStateAccess retention = null;
        try {
            retention = new CacheStateAccess(method(record, "getCurProcState", int.class),
                method(record, "setCurProcState", void.class, int.class));
        } catch (ReflectiveOperationException | RuntimeException failure) { host.unavailable("CACHE_STATE", failure); }
        cacheState = retention;
        WorkAccess work = null;
        try {
            work = new WorkAccess(method(record, "getCurCpuTimeReasons", int.class),
                method(record, "getCurImplicitCpuTimeReasons", int.class));
        } catch (ReflectiveOperationException | RuntimeException failure) { host.unavailable("NATIVE_WORK", failure); }
        nativeWork = work;
    }

    static void install(XposedModule module, ClassLoader loader, BackgroundHost host, Consumer<String> log) {
        try {
            BackgroundProcessAccess access = new BackgroundProcessAccess(loader, host);
            Class<?> adjuster = target(loader, "am.psc.OomAdjuster");
            Class<?> record = target(loader, "am.psc.ProcessRecordInternal");
            Method apply = method(adjuster, "applyOomAdjLSP", void.class, record, boolean.class);
            Method canFreeze = method(adjuster, "getFreezePolicy", boolean.class, record);
            var oom = hook(module, apply, chain -> {
                Object app = chain.getArg(0);
                if (host.enabled()) access.apply(app);
                return chain.proceed();
            });
            try {
                hook(module, canFreeze, chain -> {
                    if (host.enabled()) {
                        Decision decision = access.decision(chain.getArg(0));
                        if (decision != null && decision.keepRunnable()) return false;
                    }
                    return chain.proceed();
                });
            } catch (RuntimeException failure) { oom.unhook(); throw failure; }
            log.accept("BACKGROUND_PROCESS_READY");
            try { access.installIdleAllowlist(module, loader); }
            catch (ReflectiveOperationException | RuntimeException failure) { host.unavailable("SMART_IDLE_ALLOWLIST", failure); }
            try { access.installFreezeDelay(module, loader); log.accept("BACKGROUND_FREEZE_DELAY_READY"); }
            catch (ReflectiveOperationException | RuntimeException failure) { host.unavailable("FREEZE_DELAY", failure); }
            try {
                host.freezerAccess(BackgroundFreezerAccess.install(module, loader, host,
                    access::shouldUseV2, access::blockFreeze));
                if (access.idleAccess != null && access.nativeWork != null) {
                    try {
                        access.installIdleFreeze(module, loader, record);
                        log.accept("BACKGROUND_SMART_IDLE_READY");
                    } catch (ReflectiveOperationException | RuntimeException failure) { host.unavailable("SMART_IDLE", failure); }
                }
            } catch (ReflectiveOperationException | RuntimeException failure) { host.unavailable("FREEZER_METHODS", failure); }
            try {
                hook(module, access.kill, chain -> {
                    if (host.enabled() && (Integer) chain.getArg(2) == ApplicationExitInfo.REASON_OTHER
                            && ("too many cached".equals(chain.getArg(1)) && (Integer) chain.getArg(3) == 2
                                || "too many empty".equals(chain.getArg(1)) && (Integer) chain.getArg(3) == 3)
                            && access.keepForOrdinaryCacheLimit(chain.getThisObject())) return null;
                    return chain.proceed();
                });
                log.accept("BACKGROUND_CACHE_LIMIT_READY");
            } catch (RuntimeException failure) { host.unavailable("CACHE_LIMIT", failure); }
        } catch (ReflectiveOperationException | RuntimeException failure) { host.unavailable("PROCESS", failure); }
    }

    private void installIdleAllowlist(XposedModule module, ClassLoader loader) throws ReflectiveOperationException {
        Class<?> am = target(loader, "am.ActivityManagerService");
        var access = new IdleAccess(field(am, "mProcLock", target(loader, "am.ActivityManagerGlobalLock")),
            field(am, "mDeviceIdleAllowlist", int[].class));
        Method update = method(target(loader, "am.ActivityManagerService$LocalService"), "setDeviceIdleAllowlist",
            void.class, int[].class, int[].class);
        hook(module, update, chain -> {
            Object result = chain.proceed();
            if (host.enabled()) host.recomputeLater();
            return result;
        });
        idleAccess = access;
    }

    private void installIdleFreeze(XposedModule module, ClassLoader loader, Class<?> record) throws ReflectiveOperationException {
        Class<?> callback = target(loader, "am.ActivityManagerService$OomAdjusterCallback");
        Method policy = method(callback, "onProcessFreezabilityChanged", void.class,
            record, boolean.class, int.class, boolean.class, int.class, int.class);
        var handle = hook(module, policy, chain -> {
            BackgroundIdleFreezeAccess access = idleFreeze;
            Object app = chain.getArg(0);
            if (!(Boolean) chain.getArg(1) && access != null && access.holdsLock() && allowsIdleFreeze(access, app)) {
                access.remember(app);
                // Only the scheduling boolean changes. Preserve OOM, work capabilities and the native transaction.
                return chain.proceed(new Object[]{app, true, chain.getArg(2), chain.getArg(3), chain.getArg(4), chain.getArg(5)});
            }
            return chain.proceed();
        });
        try { idleFreeze = new BackgroundIdleFreezeAccess(module, loader, host); }
        catch (ReflectiveOperationException | RuntimeException failure) { handle.unhook(); throw failure; }
    }

    private boolean allowsIdleFreeze(BackgroundIdleFreezeAccess access, Object record) throws ReflectiveOperationException {
        if (!process.isInstance(record)) return false;
        ApplicationInfo info = (ApplicationInfo) appInfo.get(record);
        if (info == null || info.uid != realUid.getInt(record)) return false;
        AppRule rule = host.rule(info);
        String processName = (String) name.get(record);
        return rule != null && processName != null && inheritsSmart(rule, processName)
            && action(rule, info.packageName, processName, info.processName != null ? info.processName : info.packageName,
                idleAccess.exempt(host.manager(), info.uid)) == Action.FREEZE
            && access.allows(record, info.uid);
    }

    private void installFreezeDelay(XposedModule module, ClassLoader loader) throws ReflectiveOperationException {
        Class<?> freezer = target(loader, "am.CachedAppOptimizer");
        Method normalFreeze = method(freezer, "freezeAppAsyncLSP", void.class, process);
        Method earliest = method(freezer, "updateEarliestFreezableTime", long.class, process, long.class);
        ThreadLocal<Object> scheduled = new ThreadLocal<>();
        var request = hook(module, normalFreeze, chain -> {
            if (!host.enabled() || !host.strictSignalsReady() || nativeWork == null) return chain.proceed();
            Object app = chain.getArg(0);
            Decision rule = decision(app);
            // Apply the Flyme baseline wait only after Android (or the narrow UID-idle extension)
            // has queued an eligible process. The native earliest time still protects temporary thaws.
            if (rule == null || rule.mode == Mode.ALLOW || rule.action != Action.FREEZE
                    || rule.runningWork && !accessIdleFreeze(app)) return chain.proceed();
            Object previous = scheduled.get();
            scheduled.set(app);
            try { return chain.proceed(); }
            finally { if (previous == null) scheduled.remove(); else scheduled.set(previous); }
        });
        try {
            hook(module, earliest, chain -> {
                Object app = chain.getArg(0);
                // Native earliest-freezable time still preserves any existing Binder grace period.
                if (host.enabled() && scheduled.get() == app && (Long) chain.getArg(1) > FREEZE_DELAY_MS) {
                    return chain.proceed(new Object[]{app, FREEZE_DELAY_MS});
                }
                return chain.proceed();
            });
        } catch (RuntimeException failure) { request.unhook(); throw failure; }
    }

    private boolean accessIdleFreeze(Object app) throws ReflectiveOperationException {
        BackgroundIdleFreezeAccess access = idleFreeze;
        return access != null && access.holdsLock() && access.wasExtended(app) && allowsIdleFreeze(access, app);
    }

    private Decision decision(Object record) throws ReflectiveOperationException {
        if (!process.isInstance(record)) return null;
        ApplicationInfo app = (ApplicationInfo) appInfo.get(record);
        if (app == null || realUid.getInt(record) != app.uid) return null;
        AppRule rule = host.rule(app);
        if (rule == null) return null;
        boolean work = host.working(app.uid, rule) || (nativeWork != null && nativeWork.working(record));
        String processName = (String) name.get(record);
        if (processName == null) return null;
        String main = app.processName != null ? app.processName : app.packageName;
        IdleAccess idle = idleAccess;
        boolean idleExempt = rule.mode() == Mode.SMART && idle != null && idle.exempt(host.manager(), app.uid);
        Action action = action(rule, app.packageName, processName, main, idleExempt);
        if (action == null && !work && !host.visibleWindow(app.uid)) return null;
        boolean inheritsSmart = inheritsSmart(rule, processName);
        if (host.foreground(app.uid)) return new Decision(Action.ALLOW, false, true, rule.mode(), false, inheritsSmart);
        if (action == null && !work) return null;
        boolean message = rule.mode() == Mode.SMART && action == Action.ALLOW
            && messageProcess(app.packageName, processName, main);
        return new Decision(action, message, work, rule.mode(), keepRunning(rule, app.packageName, processName, main), inheritsSmart);
    }

    private boolean shouldUseV2(Object record) throws ReflectiveOperationException {
        Decision current = decision(record);
        return current != null && !current.inheritsSmart && current.action == Action.FREEZE && !current.runningWork;
    }

    private boolean blockFreeze(Object app) throws ReflectiveOperationException {
        BackgroundIdleFreezeAccess access = idleFreeze;
        if (access != null && access.holdsLock() && access.wasExtended(app) && access.hasNativeCpuProtection(app)) {
            // Includes native temporary requeues and config changes after enqueue.
            return !allowsIdleFreeze(access, app);
        }
        Decision current = decision(app);
        // A known protection must not be discarded just because another observer could not start.
        return current != null && (current.mode == Mode.SMART || host.strictSignalsReady()) && current.keepRunnable();
    }

    private void apply(Object record) throws ReflectiveOperationException {
        if (process.isInstance(record)) {
            ApplicationInfo info = (ApplicationInfo) appInfo.get(record);
            String processName = (String) name.get(record);
            if (info != null && processName != null && info.uid == realUid.getInt(record)) {
                AppRule rule = host.rule(info);
                if (rule != null) {
                    host.observeProcess(info.packageName, processName);
                    int nativeAdj = (Integer) getAdj.invoke(record);
                    int protectedAdj = backgroundAdj(rule, processName,
                        info.processName != null ? info.processName : info.packageName, nativeAdj);
                    if (protectedAdj != nativeAdj && getThread.invoke(record) != null) setAdj.invoke(record, protectedAdj);
                }
            }
        }
        Decision decision = decision(record);
        if (decision == null) return;
        int adj = (Integer) getAdj.invoke(record);
        if (adj < 0 || adj > CACHED_MAX_ADJ) return;
        if (decision.keepActive && cacheState != null && getThread.invoke(record) != null) {
            int current = (Integer) cacheState.getState.invoke(record);
            if (current >= LAST_ACTIVITY_STATE && current <= LAST_CACHED_STATE) {
                cacheState.setState.invoke(record, SERVICE_STATE);
            }
            if (adj >= CACHED_MIN_ADJ) setAdj.invoke(record, RETAINED_ADJ);
        }
        if (adj < CACHED_MIN_ADJ) return;
        if (decision.message) setAdj.invoke(record, RETAINED_ADJ);
    }

    private boolean keepForOrdinaryCacheLimit(Object app) throws ReflectiveOperationException {
        Decision decision = decision(app);
        if (decision == null || (!decision.message && !decision.keepActive)) return false;
        ProcessStart start = processStart(app);
        if (start.pid() <= 0 || start.sequence() <= 0) return false;
        cacheExemptions.entrySet().removeIf(entry -> !isCurrentMessageProcess(entry.getKey(), entry.getValue()));
        if (cacheExemptions.containsKey(app)) return true;
        if (cacheExemptions.size() >= MAX_ORDINARY_CACHE_EXEMPTIONS) return false;
        cacheExemptions.put(app, start);
        return true;
    }

    private boolean isCurrentMessageProcess(Object app, ProcessStart start) {
        try {
            Decision decision = decision(app);
            return decision != null && (decision.message || decision.keepActive) && processStart(app).equals(start)
                && getThread.invoke(app) != null;
        } catch (ReflectiveOperationException failure) { return false; }
    }

    private ProcessStart processStart(Object app) throws ReflectiveOperationException {
        return new ProcessStart((Integer) getPid.invoke(app), (Long) getStartSequence.invoke(app));
    }
}
