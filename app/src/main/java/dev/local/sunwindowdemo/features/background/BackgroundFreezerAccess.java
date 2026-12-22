package dev.local.sunwindowdemo.features.background;

import dev.local.sunwindowdemo.hook.bridge.Hooks;
import android.os.Message;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.util.AtomicFile;
import java.io.File;
import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;

import static dev.local.sunwindowdemo.features.background.BackgroundHost.*;

/** Keep authorized live work runnable through Android's freezer, and recover old pause markers. */
final class BackgroundFreezerAccess {
    interface Protection { boolean keepRunnable(Object process) throws ReflectiveOperationException; }
    record Identity(long start, boolean stopped) {}

    /** Force is an input to the native scheduler, but Android's queued message only carries the process. */
    static final class ForcedFreezes {
        private static final long PENDING = -1;
        private final Map<Object, Long> records = Collections.synchronizedMap(new WeakHashMap<>());

        boolean contains(Object record) { return records.containsKey(record); }

        void scheduled(Object record, boolean wasPending, boolean force, boolean pending) {
            if (force && pending) {
                records.put(record, PENDING);
            } else if (!wasPending || !pending) {
                // A canceled request cannot authorize the next routine freeze for this process.
                records.remove(record, PENDING);
            }
        }

        boolean takePending(Object record) { return records.remove(record, PENDING); }

        void frozen(Object record, long since) { records.put(record, since); }

        boolean nativeOwns(Object record, boolean pending, boolean frozen, long since) {
            Long marker = records.get(record);
            if (marker == null) return false;
            boolean current = marker == PENDING ? pending : frozen && marker == since;
            if (!current) records.remove(record, marker);
            return current;
        }
    }

    private final BackgroundHost host;
    private final Field optimizerOwner;
    private final Field amLock;
    private final Field procLock;
    private final Method uidForPid;
    private final Method thaw;
    private final Method getFreezer;
    private final Method binder;
    private final Set<String> logged = ConcurrentHashMap.newKeySet();

    private BackgroundFreezerAccess(ClassLoader loader, BackgroundHost host)
            throws ReflectiveOperationException {
        this.host = host;
        Class<?> am = target(loader, "am.ActivityManagerService");
        Class<?> process = target(loader, "am.ProcessRecord");
        Class<?> optimizer = target(loader, "am.CachedAppOptimizer");
        Class<?> freezer = target(loader, "am.Freezer");
        optimizerOwner = field(target(loader, "am.CachedAppOptimizer$FreezeHandler"), "this$0", optimizer);
        var lock = target(loader, "am.ActivityManagerGlobalLock");
        amLock = field(am, "mGlobalLock", lock);
        procLock = field(am, "mProcLock", lock);
        uidForPid = method(android.os.Process.class, "getUidForPid", int.class, int.class);
        thaw = method(optimizer, "unfreezeAppLSP", void.class, process, int.class);
        getFreezer = method(am, "getFreezer", freezer);
        binder = binderMethod(freezer);
    }

    static Method binderMethod(Class<?> freezer) throws NoSuchMethodException {
        // The first int.class is the return type, followed by exactly (pid, freeze, timeout).
        // Both archived targets and fixed LineageOS source use this ABI; do not guess a UID overload.
        return method(freezer, "freezeBinder", int.class, int.class, boolean.class, int.class);
    }

    static void recoverBinder(Method binder, Object freezer, int pid) throws ReflectiveOperationException, IOException {
        if ((Integer) binder.invoke(freezer, pid, false, 0) != 0) throw new IOException("Binder recovery failed");
    }

