package dev.local.sunwindowdemo.features.background;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.os.IBinder;
import android.os.RemoteException;
import dev.local.sunwindowdemo.hook.bridge.Hooks;
import java.lang.reflect.Method;

/** Reads the public service identity without issuing calls through other system services. */
final class ThanoxAccess {
    private static final String DESCRIPTOR = "github.tornaco.android.thanos.core.IThanos";
    private static final String[] PACKAGES = {"github.tornaco.android.thanos", "github.tornaco.android.thanos.pro"};
    private static final String[] SERVICES = {"thanos", Context.TV_INPUT_SERVICE};
    record Probe(boolean installed, IBinder binder) {}

    private ThanoxAccess() {}

    static void observePublication(Hooks module, ClassLoader loader, BackgroundStartup startup) throws ReflectiveOperationException {
        var manager = BackgroundHost.type(loader, "android.os.ServiceManager");
        var publish = BackgroundHost.method(manager, "addService", void.class, String.class, IBinder.class, boolean.class, int.class);
        BackgroundHost.hook(module, publish, chain -> {
            Object result = chain.proceed();
            String name = (String) chain.getArg(0);
            if ("thanos".equals(name) || Context.TV_INPUT_SERVICE.equals(name)) {
                // Either name can publish a remote Binder. Invalidate first and verify the
                // package and descriptor on the worker, outside the service's locks.
                startup.thanoxChanged(true);
            }
            return result;
        });
    }

    static Probe state(Iterable<StartupUserAccess.Entry> directory) throws ReflectiveOperationException, RemoteException {
        boolean installed = false;
        for (var user : directory) {
            if (installed(user.context().getPackageManager(), user.user().id())) {
                installed = true;
                break;
            }
        }
        Method check = Class.forName("android.os.ServiceManager").getMethod("checkService", String.class);
        // Thanox's T.serviceInstallName() uses TV_INPUT_SERVICE, which can also hold Android's TV service.
        for (String name : SERVICES) {
            IBinder candidate = (IBinder) check.invoke(null, name);
            if (candidate != null && candidate.isBinderAlive() && DESCRIPTOR.equals(candidate.getInterfaceDescriptor())
                    && candidate.pingBinder()) {
                return new Probe(installed, candidate);
            }
        }
        return new Probe(installed, null);
    }

    private static boolean installed(PackageManager pm, int user) {
        for (String pkg : PACKAGES) {
            try {
                var info = pm.getApplicationInfo(pkg, PackageManager.MATCH_DIRECT_BOOT_AWARE
                        | PackageManager.MATCH_DIRECT_BOOT_UNAWARE);
                if (StartupUserAccess.userId(info.uid) == user && (info.flags & ApplicationInfo.FLAG_INSTALLED) != 0) return true;
            } catch (PackageManager.NameNotFoundException absent) { /* Try the next package. */ }
        }
        return false;
    }

    static boolean isThanox(String pkg) {
        for (String known : PACKAGES) if (known.equals(pkg)) return true;
        return false;
    }

}
