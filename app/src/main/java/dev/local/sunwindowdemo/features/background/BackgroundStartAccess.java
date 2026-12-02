package dev.local.sunwindowdemo.features.background;

import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.ResolveInfo;
import android.os.Binder;
import android.os.IBinder;
import android.os.Process;
import io.github.libxposed.api.XposedModule;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.concurrent.atomic.AtomicInteger;

import static dev.local.sunwindowdemo.features.background.BackgroundHost.*;

/** Classify a native cold-start request by its HostingRecord, not by the process list after boot. */
final class BackgroundStartAccess {
    private static final int NONEXISTENT = 20;
    enum Route {
        BROADCAST, STARTED_SERVICE, BOUND_SERVICE, PROVIDER, ACTIVITY, OTHER;

        static Route of(String type) {
            if (type == null) return OTHER;
            return switch (type) {
                case "broadcast" -> BROADCAST;
                case "started-service" -> STARTED_SERVICE;
                case "service", "bound-service" -> BOUND_SERVICE;
                case "content provider" -> PROVIDER;
                case "activity", "top-activity", "next-top-activity", "next-activity", "pre-top-activity", "pre-activity",
                     "prestart-top-activity" -> ACTIVITY;
                default -> OTHER;
            };
        }

        boolean restrictable(String trigger) {
            // Only provider acquisitions have the null-holder failure contract at this process entry.
            return this == PROVIDER && "unknown".equals(trigger);
        }
    }

    private final BackgroundHost host;
    private final Field owner, globalLock, procLock, processList, appInfo, uid, nativeService;
    private final Method start, uidState, uidRecord, findProcess, procState, getThread, getPid, allowlisted,
        getType, getTrigger, getCallerUid, getCallerName, getHostingName, isPcc;
    private record ProviderCaller(Object thread, int uid, int pid, String pkg) {}
    private final ThreadLocal<ProviderCaller> directProvider = new ThreadLocal<>();
    private final ThreadLocal<Object> coldBroadcast = new ThreadLocal<>();
    private final AtomicInteger allowedSamples = new AtomicInteger(32), blockedSamples = new AtomicInteger(32);

    private BackgroundStartAccess(ClassLoader loader, BackgroundHost host) throws ReflectiveOperationException {
        this.host = host;
        var am = target(loader, "am.ActivityManagerService");
        var list = target(loader, "am.ProcessList");
        var process = target(loader, "am.ProcessRecord");
        var state = target(loader, "am.psc.ProcessRecordInternal");
        var hosting = target(loader, "am.HostingRecord");
        var lock = target(loader, "am.ActivityManagerGlobalLock");
        if (!state.isAssignableFrom(process)) throw new NoSuchFieldException("process state controller");
        start = method(list, "startProcessLocked", process, String.class, ApplicationInfo.class, boolean.class,
            int.class, hosting, int.class, boolean.class, boolean.class, int.class, boolean.class, int.class,
            String.class, String.class, String.class, String[].class, Runnable.class);
        owner = field(list, "mService", am);
        globalLock = field(am, "mGlobalLock", lock);
        procLock = field(am, "mProcLock", lock);
        processList = field(am, "mProcessList", list);
        appInfo = field(process, "info", ApplicationInfo.class);
        uid = field(state, "uid", int.class);
        uidState = method(am, "getUidProcessStateInnerLOSP", int.class, int.class);
        uidRecord = method(list, "getUidRecordLOSP", target(loader, "am.UidRecord"), int.class);
        findProcess = method(am, "getProcessRecordLocked", process, String.class, int.class);
        procState = method(state, "getCurProcState", int.class);
        getThread = method(process, "getThread", type(loader, "android.app.IApplicationThread"));
        getPid = method(process, "getPid", int.class);
        allowlisted = method(am, "isOnDeviceIdleAllowlistLOSP", boolean.class, int.class, boolean.class);
        getType = method(hosting, "getType", String.class);
        getTrigger = method(hosting, "getTriggerType", String.class);
        getCallerUid = method(hosting, "getCallerUid", int.class);
        getCallerName = method(hosting, "getCallerProcessName", String.class);
        getHostingName = method(hosting, "getName", String.class);
        isPcc = method(hosting, "isPcc", boolean.class);
        nativeService = field(hosting, "mIsNativeService", boolean.class);
    }

