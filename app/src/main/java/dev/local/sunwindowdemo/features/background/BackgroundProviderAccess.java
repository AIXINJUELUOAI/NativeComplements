package dev.local.sunwindowdemo.features.background;

import dev.local.sunwindowdemo.hook.bridge.Hooks;
import dev.local.sunwindowdemo.features.background.StartupControl.Path;
import android.content.ComponentName;
import android.content.pm.ApplicationInfo;
import android.content.pm.ProviderInfo;
import android.os.Binder;
import android.os.IBinder;
import android.os.Process;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import static dev.local.sunwindowdemo.features.background.BackgroundHost.*;

/** Recheck a reported provider death only after Android has released its freezer. */
final class BackgroundProviderAccess {
    private static final class Acquisition {
        final Object helper, thread;
        final int uid, pid;
        final String pkg;
        ProviderInfo resolved;

        Acquisition(Object helper, Object thread, int uid, int pid, String pkg) {
            this.helper = helper;
            this.thread = thread;
            this.uid = uid;
            this.pid = pid;
            this.pkg = pkg;
        }
    }

    static void installAdmission(Hooks module, ClassLoader loader, BackgroundHost host)
            throws ReflectiveOperationException {
        var helper = target(loader, "am.ContentProviderHelper");
        var am = target(loader, "am.ActivityManagerService");
        var controller = target(loader, "am.UserController");
        var proc = target(loader, "am.ProcessRecord");
        var state = target(loader, "am.psc.ProcessRecordInternal");
        var thread = type(loader, "android.app.IApplicationThread");
        var holder = type(loader, "android.app.ContentProviderHolder");
        Method acquire;
        try {
            acquire = method(helper, "getContentProviderImpl", holder, thread, String.class, IBinder.class,
                    int.class, String.class, String.class, boolean.class, int.class);
        } catch (NoSuchMethodException newer) {
            acquire = method(helper, "getContentProviderImpl", holder, thread, String.class, IBinder.class,
                    int.class, int.class, String.class, String.class, boolean.class, int.class);
        }
        var check = method(helper, "checkAssociationAndPermissionLocked", void.class, proc, ProviderInfo.class,
                int.class, int.class, boolean.class, String.class, long.class);
        var running = method(controller, "isUserRunning", boolean.class, int.class, int.class);
        var manager = field(helper, "mService", am);
        var userController = field(am, "mUserController", controller);
        var globalLock = field(am, "mGlobalLock", target(loader, "am.ActivityManagerGlobalLock"));
        var uidState = method(am, "getUidProcessStateInnerLOSP", int.class, int.class);
        var findPid = method(proc, "getPid", int.class);
        var getThread = method(proc, "getThread", thread);
        var realUid = field(state, "uid", int.class);
        var name = field(state, "processName", String.class);
        var app = field(proc, "info", ApplicationInfo.class);
        int pkgIndex = acquire.getParameterCount() - 4;
        var request = new ThreadLocal<Acquisition>();
        if (!module.deoptimize(acquire)) throw new IllegalStateException("provider dispatch");
        try (var group = module.group()) {
            hook(group, acquire, chain -> {
                var previous = request.get();
                int uid = Binder.getCallingUid(), pid = Binder.getCallingPid();
                Object caller = chain.getArg(0);
                if (host.startupLive() && caller != null && chain.getArg(2) == null && Process.isApplicationUid(uid)
                        && pid > 1 && !host.foreground(uid)) {
                    request.set(new Acquisition(chain.getThisObject(), caller, uid, pid, (String) chain.getArg(pkgIndex)));
                } else {
                    request.remove();
                }
                try { return chain.proceed(); }
                finally { if (previous == null) request.remove(); else request.set(previous); }
            });
            hook(group, check, chain -> {
                var current = request.get();
                boolean ownsCheck = current != null && current.helper == chain.getThisObject();
                if (ownsCheck) current.resolved = null;
                Object result = chain.proceed();
                if (!ownsCheck || (Integer) chain.getArg(2) != current.uid) return result;
                Object caller = chain.getArg(0);
                var target = (ProviderInfo) chain.getArg(1);
                if (caller != null && findPid.invoke(caller).equals(current.pid) && realUid.getInt(caller) == current.uid
                        && current.thread.equals(getThread.invoke(caller)) && app.get(caller) instanceof ApplicationInfo source
                        && source.uid == current.uid && source.packageName.equals(current.pkg) && target != null
                        && target.applicationInfo != null && target.name != null && target.processName != null
                        && StartupUserAccess.userId(target.applicationInfo.uid) == (Integer) chain.getArg(3)
                        && target.packageName.equals(target.applicationInfo.packageName)
                        && !(target.applicationInfo.uid == current.uid
                                && (target.multiprocess || target.processName.equals(name.get(caller))))) {
                    current.resolved = target;
                }
                return result;
            });
            hook(group, running, chain -> {
                Object result = chain.proceed();
                var current = request.get();
                if (!Boolean.TRUE.equals(result) || current == null || current.resolved == null
                        || (Integer) chain.getArg(0) != StartupUserAccess.userId(current.resolved.applicationInfo.uid)
                        || (Integer) chain.getArg(1) != 0) return result;
                Object owner = manager.get(current.helper);
                if (owner != host.manager() || !Thread.holdsLock(globalLock.get(owner))
                        || userController.get(owner) != chain.getThisObject()) return result;
                var target = current.resolved;
                current.resolved = null;
                var component = new ComponentName(target.packageName, target.name);
                if ((Integer) uidState.invoke(owner, current.uid) <= 2
                        || !host.blocksBackgroundStart(Path.PROVIDER, current.uid, target.applicationInfo, component.flattenToString(),
                        target.processName)) return result;
                try {
                    host.recordLaunch("PROVIDER", "BLOCKED_BACKGROUND", current.uid, target.applicationInfo,
                            component.flattenToShortString(), target.processName, -1);
                } catch (RuntimeException ignored) { /* Diagnostic only. */ }
                // This edge of getContentProviderImpl returns a null holder before unstop,
                // provider installation in an existing process, or a fork. The published path
                // never calls it, so normal connections to an existing provider stay native.
                return false;
            });
            group.commit();
        }
        host.launchEvent("PROVIDER_ADMISSION_READY");
    }

