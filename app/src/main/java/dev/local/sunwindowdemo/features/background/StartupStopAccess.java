package dev.local.sunwindowdemo.features.background;

import android.app.ApplicationExitInfo;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.os.Binder;
import android.os.Process;
import android.util.ArrayMap;
import dev.local.sunwindowdemo.hook.bridge.Hooks;
import java.lang.reflect.Method;
import java.util.Map;
import static dev.local.sunwindowdemo.features.background.BackgroundHost.*;

/** Records deliberate native stops, independently of recents and process protection hooks. */
final class StartupStopAccess {
    private static final int SUBREASON_STOP_APP = 23;
    private static final ThreadLocal<ExplicitStop> explicit = new ThreadLocal<>();
    private static final ThreadLocal<StartupControl.Identity> dismissal = new ThreadLocal<>();

    private record ExplicitStop(StartupControl.Kind kind, int uid, int pid) {
        boolean matches(StartupControl.Kind expected, Hooks.Chain chain, int callerArgument) {
            return kind == expected && (chain.getArgs().size() <= callerArgument
                    || ((Integer) chain.getArg(callerArgument) == uid && (Integer) chain.getArg(callerArgument + 1) == pid));
        }
    }

    private StartupStopAccess() {}

    static boolean stopping() { return explicit.get() != null; }

    static void dismiss(StartupControl.Identity app, Method forceStop, Object manager) throws ReflectiveOperationException {
        var previous = dismissal.get();
        dismissal.set(app);
        try { forceStop.invoke(manager, app.pkg(), app.user().id(), 0, "NativeComplements recents dismissal"); }
        finally { if (previous == null) dismissal.remove(); else dismissal.set(previous); }
    }