    static void install(XposedModule module, ClassLoader loader, BackgroundHost host) throws ReflectiveOperationException {
        try { installProcessJournal(module, loader, host); }
        catch (ReflectiveOperationException | RuntimeException failure) { host.unavailable("LAUNCH_JOURNAL", failure); }
        try { installActivityGate(module, loader, host); }
        catch (ReflectiveOperationException | RuntimeException failure) { host.unavailable("LAUNCH_ACTIVITY", failure); }
        var access = new BackgroundStartAccess(loader, host);
        try { access.installBroadcastGate(module, loader); }
        catch (ReflectiveOperationException | RuntimeException failure) { host.unavailable("LAUNCH_BROADCAST", failure); }
        var provider = access.installProviderScope(module, loader);
        try { hook(module, access.start, chain -> {
            if (host.coldPolicyReady()) {
                try {
                    if (access.blocks(chain.getThisObject(), (String) chain.getArg(0),
                            (ApplicationInfo) chain.getArg(1), chain.getArg(4), (Boolean) chain.getArg(7))) return null;
                } catch (ReflectiveOperationException | RuntimeException ignored) {
                    // Unknown host state is not a denial. Always invoke native exactly once.
                }
            }
            return chain.proceed();
        }); } catch (RuntimeException failure) { provider.unhook(); throw failure; }
        host.launchEvent("AUTOSTART_READY");
    }

    private io.github.libxposed.api.XposedInterface.HookHandle installProviderScope(XposedModule module, ClassLoader loader)
            throws ReflectiveOperationException {
        var helper = target(loader, "am.ContentProviderHelper");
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
        int pkgIndex = acquire.getParameterCount() - 4;
        return hook(module, acquire, chain -> {
            ProviderCaller previous = directProvider.get();
            int uid = Binder.getCallingUid(), pid = Binder.getCallingPid();
            Object caller = chain.getArg(0);
            directProvider.set(host.coldPolicyReady() && caller != null && chain.getArg(2) == null && uid >= 10000
                && uid < 100000 && pid > 1 ? new ProviderCaller(caller, uid, pid, (String) chain.getArg(pkgIndex)) : null);
            try { return chain.proceed(); }
            finally { if (previous == null) directProvider.remove(); else directProvider.set(previous); }
        });
    }

    private record ActivityRequest(Object starter, Object request) {}