    static BackgroundFreezerAccess install(Hooks module, ClassLoader loader, BackgroundHost host,
                                            Protection protection) throws ReflectiveOperationException {
        BackgroundFreezerAccess access = new BackgroundFreezerAccess(loader, host);
        Class<?> process = target(loader, "am.ProcessRecord");
        Class<?> opt = target(loader, "am.ProcessCachedOptimizerRecord");
        var adjuster = target(loader, "am.psc.OomAdjuster");
        var state = target(loader, "am.psc.ProcessRecordInternal");
        var canFreeze = method(adjuster, "getFreezePolicy", boolean.class, state);
        var handler = access.optimizerOwner.getDeclaringClass();
        var optimizer = access.optimizerOwner.getType();
        Method freeze = method(handler, "freezeProcess", void.class, process);
        Method schedule = method(optimizer, "freezeAppAsyncInternalLSP", void.class, process, long.class, boolean.class);
        // The ordinary delayed overload directly calls this scheduler in the official DEX.
        // The optional outgoing-broadcast route and its immediate wrapper can be compiled out.
        for (Method caller : new Method[]{
                method(optimizer, "freezeAppAsyncLSP", void.class, process, long.class),
                method(optimizer, "forceFreezeAppAsyncLSP", void.class, process),
                method(handler, "handleMessage", void.class, Message.class),
                method(adjuster, "updateAppFreezeStateLSP", void.class, state, int.class, boolean.class, int.class, int.class)}) {
            if (!module.deoptimize(caller)) throw new IllegalStateException("process freezer dispatch: " + caller.getName());
        }
        var optimizerState = field(process, "mOptRecord", opt);
        var sticky = method(opt, "isFreezeSticky", boolean.class);
        var pending = method(opt, "isPendingFreeze", boolean.class);
        var frozen = method(opt, "isFrozen", boolean.class);
        var freezeTime = method(opt, "getFreezeUnfreezeTime", long.class);
        var forces = new ForcedFreezes();
        var explicitDispatch = new ThreadLocal<Object>();
        try (var group = module.group()) {
            hook(group, canFreeze, chain -> {
                Object app = chain.getArg(0);
                if (!protection.keepRunnable(app)) return chain.proceed();
                Object record = optimizerState.get(app);
                boolean nativeOwns = forces.contains(record) && forces.nativeOwns(record, (Boolean) pending.invoke(record),
                        (Boolean) frozen.invoke(record), (Long) freezeTime.invoke(record));
                return StartupExecution.protect(!nativeOwns, chain::proceed, false);
            });
            hook(group, schedule, chain -> {
                Object app = chain.getArg(0);
                boolean force = Boolean.TRUE.equals(chain.getArg(2)) || app != null && explicitDispatch.get() == app;
                if (!force && protection.keepRunnable(app)) return null;
                Object record = optimizerState.get(app);
                if (!force && !forces.contains(record)) return chain.proceed();
                // Android holds the AM and process locks until the request is posted.
                // The handler cannot consume it before the force fact is recorded.
                boolean wasPending = (Boolean) pending.invoke(record);
                Object result = chain.proceed();
                forces.scheduled(record, wasPending, force, (Boolean) pending.invoke(record));
                return result;
            });
            hook(group, freeze, chain -> {
                Object app = chain.getArg(0);
                Object manager = host.manager();
                if (manager == null || !Thread.holdsLock(access.amLock.get(manager))) return chain.proceed();
                Object procLock = access.procLock.get(manager);
                Object record = optimizerState.get(app);
                boolean explicit;
                synchronized (procLock) {
                    explicit = forces.takePending(record) && (Boolean) pending.invoke(record);
                    if (!explicit && protection.keepRunnable(app) && !(Boolean) sticky.invoke(record)
                            && !(forces.contains(record) && forces.nativeOwns(record, (Boolean) pending.invoke(record),
                                    (Boolean) frozen.invoke(record), (Long) freezeTime.invoke(record)))) {
                        access.thaw.invoke(access.optimizerOwner.get(chain.getThisObject()), app, 0);
                        return null;
                    }
                }
                if (!explicit) return chain.proceed();
                Object previous = explicitDispatch.get();
                explicitDispatch.set(app);
                try { return chain.proceed(); }
                finally {
                    if (previous == null) explicitDispatch.remove(); else explicitDispatch.set(previous);
                    try { synchronized (procLock) {
                        // A successful non-sticky freeze remains native until Android thaws it.
                        // If native Binder handling requeued this request, keep its pending marker.
                        if (!(Boolean) pending.invoke(record) && (Boolean) frozen.invoke(record))
                            forces.frozen(record, (Long) freezeTime.invoke(record));
                    } } catch (ReflectiveOperationException | RuntimeException failure) {
                        access.logOnce("EXPLICIT_FREEZE_OBSERVATION_" + failure.getClass().getSimpleName());
                    }
                }
            });
            group.commit();
        }
        host.freezerEvent("STARTUP_READY");
        return access;
    }

