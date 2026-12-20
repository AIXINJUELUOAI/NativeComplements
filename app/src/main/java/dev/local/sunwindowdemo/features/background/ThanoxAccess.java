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
    record Probe(StartupControl.Arbitration state, IBinder binder) {}

    private ThanoxAccess() {}

    static void observePublication(Hooks module, ClassLoader loader, BackgroundStartup startup) throws ReflectiveOperationException {
        var manager = BackgroundHost.type(loader, "android.os.ServiceManager");
        var publish = BackgroundHost.method(manager, "addService", void.class, String.class, IBinder.class, boolean.class, int.class);
        BackgroundHost.hook(module, publish, chain -> {
            Object result = chain.proceed();
            String name = (String) chain.getArg(0);
            if ("thanos".equals(name) || Context.TV_INPUT_SERVICE.equals(name)) {
                // Registry calls can come from a service holding its own lock. Verify remote
                // descriptors only on the worker; a local interface can be recognized inline.
                boolean matches = chain.getArg(1) instanceof IBinder binder && binder.queryLocalInterface(DESCRIPTOR) != null;
                startup.thanoxChanged(matches);
            }
            return result;
        });
    }

    static Probe state(Context context) throws ReflectiveOperationException, RemoteException {
        boolean installed = installed(context.getPackageManager());
        Method check = Class.forName("android.os.ServiceManager").getMethod("checkService", String.class);
        // Thanox's T.serviceInstallName() uses TV_INPUT_SERVICE, which can also hold Android's TV service.
        for (String name : SERVICES) {
            IBinder candidate = (IBinder) check.invoke(null, name);
            if (candidate != null && candidate.isBinderAlive() && DESCRIPTOR.equals(candidate.getInterfaceDescriptor())
                    && candidate.pingBinder()) {
                return new Probe(arbitration(installed, true), candidate);
            }
        }
        return new Probe(arbitration(installed, false), null);
    }

    private static boolean installed(PackageManager pm) {
        for (String pkg : PACKAGES) {
            try {
                var info = pm.getApplicationInfo(pkg, PackageManager.MATCH_DIRECT_BOOT_AWARE
                        | PackageManager.MATCH_DIRECT_BOOT_UNAWARE);
                if (info.uid >= 0 && info.uid < 100000 && (info.flags & ApplicationInfo.FLAG_INSTALLED) != 0) return true;
            } catch (PackageManager.NameNotFoundException absent) { /* Try the next package. */ }
        }
        return false;
    }

    static boolean isThanox(String pkg) {
        for (String known : PACKAGES) if (known.equals(pkg)) return true;
        return false;
    }

    static StartupControl.Arbitration arbitration(boolean installed, boolean running) {
        if (installed && running) return StartupControl.Arbitration.THANOX;
        // Other transports are possible, and a loaded service can outlive its installed package.
        return installed || running ? StartupControl.Arbitration.UNKNOWN : StartupControl.Arbitration.AVAILABLE;
    }
}