    private static void installActivityGate(XposedModule module, ClassLoader loader, BackgroundHost host)
            throws ReflectiveOperationException {
        var starter = target(loader, "wm.ActivityStarter");
        var request = target(loader, "wm.ActivityStarter$Request");
        var atm = target(loader, "wm.ActivityTaskManagerService");
        var wp = target(loader, "wm.WindowProcessController");
        var mirror = target(loader, "wm.MirrorActiveUids");
        var firewall = target(loader, "firewall.IntentFirewall");
        var thread = type(loader, "android.app.IApplicationThread");
        var execute = method(starter, "executeRequest", int.class, request);
        var check = method(firewall, "checkStartActivity", boolean.class, Intent.class, int.class, int.class,
            String.class, ApplicationInfo.class);
        var manager = field(starter, "mService", atm);
        var lock = field(atm, "mGlobalLock", target(loader, "wm.WindowManagerGlobalLock"));
        var ownedFirewall = field(atm, "mIntentFirewall", firewall);
        var caller = field(request, "caller", thread);
        var realUid = field(request, "realCallingUid", int.class);
        var realPid = field(request, "realCallingPid", int.class);
        var callerPackage = field(request, "callingPackage", String.class);
        var pendingIntent = field(request, "originatingPendingIntent", target(loader, "am.PendingIntentRecord"));
        var aInfo = field(request, "activityInfo", ActivityInfo.class);
        var activeUids = field(atm, "mActiveUids", mirror);
        var uidState = method(mirror, "getUidState", int.class, int.class);
        var findByThread = method(atm, "getProcessController", wp, thread);
        var findByName = method(atm, "getProcessController", wp, String.class, int.class);
        var visible = method(wp, "hasVisibleActivities", boolean.class);
        var procState = method(wp, "getCurrentProcState", int.class);
        var procPid = method(wp, "getPid", int.class);
        var procInfo = field(wp, "mInfo", ApplicationInfo.class);
        var scope = new ThreadLocal<ActivityRequest>();
        var execution = hook(module, execute, chain -> {
            var previous = scope.get();
            scope.set(host.coldPolicyReady() ? new ActivityRequest(chain.getThisObject(), chain.getArg(0)) : null);
            try { return chain.proceed(); }
            finally { if (previous == null) scope.remove(); else scope.set(previous); }
        });
        try {
            hook(module, check, chain -> {
                Object result = chain.proceed();
                var current = scope.get();
                if (!Boolean.TRUE.equals(result) || current == null) return result;
                try {
                    int uid = (Integer) chain.getArg(1), pid = (Integer) chain.getArg(2);
                    var targetApp = (ApplicationInfo) chain.getArg(4);
                    Object req = current.request, service = manager.get(current.starter);
                    if (uid < 10000 || uid >= 100000 || pid <= 1 || host.rule(targetApp) == null
                            || pid != realPid.getInt(req) || uid != realUid.getInt(req) || pendingIntent.get(req) != null
                            || chain.getThisObject() != ownedFirewall.get(service) || !Thread.holdsLock(lock.get(service))) return result;
                    var activity = (ActivityInfo) aInfo.get(req);
                    if (activity == null || activity.applicationInfo != targetApp || activity.processName == null
                            || activity.name == null || !targetApp.packageName.equals(activity.packageName)) return result;
                    Object callerThread = caller.get(req), states = activeUids.get(service);
                    Object process = callerThread == null ? null : findByThread.invoke(service, callerThread);
                    if (process == null || !procPid.invoke(process).equals(pid) || (Boolean) visible.invoke(process)
                            || !BackgroundBindAccess.cached((Integer) procState.invoke(process))
                            || !BackgroundBindAccess.cached((Integer) uidState.invoke(states, uid))
                            || (Integer) uidState.invoke(states, targetApp.uid) != NONEXISTENT
                            || findByName.invoke(service, activity.processName, targetApp.uid) != null) return result;
                    var source = (ApplicationInfo) procInfo.get(process);
                    if (source == null || source.uid != uid || !source.packageName.equals(callerPackage.get(req))
                            || !host.blocksColdStart(source, targetApp)) return result;
                    try { host.recordLaunch("ACTIVITY", "BLOCKED_COLD", uid, targetApp,
                        new ComponentName(activity.packageName, activity.name).flattenToShortString(), activity.processName, -1); }
                    catch (RuntimeException ignored) { /* Diagnostic only. */ }
                    // ActivityStarter consumes firewall false as its own abort, including result/options cleanup.
                    return false;
                } catch (ReflectiveOperationException | RuntimeException ignored) { return result; }
            });
        } catch (RuntimeException failure) { execution.unhook(); throw failure; }
        host.launchEvent("ACTIVITY_READY");
    }

