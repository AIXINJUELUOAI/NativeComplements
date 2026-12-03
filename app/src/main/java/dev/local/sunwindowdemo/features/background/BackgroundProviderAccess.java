package dev.local.sunwindowdemo.features.background;

import android.content.pm.ApplicationInfo;
import android.os.Binder;
import android.os.IBinder;
import io.github.libxposed.api.XposedModule;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import static dev.local.sunwindowdemo.features.background.BackgroundHost.*;

/** Recheck a reported provider death only after Android has released its freezer. */
final class BackgroundProviderAccess {
    private final BackgroundHost host;
    private final Class<?> connection;
    private final Field manager, lock, provider, client, process, info, optimizer;
    private final Method pid, uid, frozen, pending, unfreeze;

    BackgroundProviderAccess(ClassLoader loader, BackgroundHost host) throws ReflectiveOperationException {
        this(host, target(loader, "am.ActivityManagerService"), target(loader, "am.ProcessRecord"),
            target(loader, "am.ContentProviderRecord"), target(loader, "am.ProcessCachedOptimizerRecord"),
            target(loader, "am.ContentProviderConnection"), target(loader, "am.ContentProviderHelper"),
            target(loader, "am.ActivityManagerGlobalLock"));
    }

    // Explicit types also let the ABI and recovery path be exercised without a running system_server.
    BackgroundProviderAccess(BackgroundHost host, Class<?> am, Class<?> app, Class<?> providerRecord,
            Class<?> opt, Class<?> connection, Class<?> helper, Class<?> globalLock) throws ReflectiveOperationException {
        this.host = host;
        this.connection = connection;
        manager = field(helper, "mService", am);
        lock = field(am, "mProcLock", globalLock);
        provider = field(connection, "provider", providerRecord);
        client = field(connection, "client", app);
        process = field(providerRecord, "mProc", app);
        info = field(app, "info", ApplicationInfo.class);
        optimizer = field(app, "mOptRecord", opt);
        pid = method(app, "getPid", int.class);
        uid = method(app, "getApplicationUid", int.class);
        frozen = method(opt, "isFrozen", boolean.class);
        pending = method(opt, "isPendingFreeze", boolean.class);
        unfreeze = method(am, "unfreezeTemporarily", void.class, app, int.class);
    }

    static void install(XposedModule module, ClassLoader loader, BackgroundHost host)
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
        if (!host.enabled() || !connection.isInstance(token) || callerUid < 10000 || callerUid >= 100000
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
                if (details == null || details.uid != (Integer) uid.invoke(app) || host.rule(details) == null) return false;
                Object state = optimizer.get(app);
                if (!(Boolean) frozen.invoke(state) && !(Boolean) pending.invoke(state)) return false;
                // Same reason as a native provider acquisition; preserves Binder recovery and the native grace period.
                unfreeze.invoke(am, app, 7);
                host.freezerEvent("PROVIDER_RECOVERY uid=" + details.uid + " pid=" + pid.invoke(app));
                return true;
            }
        }
    }
}