    /** Older preview builds could leave stopped processes on a same-boot host restart. */
    void recoverLegacySignals(File root) {
        try {
            File directory = new File(root, "background-signals");
            if (!directory.isDirectory()) return;
            String boot = Files.readString(Path.of("/proc/sys/kernel/random/boot_id")).trim();
            if (boot.isEmpty()) throw new IOException("missing boot identity");
            File[] files = directory.listFiles((dir, name) -> name.matches("[1-9][0-9]{0,8}-[0-9]+"));
            if (files == null) throw new IOException("signal journal entries");
            Object freezer = files.length == 0 ? null : getFreezer.invoke(host.manager());
            for (File file : files) {
                try { recoverMarker(file, freezer, boot); }
                catch (IOException | ErrnoException | ReflectiveOperationException | RuntimeException failure) {
                    logOnce("KILL19_RECOVERY_" + failure.getClass().getSimpleName());
                }
            }
        } catch (IOException | ReflectiveOperationException | RuntimeException failure) {
            logOnce("KILL19_JOURNAL_" + failure.getClass().getSimpleName());
        }
    }

    private void recoverMarker(File file, Object freezer, String boot) throws IOException, ErrnoException, ReflectiveOperationException {
        AtomicFile marker = new AtomicFile(file);
        String[] data = new String(marker.readFully(), StandardCharsets.UTF_8).split(" ");
        int pid = Integer.parseInt(file.getName().split("-", 2)[0]);
        if (data.length == 4 && boot.equals(data[0]) && pid == Integer.parseInt(data[1])) {
            int uid = Integer.parseInt(data[2]);
            try {
                Identity current = identity(pid, uid);
                if (current.start == Long.parseLong(data[3]) && current.stopped) {
                    recoverBinder(binder, freezer, pid);
                    Os.kill(pid, OsConstants.SIGCONT);
                    host.freezerEvent("KILL19_RECOVERED");
                }
            } catch (java.nio.file.NoSuchFileException gone) { /* Process has already exited. */ }
            catch (ErrnoException failure) { if (failure.errno != OsConstants.ESRCH) throw failure; }
        }
        marker.delete();
    }

    private Identity identity(int pid, int uid) throws IOException, ReflectiveOperationException {
        if (pid <= 1 || uid < 10000 || uid >= 100000) throw new IOException("unmanaged process");
        String stat = Files.readString(Path.of("/proc", Integer.toString(pid), "stat"));
        if ((Integer) uidForPid.invoke(null, pid) != uid) throw new java.nio.file.NoSuchFileException("changed UID");
        return parseStat(stat);
    }

    static Identity parseStat(String stat) throws IOException {
        int end = stat.lastIndexOf(')');
        if (end < 0 || end + 2 >= stat.length()) throw new IOException("invalid process stat");
        String[] fields = stat.substring(end + 2).split(" ");
        if (fields.length < 20) throw new IOException("missing process start time");
        try {
            return new Identity(Long.parseLong(fields[19]), "T".equals(fields[0]) || "t".equals(fields[0]));
        } catch (NumberFormatException invalid) { throw new IOException("invalid process start time", invalid); }
    }

    private void logOnce(String key) { if (logged.add(key)) host.freezerEvent(key); }
}