    private static void installProcessJournal(XposedModule module, ClassLoader loader, BackgroundHost host)
            throws ReflectiveOperationException {
        var list = target(loader, "am.ProcessList");
        var process = target(loader, "am.ProcessRecord");
        var hosting = target(loader, "am.HostingRecord");
        var started = method(list, "handleProcessStartedLocked", boolean.class, process,
            int.class, boolean.class, long.class, boolean.class);
        var pending = method(process, "isPendingStart", boolean.class);
        var getPid = method(process, "getPid", int.class);
        var getHosting = method(process, "getHostingRecord", hosting);
        var getType = method(hosting, "getType", String.class);
        var getTrigger = method(hosting, "getTriggerType", String.class);
        var getName = method(hosting, "getName", String.class);
        var getCaller = method(hosting, "getCallerUid", int.class);
        var app = field(process, "info", ApplicationInfo.class);
        var name = field(target(loader, "am.psc.ProcessRecordInternal"), "processName", String.class);
        hook(module, started, chain -> {
            Object proc = chain.getArg(0);
            ApplicationInfo targetApp = null;
            try {
                if (host.enabled() && proc != null && Boolean.TRUE.equals(pending.invoke(proc))) {
                    var info = (ApplicationInfo) app.get(proc);
                    if (host.rule(info) != null) targetApp = info;
                }
            } catch (ReflectiveOperationException | RuntimeException ignored) { /* Diagnostic only. */ }
            Object result = chain.proceed();
            if (targetApp != null && Boolean.TRUE.equals(result)) try {
                int pid = (Integer) chain.getArg(1);
                if (pid <= 0 || !getPid.invoke(proc).equals(pid)) return result;
                Object record = getHosting.invoke(proc);
                String type = record == null ? null : (String) getType.invoke(record);
                String trigger = record == null ? null : (String) getTrigger.invoke(record);
                String component = record == null ? null : componentName((String) getName.invoke(record));
                int caller = record == null ? -1 : (Integer) getCaller.invoke(record);
                host.recordLaunch("job".equals(trigger) ? "JOB" : Route.of(type).name(), "PROCESS_STARTED",
                    caller, targetApp, component, (String) name.get(proc), pid);
            } catch (ReflectiveOperationException | RuntimeException ignored) { /* Diagnostic only. */ }
            return result;
        });
        host.launchEvent("JOURNAL_READY");
    }

    static String componentName(String name) {
        if (name == null || name.length() > 512) return null;
        if (name.startsWith("{") && name.endsWith("}")) name = name.substring(1, name.length() - 1);
        ComponentName component = ComponentName.unflattenFromString(name);
        return component == null ? null : component.flattenToShortString();
    }