    private final BackgroundHost host;
    private final Class<?> connection;
    private final Field manager, lock, provider, client, process, info, optimizer, processName;
    private final Method pid, uid, frozen, pending, unfreeze;

    BackgroundProviderAccess(ClassLoader loader, BackgroundHost host) throws ReflectiveOperationException {
        this(host, target(loader, "am.ActivityManagerService"), target(loader, "am.ProcessRecord"),
            target(loader, "am.ContentProviderRecord"), target(loader, "am.ProcessCachedOptimizerRecord"),
            target(loader, "am.ContentProviderConnection"), target(loader, "am.ContentProviderHelper"),
            target(loader, "am.ActivityManagerGlobalLock"), target(loader, "am.psc.ProcessRecordInternal"));
    }

    // Explicit types also let the ABI and recovery path be exercised without a running system_server.
    BackgroundProviderAccess(BackgroundHost host, Class<?> am, Class<?> app, Class<?> providerRecord,
            Class<?> opt, Class<?> connection, Class<?> helper, Class<?> globalLock, Class<?> state)
            throws ReflectiveOperationException {
        this.host = host;
        this.connection = connection;
        manager = field(helper, "mService", am);
        lock = field(am, "mProcLock", globalLock);
        provider = field(connection, "provider", providerRecord);
        client = field(connection, "client", app);
        process = field(providerRecord, "mProc", app);
        info = field(app, "info", ApplicationInfo.class);
        processName = field(state, "processName", String.class);
        optimizer = field(app, "mOptRecord", opt);
        pid = method(app, "getPid", int.class);
        uid = method(app, "getApplicationUid", int.class);
        frozen = method(opt, "isFrozen", boolean.class);
        pending = method(opt, "isPendingFreeze", boolean.class);
        unfreeze = method(am, "unfreezeTemporarily", void.class, app, int.class);
    }

    static void install(Hooks module, ClassLoader loader, BackgroundHost host)
            throws ReflectiveOperationException {
        var access = new BackgroundProviderAccess(loader, host);
        Method report = method(target(loader, "am.ContentProviderHelper"), "unstableProviderDied",
            void.class, IBinder.class);
        hook(module, report, chain -> {
            try {
                access.recover(chain.getThisObject(), chain.getArg(0), Binder.getCallingUid(), Binder.getCallingPid());
            } catch (ReflectiveOperationException | RuntimeException failure) {
                host.unavailable("PROVIDER_THAW", failure);
            }
            // Never swallow the report or fake a successful ping. Actual death remains Android's decision.
            return chain.proceed();
        });
        host.freezerEvent("PROVIDER_RECOVERY_READY");
    }

    boolean recover(Object helper, Object token, int callerUid, int callerPid) throws ReflectiveOperationException {
        if (!host.startupLive() || !connection.isInstance(token) || !Process.isApplicationUid(callerUid)
                || callerPid <= 1) return false;
        Object am = manager.get(helper);
        if (am == null || am != host.manager()) return false;
        synchronized (am) {
            synchronized (lock.get(am)) {
                Object caller = client.get(token), record = provider.get(token);
                if (caller == null || record == null || (Integer) pid.invoke(caller) != callerPid
                        || (Integer) uid.invoke(caller) != callerUid) return false;
                Object app = process.get(record);
                if (app == null || app == caller || (Integer) pid.invoke(app) <= 1) return false;
                ApplicationInfo details = (ApplicationInfo) info.get(app);
                if (details == null || details.uid != (Integer) uid.invoke(app)
                        || !host.protects(details, null, (String) processName.get(app))) return false;
                Object state = optimizer.get(app);
                if (!(Boolean) frozen.invoke(state) && !(Boolean) pending.invoke(state) || !host.startupLive()) return false;
                // Same reason as a native provider acquisition; preserves Binder recovery and the native grace period.
                unfreeze.invoke(am, app, 7);
                host.freezerEvent("PROVIDER_RECOVERY uid=" + details.uid + " pid=" + pid.invoke(app));
                return true;
            }
        }
    }
}
