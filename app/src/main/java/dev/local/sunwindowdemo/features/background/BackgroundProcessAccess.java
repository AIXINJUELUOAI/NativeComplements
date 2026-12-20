package dev.local.sunwindowdemo.features.background;

import dev.local.sunwindowdemo.hook.bridge.Hooks;
import android.app.ApplicationExitInfo;
import android.content.pm.ApplicationInfo;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Set;
import java.util.function.Consumer;

import static dev.local.sunwindowdemo.features.background.BackgroundHost.*;

/** Android 17's process-state controller. Keep Android's Binder/freezer transactions and scheduling. */
final class BackgroundProcessAccess {
    private static final int CACHED_MAX_ADJ = 999;
    private static final int RETAINED_ADJ = 850;
    // ApplicationExitInfo compile-time values used by OomAdjuster, ProcessList and recents cleanup.
    private static final int TOO_MANY_CACHED = 2, TOO_MANY_EMPTY = 3, TRIM_EMPTY = 4;
    private static final int EXCESSIVE_CPU = 7, CACHED_IDLE_FORCED_APP_STANDBY = 18, REMOVE_TASK = 22;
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
    private final Method isKilled;
    private final Method isRemoved;
    private final Field waitingToKill, processList, globalLock, procLock;
    private final Method uidRecord, forEachProcess, updateOom;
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
        isKilled = method(record, "isKilledByAm", boolean.class);
        isRemoved = method(process, "isRemoved", boolean.class);
        waitingToKill = field(record, "mWaitingToKill", String.class);
        var am = target(loader, "am.ActivityManagerService");
        var list = target(loader, "am.ProcessList");
        var lock = target(loader, "am.ActivityManagerGlobalLock");
        var uid = target(loader, "am.UidRecord");
        processList = field(am, "mProcessList", list);
        globalLock = field(am, "mGlobalLock", lock);
        procLock = field(am, "mProcLock", lock);
        uidRecord = method(list, "getUidRecordLOSP", uid, int.class);
        forEachProcess = method(uid, "forEachProcess", void.class, Consumer.class);
        updateOom = method(am, "updateOomAdjLocked", boolean.class, process, int.class);
    }

    static void install(Hooks module, ClassLoader loader, BackgroundHost host, Consumer<String> log) {
        BackgroundProcessAccess access;
        try {
            access = new BackgroundProcessAccess(loader, host);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
            host.unavailable("PROCESS_IDENTITY", failure);
            return;
        }
        host.startupProcessRefresh(access::refresh);
        try {
            Class<?> adjuster = target(loader, "am.psc.OomAdjuster");
            Class<?> record = target(loader, "am.psc.ProcessRecordInternal");
            Method apply = method(adjuster, "applyOomAdjLSP", void.class, record, boolean.class);
            Method standbyKill = method(target(loader, "am.ProcessList"), "killAppIfBgRestrictedAndCachedIdleLocked",
                    long.class, record, long.class);
            var applyResults = method(adjuster, "applyResultsLSP", boolean.class, record, boolean.class, long.class,
                    long.class, int.class, boolean.class);
            if (!module.deoptimize(applyResults)) throw new IllegalStateException("process reclaim dispatch");
            try (var group = module.group()) {
                hook(group, apply, chain -> {
                    Object app = chain.getArg(0);
                    if (host.startupLive()) access.apply(app);
                    return chain.proceed();
                });
                hook(group, standbyKill, chain ->
                        StartupExecution.protect(access.keepRunnable(chain.getArg(0)), chain::proceed, 0L));
                hook(group, access.kill, chain -> {
                    boolean protect = backgroundReclaim((Integer) chain.getArg(2), (Integer) chain.getArg(3))
                            && access.keepRunnable(chain.getThisObject());
                    return StartupExecution.protect(protect, chain::proceed, null);
                });
                group.commit();
            }
            log.accept("BACKGROUND_PROCESS_READY");
        } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) { host.unavailable("PROCESS", failure); }
        try {
            var am = target(loader, "am.ActivityManagerService");
            var cpu = method(am, "checkExcessivePowerUsageLPr", boolean.class, long.class, boolean.class, long.class,
                    String.class, String.class, int.class, access.process);
            var applyTime = method(am, "updateAppProcessCpuTimeLPr", void.class, long.class, boolean.class, long.class,
                    int.class, access.process);
            if (!module.deoptimize(applyTime)) throw new IllegalStateException("background CPU dispatch");
            hook(module, cpu, chain -> StartupExecution.protect(access.keepRunnable(chain.getArg(6)), chain::proceed, false));
        } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) { host.unavailable("STARTUP_CPU_RECLAIM", failure); }
        try { access.installPhantomTrim(module, loader); }
        catch (ReflectiveOperationException | RuntimeException | LinkageError failure) { host.unavailable("STARTUP_CHILD_RECLAIM", failure); }
        try { host.freezerAccess(BackgroundFreezerAccess.install(module, loader, host, access::keepRunnable)); }
        catch (ReflectiveOperationException | RuntimeException | LinkageError failure) { host.unavailable("STARTUP_FREEZER", failure); }
    }

    private void installPhantomTrim(Hooks module, ClassLoader loader) throws ReflectiveOperationException {
        var list = target(loader, "am.PhantomProcessList");
        var phantom = target(loader, "am.PhantomProcessRecord");
        var pidMap = target(loader, "am.ActivityManagerService$PidMap");
        var owner = field(list, "mService", globalLock.getDeclaringClass());
        var pids = field(globalLock.getDeclaringClass(), "mPidsSelfLocked", pidMap);
        var entry = method(pidMap, "get", process, int.class);
        var children = field(list, "mAppPhantomProcessMap", android.util.SparseArray.class);
        var childPid = field(phantom, "mPid", int.class);
        var parentPid = field(phantom, "mPpid", int.class);
        var childUid = field(phantom, "mUid", int.class);
        var trim = method(list, "trimPhantomProcessesIfNecessary", void.class);
        var killChild = method(phantom, "killLocked", void.class, String.class, boolean.class);
        var killGroup = method(list, "killPhantomProcessGroupLocked", void.class, process, phantom, int.class,
                int.class, String.class);
        var trimming = new ThreadLocal<Object>();
        if (!module.deoptimize(trim)) throw new IllegalStateException("phantom process trim");
        try (var group = module.group()) {
            hook(group, trim, chain -> {
                Object previous = trimming.get();
                trimming.set(chain.getThisObject());
                try { return chain.proceed(); }
                finally { if (previous == null) trimming.remove(); else trimming.set(previous); }
            });
            hook(group, killChild, chain -> {
                Object sweep = trimming.get(), app = null;
                if (sweep != null && "Trimming phantom processes".equals(chain.getArg(0)) && host.startupLive()) {
                    Object child = chain.getThisObject();
                    int pid = parentPid.getInt(child);
                    // The native trim owns the phantom record lock throughout iteration.
                    Object family = ((android.util.SparseArray<?>) children.get(sweep)).get(pid);
                    if (family instanceof android.util.SparseArray<?> groupOfChildren
                            && groupOfChildren.get(childPid.getInt(child)) == child) {
                        Object pidIndex = pids.get(owner.get(sweep));
                        synchronized (pidIndex) {
                            Object parent = entry.invoke(pidIndex, pid);
                            if (parent != null && childUid.getInt(child) == realUid.getInt(parent)) app = parent;
                        }
                    }
                }
                return StartupExecution.protect(keepRunnable(app), chain::proceed, null);
            });
            hook(group, killGroup, chain -> {
                boolean cpuLimit = (Integer) chain.getArg(2) == ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE
                        && (Integer) chain.getArg(3) == EXCESSIVE_CPU;
                return StartupExecution.protect(cpuLimit && keepRunnable(chain.getArg(0)), chain::proceed, null);
            });
            group.commit();
        }
    }

    private boolean keepRunnable(Object record) throws ReflectiveOperationException {
        if (!host.startupLive() || !process.isInstance(record)) return false;
        ApplicationInfo app = (ApplicationInfo) appInfo.get(record);
        return app != null && realUid.getInt(record) == app.uid && (Integer) getPid.invoke(record) > 1
                && (Long) getStartSequence.invoke(record) > 0 && getThread.invoke(record) != null
                && !(Boolean) isKilled.invoke(record) && !(Boolean) isRemoved.invoke(record)
                && host.protects(app, null, (String) name.get(record));
    }

    private void apply(Object record) throws ReflectiveOperationException {
        if (!keepRunnable(record)) return;
        if ("remove task".equals(waitingToKill.get(record))) waitingToKill.set(record, null);
        int adj = (Integer) getAdj.invoke(record);
        if (adj > RETAINED_ADJ && adj <= CACHED_MAX_ADJ) setAdj.invoke(record, RETAINED_ADJ);
    }

    private void refresh(Set<Integer> uids) {
        Object am = host.manager();
        if (am == null) return;
        try {
            synchronized (globalLock.get(am)) {
                Object list = processList.get(am);
                for (int uid : uids) {
                    var records = new java.util.ArrayList<>();
                    synchronized (procLock.get(am)) {
                        Object active = uidRecord.invoke(list, uid);
                        if (active != null) forEachProcess.invoke(active, (Consumer<Object>) records::add);
                    }
                    for (Object record : records) updateOom.invoke(am, record, 0);
                }
            }
        } catch (ReflectiveOperationException | RuntimeException failure) {
            host.unavailable("STARTUP_PROCESS_CHANGE", failure);
        }
    }

    static boolean backgroundReclaim(int reason, int subreason) {
        if (reason == ApplicationExitInfo.REASON_USER_REQUESTED) return subreason == REMOVE_TASK;
        if (reason == ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE) return subreason == EXCESSIVE_CPU;
        return reason == ApplicationExitInfo.REASON_OTHER && (subreason == TOO_MANY_CACHED || subreason == TOO_MANY_EMPTY
                || subreason == TRIM_EMPTY || subreason == CACHED_IDLE_FORCED_APP_STANDBY);
    }
}