    private void installBroadcastGate(XposedModule module, ClassLoader loader) throws ReflectiveOperationException {
        var queue = target(loader, "am.BroadcastProcessQueue");
        var record = target(loader, "am.BroadcastRecord");
        var ownerClass = target(loader, "am.BroadcastQueueImpl");
        var getActive = method(queue, "getActive", record);
        var getIndex = method(queue, "getActiveIndex", int.class);
        var receivers = field(record, "receivers", java.util.List.class);
        var intent = field(record, "intent", Intent.class);
        var calling = field(record, "callingUid", int.class);
        var real = field(record, "realCallingUid", int.class);
        var interactive = field(record, "interactive", boolean.class);
        var ordered = field(record, "ordered", boolean.class);
        var sticky = field(record, "sticky", boolean.class);
        var resultTo = field(record, "resultTo", type(loader, "android.content.IIntentReceiver"));
        var pid = field(record, "callingPid", int.class);
        var callerApp = field(record, "callerApp", target(loader, "am.ProcessRecord"));
        var callerPackage = field(record, "callerPackage", String.class);
        Class<?> optionType = type(loader, "android.app.BroadcastOptions");
        var options = field(record, "options", optionType);
        var duration = method(optionType, "getTemporaryAppAllowlistDuration", long.class);
        var user = field(record, "userId", int.class);
        var privilegeType = type(loader, "android.app.BackgroundStartPrivileges");
        var privileges = field(record, "mBackgroundStartPrivileges", privilegeType);
        var none = field(privilegeType, "NONE", privilegeType).get(null);
        var schedule = method(ownerClass, "scheduleReceiverColdLocked", boolean.class, queue);
        var skip = method(ownerClass, "shouldSkipReceiver", String.class, queue, record, int.class, Intent.class);
        var scope = hook(module, schedule, chain -> {
            Object previous = coldBroadcast.get();
            coldBroadcast.set(chain.getArg(0));
            try { return chain.proceed(); }
            finally { if (previous == null) coldBroadcast.remove(); else coldBroadcast.set(previous); }
        });
        try {
            hook(module, skip, chain -> {
                Object result = chain.proceed();
                Object q = chain.getArg(0), active = chain.getArg(1);
                int index = (Integer) chain.getArg(2);
                if (result != null || coldBroadcast.get() != q || !host.coldPolicyReady()) return result;
                try {
                    if (active != getActive.invoke(q) || index != (Integer) getIndex.invoke(q)) return result;
                    var list = (java.util.List<?>) receivers.get(active);
                    if (!(list.get(index) instanceof ResolveInfo resolved) || resolved.activityInfo == null) return result;
                    var receiver = resolved.activityInfo;
                    var targetApp = receiver.applicationInfo;
                    var rule = host.rule(targetApp);
                    if (rule == null || receiver.name == null || !targetApp.packageName.equals(receiver.packageName)) return result;
                    Object am = host.manager();
                    if (am == null || !Thread.holdsLock(globalLock.get(am))) return result;
                    int senderUid = calling.getInt(active), senderPid = pid.getInt(active), userId = user.getInt(active);
                    String senderPackage = (String) callerPackage.get(active);
                    var original = (Intent) intent.get(active);
                    String action = original == null ? null : original.getAction();
                    Object opt = options.get(active);
                    String reason = "ALLOWED_NATIVE";
                    synchronized (procLock.get(am)) {
                        Object listOwner = processList.get(am);
                        if (!isCold(am, listOwner, receiver.processName, targetApp.uid)) return result;
                        if (senderUid != real.getInt(active) || interactive.getBoolean(active) || privileges.get(active) != none
                                || opt != null && (Long) duration.invoke(opt) > 0 || senderUid == targetApp.uid) {
                            reason = "ALLOWED_ROLE";
                        } else if (senderUid == Process.SYSTEM_UID && senderPid == Process.myPid()
                                && (senderPackage == null || "android".equals(senderPackage)) && (userId == 0 || userId == -1)) {
                            if (host.systemAutostartReady() && !ordered.getBoolean(active) && !sticky.getBoolean(active)
                                    && resultTo.get(active) == null && systemBackgroundBroadcast(action)
                                    && !host.protectsColdTarget(targetApp.uid)) {
                                reason = rule.autostart() ? "ALLOWED_ON" : "BLOCKED_OFF";
                            }
                        } else if (userId == 0 && opt == null) {
                            Object sender = callerApp.get(active);
                            if (sender != null && uid.getInt(sender) == senderUid && getPid.invoke(sender).equals(senderPid)
                                    && getThread.invoke(sender) != null && BackgroundBindAccess.cached((Integer) procState.invoke(sender))
                                    && BackgroundBindAccess.cached((Integer) uidState.invoke(am, senderUid))) {
                                var source = (ApplicationInfo) appInfo.get(sender);
                                if (source != null && source.uid == senderUid && source.packageName.equals(senderPackage)
                                        && host.blocksColdStart(source, targetApp)) reason = "BLOCKED_COLD";
                            }
                        }
                    }
                    String route = broadcastRoute(action);
                    boolean denied = reason.startsWith("BLOCKED_");
                    try { host.recordLaunch(route, reason, senderUid, targetApp,
                        new ComponentName(receiver.packageName, receiver.name).flattenToShortString(), receiver.processName, -1); }
                    catch (RuntimeException ignored) { /* Diagnostic only. */ }
                    return denied ? "NativeComplements: background cold broadcast" : result;
                } catch (ReflectiveOperationException | RuntimeException ignored) { return result; }
            });
        } catch (RuntimeException failure) { scope.unhook(); throw failure; }
        host.launchEvent("BROADCAST_READY");
    }

