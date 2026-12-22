package dev.local.sunwindowdemo.features.background;

import android.app.ActivityManager;
import android.content.ComponentName;
import android.content.pm.ApplicationInfo;
import android.os.Binder;
import dev.local.sunwindowdemo.hook.bridge.Hooks;
import java.lang.reflect.Method;
import static dev.local.sunwindowdemo.features.background.BackgroundHost.*;

/** LineageOS/AOSP service policy inputs. The original component and permission checks still run. */
final class StartupRestrictionAccess {
    private StartupRestrictionAccess() {}

    static void install(Hooks module, ClassLoader loader, BackgroundHost host) throws ReflectiveOperationException {
        var am = target(loader, "am.ActivityManagerService");
        var active = target(loader, "am.ActiveServices");
        var service = target(loader, "am.ServiceRecord");
        var process = target(loader, "am.ProcessRecord");
        var processState = target(loader, "am.psc.ProcessRecordInternal");
        var serviceInfo = field(service, "appInfo", ApplicationInfo.class);
        var serviceName = field(service, "name", ComponentName.class);
        var serviceProcess = field(service, "processName", String.class);
        var processInfo = field(process, "info", ApplicationInfo.class);
        var processName = field(processState, "processName", String.class);
        var processUid = field(processState, "uid", int.class);
        var startMode = method(am, "getAppStartModeLOSP", int.class, int.class, String.class,
                int.class, int.class, boolean.class, boolean.class, boolean.class);
        var restricted = method(active, "appRestrictedAnyInBackground", boolean.class, int.class, String.class);
        var reportedRestriction = method(am, "isBackgroundRestrictedNoCheck", boolean.class, int.class, String.class);
        var idle = method(active, "stopInBackgroundLocked", void.class, int.class);
        var uidFgs = method(active, "isForegroundServiceAllowedInBackgroundRestricted", boolean.class, int.class, String.class);
        var processFgs = method(active, "isForegroundServiceAllowedInBackgroundRestricted", boolean.class, process);
        var fgsStart = method(active, "isBgFgsRestrictionEnabled", boolean.class, service, int.class);
        var fgsAtBoot = method(active, "shouldAllowBootCompletedStart", boolean.class, service, int.class);
        int normal = field(ActivityManager.class, "APP_START_MODE_NORMAL", int.class).getInt(null);
        int delay = field(ActivityManager.class, "APP_START_MODE_DELAYED", int.class).getInt(null);
        int rigid = field(ActivityManager.class, "APP_START_MODE_DELAYED_RIGID", int.class).getInt(null);
        for (Method caller : new Method[]{idle, uidFgs}) {
            if (!module.deoptimize(caller)) throw new IllegalStateException("service policy: " + caller.getName());
        }
        try (var group = module.group()) {
            hook(group, startMode, chain -> {
                int result = (Integer) chain.proceed();
                // APP_START_MODE_DISABLED includes instant apps, which are still governed by Android.
                return (result == delay || result == rigid) && host.protects((Integer) chain.getArg(0), (String) chain.getArg(1))
                        ? normal : result;
            });
            hook(group, restricted, chain -> host.protects((Integer) chain.getArg(0), (String) chain.getArg(1))
                    ? false : chain.proceed());
            hook(group, reportedRestriction, chain -> {
                int uid = (Integer) chain.getArg(0);
                // The owning app may use this result to disable its own work. Keep Settings'
                // AppOps value and queries from other callers intact.
                return Binder.getCallingUid() == uid && host.protects(uid, (String) chain.getArg(1))
                        ? false : chain.proceed();
            });
            hook(group, uidFgs, chain -> host.protects((Integer) chain.getArg(0), (String) chain.getArg(1))
                    ? true : chain.proceed());
            hook(group, processFgs, chain -> {
                Object app = chain.getArg(0);
                var info = app == null ? null : (ApplicationInfo) processInfo.get(app);
                return info != null && info.uid == processUid.getInt(app) && host.protects(info, null, (String) processName.get(app))
                        ? true : chain.proceed();
            });
            hook(group, fgsStart, chain -> {
                Object record = chain.getArg(0);
                var name = (ComponentName) serviceName.get(record);
                // Skip the background-start check only. This never confers while-in-use permissions.
                return name != null && host.protects((ApplicationInfo) serviceInfo.get(record), name.flattenToString(),
                        (String) serviceProcess.get(record)) ? false : chain.proceed();
            });
            hook(group, fgsAtBoot, chain -> {
                Object record = chain.getArg(0);
                var name = (ComponentName) serviceName.get(record);
                return name != null && host.protects((ApplicationInfo) serviceInfo.get(record), name.flattenToString(),
                        (String) serviceProcess.get(record)) ? true : chain.proceed();
            });
            group.commit();
        }
    }
}