    static void install(Hooks module, ClassLoader loader, BackgroundHost host) throws ReflectiveOperationException {
        var am = target(loader, "am.ActivityManagerService");
        var active = target(loader, "am.ActiveServices");
        var service = target(loader, "am.ServiceRecord");
        var serviceState = target(loader, "am.psc.ServiceRecordInternal");
        var process = target(loader, "am.ProcessRecord");
        var processState = target(loader, "am.psc.ProcessRecordInternal");
        var thread = type(loader, "android.app.IApplicationThread");
        var pidMap = target(loader, "am.ActivityManagerService$PidMap");
        var pids = field(am, "mPidsSelfLocked", pidMap);
        var processForPid = method(pidMap, "get", process, int.class);
        var getPid = method(process, "getPid", int.class);
        var serviceApp = field(service, "appInfo", ApplicationInfo.class);
        var serviceName = field(service, "name", ComponentName.class);
        var processInfo = field(process, "info", ApplicationInfo.class);
        var processName = field(processState, "processName", String.class);
        var processUid = field(processState, "uid", int.class);
        var stopServiceRecord = ServiceTeardownAccess.resolve(active, "stopServiceLocked", service);
        var stopService = method(am, "stopService", int.class, thread, Intent.class, String.class, int.class);
        var killApp = method(am, "killBackgroundProcesses", void.class, String.class, int.class);
        var forceStop = method(am, "forceStopPackage", void.class, String.class, int.class, int.class, String.class);
        var stopPackage = packageStopTarget(am);
        var down = ServiceTeardownAccess.resolve(active, "bringDownServiceLocked", service);
        var servicesForUser = method(active, "getServicesLocked", ArrayMap.class, int.class);
        var instanceName = field(serviceState, "instanceName", ComponentName.class);
        var killRecord = method(process, "killLocked", void.class, String.class, String.class, int.class, int.class,
                type(loader, "android.app.ApplicationExitInfo$AnrInfo"), boolean.class, boolean.class);
        var stopRunningApp = runningAppStopTarget(am);
        var killPackage = method(target(loader, "am.ProcessList"), "killPackageProcessesLSP", boolean.class, String.class,
                int.class, int.class, int.class, boolean.class, boolean.class, boolean.class, boolean.class, boolean.class,
                boolean.class, int.class, int.class, String.class);
        for (Method caller : new Method[]{forceStop, stopRunningApp}) {
            if (!module.deoptimize(caller)) throw new IllegalStateException("explicit stop dispatch: " + caller.getName());
        }
        try (var group = module.group()) {
            for (var entry : Map.of(forceStop, StartupControl.Kind.PACKAGE, stopService, StartupControl.Kind.SERVICE,
                    killApp, StartupControl.Kind.PROCESS).entrySet()) {
                var kind = entry.getValue();
                int userArg = kind == StartupControl.Kind.SERVICE ? 3 : 1;
                hook(group, entry.getKey(), chain -> {
                    int user = (Integer) chain.getArg(userArg);
                    if (user < -2) return chain.proceed();
                    int uid = Binder.getCallingUid(), pid = Binder.getCallingPid();
                    var app = dismissal.get();
                    if (kind == StartupControl.Kind.PACKAGE && app != null && app.pkg().equals(chain.getArg(0))
                            && user == app.user().id() && uid == Process.SYSTEM_UID && pid == Process.myPid()) {
                        return inStop(chain, kind, uid, pid);
                    }
                    boolean userCommand = uid == 0 || uid == 2000;
                    if (!userCommand && host.settingsUid(uid) && pid > 1 && pid != Process.myPid()) {
                        // Settings has UID 1000 on LineageOS. Only its live, matching PID is
                        // evidence of a Settings call; do not treat all system UID callers as such.
                        Object index = pids.get(chain.getThisObject());
                        synchronized (index) {
                            Object caller = processForPid.invoke(index, pid);
                            if (caller != null && getPid.invoke(caller).equals(pid) && processUid.getInt(caller) == uid
                                    && processInfo.get(caller) instanceof ApplicationInfo info) {
                                userCommand = info.uid == uid && "com.android.settings".equals(info.packageName);
                            }
                        }
                    }
                    return userCommand ? inStop(chain, kind, uid, pid) : chain.proceed();
                });
            }
            hook(group, stopPackage, chain -> {
                StartupControl.Identity app = null;
                var command = explicit.get();
                if (command != null && command.matches(StartupControl.Kind.PACKAGE, chain, 13)
                        && Boolean.TRUE.equals(chain.getArg(4))
                        && Boolean.TRUE.equals(chain.getArg(7))) {
                    int uid = StartupUserAccess.uid((Integer) chain.getArg(8), (Integer) chain.getArg(1));
                    app = host.startup.control.identity(uid, (String) chain.getArg(0));
                    if (app != null) host.startup.stop(new StartupControl.Stop(app, StartupControl.Kind.PACKAGE, ""));
                }
                Object result = chain.proceed();
                if (app != null && app.equals(dismissal.get())) {
                    int uid = app.uid();
                    host.worker.post(() -> host.launchEvent("STARTUP_RECENTS_STOP_ACK uid=" + uid));
                }
                return result;
            });
            hook(group, stopServiceRecord, chain -> {
                var command = explicit.get();
                if (command == null || !command.matches(StartupControl.Kind.SERVICE, chain, 3)) return chain.proceed();
                Object record = chain.getArg(0), owner = chain.getThisObject();
                var app = host.startup.target((ApplicationInfo) serviceApp.get(record));
                var component = (ComponentName) serviceName.get(record);
                if (app == null || component == null) return chain.proceed();
                host.startup.stop(new StartupControl.Stop(app, StartupControl.Kind.SERVICE, component.flattenToString()));
                Object result = chain.proceed();
                if (host.startup.control.enabled(app.user())
                        && ((ArrayMap<?, ?>) servicesForUser.invoke(owner, app.user().id())).get(instanceName.get(record)) == record) {
                    // A delayed or auto-created service can survive Android's ordinary stopService.
                    ServiceTeardownAccess.bringDown(down, owner, record, (Integer) chain.getArg(2),
                            ServiceTeardownAccess.callingUid(chain), ServiceTeardownAccess.callingPid(chain));
                }
                return result;
            });
            hook(group, killRecord, chain -> {
                var command = explicit.get();
                if (command != null && command.kind() == StartupControl.Kind.PROCESS
                        && (Integer) chain.getArg(2) == ApplicationExitInfo.REASON_USER_REQUESTED
                        && "kill background".equals(chain.getArg(1))) {
                    Object record = chain.getThisObject();
                    var app = host.startup.target((ApplicationInfo) processInfo.get(record));
                    if (app != null && app.uid() == processUid.getInt(record)) {
                        host.startup.stop(new StartupControl.Stop(app, StartupControl.Kind.PROCESS, (String) processName.get(record)));
                    }
                }
                return chain.proceed();
            });
            hook(group, killPackage, chain -> {
                if (Boolean.TRUE.equals(chain.getArg(6))
                        && (Integer) chain.getArg(10) == ApplicationExitInfo.REASON_USER_REQUESTED
                        && (Integer) chain.getArg(11) == SUBREASON_STOP_APP) {
                    int uid = StartupUserAccess.uid((Integer) chain.getArg(2), (Integer) chain.getArg(1));
                    var app = host.startup.control.identity(uid, (String) chain.getArg(0));
                    if (app != null) host.startup.stop(new StartupControl.Stop(app, StartupControl.Kind.APP, ""));
                }
                return chain.proceed();
            });
            group.commit();
        }
    }

    static Method packageStopTarget(Class<?> am) throws NoSuchMethodException {
        try {
            // QPR2's public force stop dispatches through a forwarding overload to this leaf.
            return method(am, "forceStopPackageInternalLocked", boolean.class, String.class, int.class,
                    boolean.class, boolean.class, boolean.class, boolean.class, boolean.class, boolean.class,
                    int.class, String.class, int.class, int.class, int.class, int.class, int.class);
        } catch (NoSuchMethodException legacy) {
            return method(am, "forceStopPackageLocked", boolean.class, String.class, int.class,
                    boolean.class, boolean.class, boolean.class, boolean.class, boolean.class, boolean.class,
                    int.class, String.class);
        }
    }

    static Method runningAppStopTarget(Class<?> am) throws NoSuchMethodException {
        try {
            return method(am, "stopAppForUserInternal", void.class, String.class, int.class, int.class, int.class);
        } catch (NoSuchMethodException legacy) {
            return method(am, "stopAppForUserInternal", void.class, String.class, int.class);
        }
    }

    private static Object inStop(Hooks.Chain chain, StartupControl.Kind kind, int uid, int pid) throws Throwable {
        var previous = explicit.get();
        explicit.set(new ExplicitStop(kind, uid, pid));
        try { return chain.proceed(); }
        finally { if (previous == null) explicit.remove(); else explicit.set(previous); }
    }
}