    static String broadcastRoute(String action) {
        if (action == null) return "BROADCAST";
        return switch (action) {
            case Intent.ACTION_TIME_CHANGED, Intent.ACTION_TIMEZONE_CHANGED, Intent.ACTION_DATE_CHANGED -> "BROADCAST_TIME";
            case "android.appwidget.action.APPWIDGET_UPDATE", "android.appwidget.action.APPWIDGET_ENABLED",
                 "android.appwidget.action.APPWIDGET_RESTORED" -> "BROADCAST_WIDGET";
            case Intent.ACTION_PACKAGE_ADDED, Intent.ACTION_PACKAGE_REPLACED, Intent.ACTION_PACKAGE_REMOVED,
                 Intent.ACTION_MY_PACKAGE_REPLACED, Intent.ACTION_EXTERNAL_APPLICATIONS_AVAILABLE -> "BROADCAST_PACKAGE";
            case Intent.ACTION_POWER_CONNECTED, Intent.ACTION_POWER_DISCONNECTED, Intent.ACTION_BATTERY_LOW,
                 Intent.ACTION_BATTERY_OKAY, "android.net.conn.CONNECTIVITY_CHANGE" -> "BROADCAST_STATE";
            default -> "BROADCAST";
        };
    }

    static boolean systemBackgroundBroadcast(String action) {
        // A system sender alone can also be relaying a user's action. Only automatic lifecycle routes qualify.
        String route = broadcastRoute(action);
        return "BROADCAST_TIME".equals(route) || "BROADCAST_STATE".equals(route);
    }

    private boolean isCold(Object am, Object list, String name, int targetUid) throws ReflectiveOperationException {
        return name != null && uidRecord.invoke(list, targetUid) == null
            && (Integer) uidState.invoke(am, targetUid) == NONEXISTENT && findProcess.invoke(am, name, targetUid) == null;
    }

    private boolean blocks(Object list, String name, ApplicationInfo targetApp, Object hosting, boolean isolated)
            throws ReflectiveOperationException {
        if (isolated || hosting == null || name == null || host.rule(targetApp) == null
                || (Boolean) isPcc.invoke(hosting) || nativeService.getBoolean(hosting)) return false;
        Route route = Route.of((String) getType.invoke(hosting));
        int sourceUid = (Integer) getCallerUid.invoke(hosting), targetUid = targetApp.uid;
        Object am = owner.get(list);
        if (am != host.manager() || am == null || !Thread.holdsLock(globalLock.get(am))) return false;
        synchronized (procLock.get(am)) {
            // Protect reuse, pending starts and pending-top launches, not just processes with a PID.
            if (!isCold(am, list, name, targetUid)) return false;
            boolean blocked = false;
            // Binder identity has been cleared for provider acquisition. The native HostingRecord preserves it.
            ProviderCaller request = directProvider.get();
            if (request != null && request.uid == sourceUid && sourceUid != targetUid
                    && route.restrictable((String) getTrigger.invoke(hosting))
                    && BackgroundBindAccess.cached((Integer) uidState.invoke(am, sourceUid))
                    && !(Boolean) allowlisted.invoke(am, sourceUid, true)
                    && !(Boolean) allowlisted.invoke(am, targetUid, true)) {
                String caller = (String) getCallerName.invoke(hosting);
                Object process = caller == null ? null : findProcess.invoke(am, caller, sourceUid);
                int pid = process == null ? -1 : (Integer) getPid.invoke(process);
                if (pid == request.pid && uid.getInt(process) == sourceUid
                        && request.thread.equals(getThread.invoke(process)) && BackgroundBindAccess.cached((Integer) procState.invoke(process))) {
                    var source = (ApplicationInfo) appInfo.get(process);
                    blocked = source != null && source.packageName.equals(request.pkg) && host.blocksColdStart(source, targetApp);
                }
            }
            if (blocked) try {
                host.recordLaunch(route.name(), "BLOCKED_COLD", sourceUid, targetApp,
                    componentName((String) getHostingName.invoke(hosting)), name, -1);
            } catch (ReflectiveOperationException | RuntimeException ignored) { /* Diagnostic only. */ }
            note(route, sourceUid, targetUid, blocked);
            return blocked;
        }
    }

    private void note(Route route, int source, int target, boolean blocked) {
        if (BackgroundBootAccess.takeBootSample(blocked ? blockedSamples : allowedSamples)) {
            host.worker.post(() -> host.launchEvent("AUTOSTART route=" + route + " sourceUid=" + source
                + " targetUid=" + target + " result=" + (blocked ? "blocked_cold" : "native")));
        }
    }
}
