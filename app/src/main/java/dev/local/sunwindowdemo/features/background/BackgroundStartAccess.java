package dev.local.sunwindowdemo.features.background;

import android.app.ActivityOptions;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.ResolveInfo;
import android.os.Process;
import dev.local.sunwindowdemo.hook.bridge.Hooks;
import dev.local.sunwindowdemo.features.background.StartupControl.Path;
import java.util.WeakHashMap;

import static dev.local.sunwindowdemo.features.background.BackgroundHost.*;

/** Apply admission to resolved activities and receivers; journal native process starts. */
final class BackgroundStartAccess {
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

    }

    private BackgroundStartAccess() {}

    static void install(Hooks module, ClassLoader loader, BackgroundHost host) {
        try { installProcessJournal(module, loader, host); }
        catch (ReflectiveOperationException | RuntimeException | LinkageError failure) { host.unavailable("LAUNCH_JOURNAL", failure); }
        host.installPath(Path.ACTIVITY, "LAUNCH_ACTIVITY", () -> installActivityGate(module, loader, host));
        host.installPath(Path.BROADCAST, "LAUNCH_BROADCAST", () -> installBroadcastGate(module, loader, host));
        host.installPath(Path.PROVIDER, "LAUNCH_PROVIDER", () -> BackgroundProviderAccess.installAdmission(module, loader, host));
    }

    private static final class ActivityRequest {
        final Object starter, request;
        boolean checked;
        StartupControl.Identity opened;
        StartupControl.Stop packageStop, appStop, processStop;

        ActivityRequest(Object starter, Object request) {
            this.starter = starter;
            this.request = request;
        }
    }

    private static void installActivityGate(Hooks module, ClassLoader loader, BackgroundHost host)
            throws ReflectiveOperationException {
        var starter = target(loader, "wm.ActivityStarter");
        var request = target(loader, "wm.ActivityStarter$Request");
        var atm = target(loader, "wm.ActivityTaskManagerService");
        var wp = target(loader, "wm.WindowProcessController");
        var mirror = target(loader, "wm.MirrorActiveUids");
        var firewall = target(loader, "firewall.IntentFirewall");
        var activityRecord = target(loader, "wm.ActivityRecord");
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
        var safeOptions = target(loader, "wm.SafeActivityOptions");
        var options = field(request, "activityOptions", safeOptions);
        var senderOptions = field(safeOptions, "mCallerOptions", ActivityOptions.class);
        var optionsUid = field(safeOptions, "mRealCallingUid", int.class);
        var optionsPid = field(safeOptions, "mRealCallingPid", int.class);
        var originalOptions = field(safeOptions, "mOriginalOptions", ActivityOptions.class);
        var originalUid = field(safeOptions, "mOriginalCallingUid", int.class);
        var originalPid = field(safeOptions, "mOriginalCallingPid", int.class);
        var sourceInfo = type(loader, "android.app.ActivityOptions$SourceInfo");
        var optionSource = method(ActivityOptions.class, "getSourceInfo", sourceInfo);
        var sourceType = field(sourceInfo, "type", int.class);
        int notification = field(sourceInfo, "TYPE_NOTIFICATION", int.class).getInt(null);
        int lockscreen = field(sourceInfo, "TYPE_LOCKSCREEN", int.class).getInt(null);
        var lastActivity = field(starter, "mLastStartActivityRecord", activityRecord);
        var lastPackage = field(activityRecord, "packageName", String.class);
        var lastProcess = field(activityRecord, "processName", String.class);
        var lastUid = method(activityRecord, "getUid", int.class);
        var activeUids = field(atm, "mActiveUids", mirror);
        var uidState = method(mirror, "getUidState", int.class, int.class);
        var findByThread = method(atm, "getProcessController", wp, thread);
        var findByPid = method(atm, "getProcessController", wp, int.class, int.class);
        var visible = method(wp, "hasVisibleActivities", boolean.class);
        var procState = method(wp, "getCurrentProcState", int.class);
        var procPid = method(wp, "getPid", int.class);
        var procInfo = field(wp, "mInfo", ApplicationInfo.class);
        var scope = new ThreadLocal<ActivityRequest>();
        var startSuccess = field(android.app.ActivityManager.class, "START_SUCCESS", int.class).getInt(null);
        var taskToFront = field(android.app.ActivityManager.class, "START_TASK_TO_FRONT", int.class).getInt(null);
        var toTop = field(android.app.ActivityManager.class, "START_DELIVERED_TO_TOP", int.class).getInt(null);
        if (!module.deoptimize(execute)) throw new IllegalStateException("activity dispatch");
        try (var group = module.group()) {
            hook(group, execute, chain -> {
                var previous = scope.get();
                var current = host.startupLive() ? new ActivityRequest(chain.getThisObject(), chain.getArg(0)) : null;
                scope.set(current);
                try {
                    Object result = chain.proceed();
                    if (current != null && current.opened != null && host.startupLive()
                            && ((Integer) result == startSuccess || (Integer) result == taskToFront || (Integer) result == toTop)) {
                        Object actual = lastActivity.get(current.starter);
                        if (actual != null && current.opened.pkg().equals(lastPackage.get(actual))
                                && lastUid.invoke(actual).equals(current.opened.uid())) {
                            host.startup.resume(current.packageStop);
                            host.startup.resume(current.appStop);
                            if (current.processStop != null && current.processStop.name().equals(lastProcess.get(actual))) {
                                host.startup.resume(current.processStop);
                            }
                        }
                    }
                    return result;
                }
                finally { if (previous == null) scope.remove(); else scope.set(previous); }
            });
            hook(group, check, chain -> {
                Object result = chain.proceed();
                var current = scope.get();
                if (current == null || current.checked) return result;
                // The second firewall check can be for an Intent's original creator, not this caller.
                current.checked = true;
                if (!Boolean.TRUE.equals(result)) return result;
                try {
                    int uid = (Integer) chain.getArg(1), pid = (Integer) chain.getArg(2);
                    var targetApp = (ApplicationInfo) chain.getArg(4);
                    Object req = current.request, service = manager.get(current.starter);
                    if (!host.startupManaged(targetApp) || chain.getThisObject() != ownedFirewall.get(service)
                            || !Thread.holdsLock(lock.get(service))) return result;
                    var activity = (ActivityInfo) aInfo.get(req);
                    if (activity == null || activity.applicationInfo != targetApp || activity.processName == null
                            || activity.name == null || !targetApp.packageName.equals(activity.packageName)) return result;
                    boolean forwarded = pendingIntent.get(req) != null;
                    int senderUid = realUid.getInt(req), senderPid = realPid.getInt(req);
                    var alarm = StartupScheduleAccess.alarmSource();
                    String component = new ComponentName(activity.packageName, activity.name).flattenToString();
                    boolean fromAlarm = forwarded && alarm != null && alarm.matches(uid, callerPackage.get(req))
                            && senderUid == Process.SYSTEM_UID && senderPid == Process.myPid();
                    if (!fromAlarm) {
                        if (!forwarded && (senderUid == 0 || senderUid == 2000 || host.recentsCaller(senderUid, senderPid))) {
                            rememberOpen(host, current, targetApp, activity.processName);
                            return result;
                        }
                        if (senderPid <= 1 || senderPid == Process.myPid()) return result;
                        Object callerThread = caller.get(req);
                        Object process;
                        if (forwarded) {
                            process = findByPid.invoke(service, senderPid, senderUid);
                        } else {
                            if (pid != senderPid || uid != senderUid || callerThread == null) return result;
                            process = findByThread.invoke(service, callerThread);
                        }
                        if (process == null || !procPid.invoke(process).equals(senderPid)) return result;
                        var source = (ApplicationInfo) procInfo.get(process);
                        if (source == null || source.uid != senderUid
                                || !forwarded && !source.packageName.equals(callerPackage.get(req))) return result;
                        if (forwarded && "com.android.systemui".equals(source.packageName)
                                && (source.flags & (ApplicationInfo.FLAG_SYSTEM | ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0) {
                            Object opts = options.get(req);
                            Object sender = null;
                            if (opts != null) {
                                if (optionsUid.getInt(opts) == senderUid && optionsPid.getInt(opts) == senderPid) {
                                    sender = senderOptions.get(opts);
                                } else if (originalUid.getInt(opts) == senderUid && originalPid.getInt(opts) == senderPid) {
                                    sender = originalOptions.get(opts);
                                }
                            }
                            Object info = sender == null ? null : optionSource.invoke(sender);
                            if (info != null && (sourceType.getInt(info) == notification || sourceType.getInt(info) == lockscreen)) {
                                rememberOpen(host, current, targetApp, activity.processName);
                            }
                            return result;
                        }
                        if (!Process.isApplicationUid(senderUid)) return result;
                        if (host.foreground(senderUid) || (Boolean) visible.invoke(process)
                                || (Integer) procState.invoke(process) <= 2
                                || (Integer) uidState.invoke(activeUids.get(service), senderUid) <= 2) {
                            rememberOpen(host, current, targetApp, activity.processName);
                            return result;
                        }
                    }
                    int sourceUid = fromAlarm ? alarm.schedulerUid() : senderUid;
                    if (fromAlarm) {
                        var origin = sourceUid == targetApp.uid ? StartupControl.Origin.SELF_START : StartupControl.Origin.ASSOCIATED_WAKE;
                        if (host.launch(Path.ACTIVITY, targetApp, component, activity.processName, origin) != StartupControl.Mode.DENY)
                            return result;
                    } else if (!host.blocksBackgroundStart(Path.ACTIVITY, sourceUid, targetApp, component, activity.processName)) {
                        return result;
                    }
                    try { host.recordLaunch(fromAlarm ? "ALARM" : "ACTIVITY", "BLOCKED_BACKGROUND", sourceUid, targetApp,
                         BackgroundStartAccess.componentName(component), activity.processName, -1); }
                    catch (RuntimeException ignored) { /* Diagnostic only. */ }
                    // ActivityStarter consumes firewall false as its own abort, including result/options cleanup.
                    return false;
                } catch (ReflectiveOperationException | RuntimeException ignored) { return result; }
            });
            group.commit();
        }
        host.launchEvent("ACTIVITY_READY");
    }

    private static void rememberOpen(BackgroundHost host, ActivityRequest current, ApplicationInfo target, String process) {
        var app = host.startup.target(target);
        if (app == null) return;
        current.opened = app;
        current.packageStop = host.startup.control.packageStop(app);
        current.appStop = host.startup.control.appStop(app);
        current.processStop = host.startup.control.processStop(app, process);
    }

    private static void installProcessJournal(Hooks module, ClassLoader loader, BackgroundHost host)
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
                if (host.startupLive() && proc != null && Boolean.TRUE.equals(pending.invoke(proc))) {
                    var info = (ApplicationInfo) app.get(proc);
                    if (host.startupManaged(info)) targetApp = info;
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

    private static void installBroadcastGate(Hooks module, ClassLoader loader, BackgroundHost host)
            throws ReflectiveOperationException {
        var queue = target(loader, "am.BroadcastProcessQueue");
        var record = target(loader, "am.BroadcastRecord");
        var ownerClass = target(loader, "am.BroadcastQueueImpl");
        var processClass = target(loader, "am.ProcessRecord");
        var state = target(loader, "am.psc.ProcessRecordInternal");
        var lockType = target(loader, "am.ActivityManagerGlobalLock");
        var amType = target(loader, "am.ActivityManagerService");
        var globalLock = field(amType, "mGlobalLock", lockType);
        var uidState = method(amType, "getUidProcessStateInnerLOSP", int.class, int.class);
        var appInfo = field(processClass, "info", ApplicationInfo.class);
        var uid = field(state, "uid", int.class);
        var name = field(state, "processName", String.class);
        var procState = method(state, "getCurProcState", int.class);
        var getPid = method(processClass, "getPid", int.class);
        var getActive = method(queue, "getActive", record);
        var getIndex = method(queue, "getActiveIndex", int.class);
        var currentApp = field(queue, "app", target(loader, "am.ProcessRecord"));
        var receivers = field(record, "receivers", java.util.List.class);
        var filter = target(loader, "am.BroadcastFilter");
        var listType = target(loader, "am.ReceiverList");
        var filterPackage = field(filter, "packageName", String.class);
        var filterUid = field(filter, "owningUid", int.class);
        var filterUser = field(filter, "owningUserId", int.class);
        var receiverList = field(filter, "receiverList", listType);
        var receiverProcess = field(listType, "app", target(loader, "am.ProcessRecord"));
        var intent = field(record, "intent", Intent.class);
        var calling = field(record, "callingUid", int.class);
        var real = field(record, "realCallingUid", int.class);
        var pid = field(record, "callingPid", int.class);
        var callerApp = field(record, "callerApp", processClass);
        var callerPackage = field(record, "callerPackage", String.class);
        var user = field(record, "userId", int.class);
        var enqueue = method(ownerClass, "enqueueBroadcastLocked", void.class, record);
        var schedule = method(ownerClass, "scheduleReceiverColdLocked", boolean.class, queue);
        var warm = method(ownerClass, "scheduleReceiverWarmLocked", boolean.class, queue);
        var skip = method(ownerClass, "shouldSkipReceiver", String.class, queue, record, int.class, Intent.class);
        if (!module.deoptimize(schedule) || !module.deoptimize(warm)) throw new IllegalStateException("receiver dispatch");
        var coldBroadcast = new ThreadLocal<Object>();
        record Source(int uid, boolean alarm) {}
        // Capture provenance before the real caller can exit or change visibility. The queue
        // retains this record through deferral, delivery-group replacement and ordered delivery.
        var backgroundRequests = new WeakHashMap<Object, Source>(); // AM lock
        try (var group = module.group()) {
            hook(group, enqueue, chain -> {
                Object am = host.manager();
                Object event = chain.getArg(0);
                if (am != null && Thread.holdsLock(globalLock.get(am))) {
                    int sender = real.getInt(event), creator = calling.getInt(event), callerPid = pid.getInt(event);
                    var alarm = StartupScheduleAccess.alarmSource();
                    Object caller = callerApp.get(event);
                    if (user.getInt(event) >= 0 && caller == null && callerPid == -1
                            && sender == Process.SYSTEM_UID && alarm != null && alarm.matches(creator, callerPackage.get(event))) {
                        backgroundRequests.putIfAbsent(event, new Source(alarm.schedulerUid(), true));
                    } else if (host.strictSignalsReady() && Process.isApplicationUid(sender) && !host.foreground(sender)
                            && (Integer) uidState.invoke(am, sender) > 2) {
                        // A native in-package dispatch carries the PendingIntent's real sender
                        // even when it is the creator itself. Its ProcessRecord is deliberately null.
                        if (caller == null && callerPid == -1 && callerPackage.get(event) != null
                                || caller != null && sender == creator && uid.getInt(caller) == sender
                                        && getPid.invoke(caller).equals(callerPid)
                                        && appInfo.get(caller) instanceof ApplicationInfo source
                                        && source.uid == sender && source.packageName.equals(callerPackage.get(event))) {
                            backgroundRequests.putIfAbsent(event, new Source(sender, false));
                        }
                    }
                }
                return chain.proceed();
            });
            hook(group, schedule, chain -> {
                Object previous = coldBroadcast.get();
                coldBroadcast.set(chain.getArg(0));
                try { return chain.proceed(); }
                finally { if (previous == null) coldBroadcast.remove(); else coldBroadcast.set(previous); }
            });
            hook(group, skip, chain -> {
                Object result = chain.proceed();
                Object q = chain.getArg(0), active = chain.getArg(1);
                int index = (Integer) chain.getArg(2);
                if (result != null || !host.startupLive()) return result;
                try {
                    if (active != getActive.invoke(q) || index != (Integer) getIndex.invoke(q)) return result;
                    var list = (java.util.List<?>) receivers.get(active);
                    Object value = list.get(index);
                    ApplicationInfo targetApp;
                    String component, processName;
                    boolean registered = filter.isInstance(value);
                    if (registered) {
                        Object process = receiverProcess.get(receiverList.get(value));
                        if (process == null || uid.getInt(process) != filterUid.getInt(value)) return result;
                        targetApp = (ApplicationInfo) appInfo.get(process);
                        if (!host.startupManaged(targetApp) || targetApp.uid != filterUid.getInt(value)
                                || StartupUserAccess.userId(targetApp.uid) != filterUser.getInt(value)
                                || !targetApp.packageName.equals(filterPackage.get(value))) return result;
                        component = null;
                        processName = (String) name.get(process);
                    } else {
                        if (!(value instanceof ResolveInfo resolved) || resolved.activityInfo == null) return result;
                        var receiver = resolved.activityInfo;
                        targetApp = receiver.applicationInfo;
                        if (!host.startupManaged(targetApp) || receiver.name == null
                                || !targetApp.packageName.equals(receiver.packageName)) return result;
                        component = new ComponentName(receiver.packageName, receiver.name).flattenToString();
                        processName = receiver.processName;
                    }
                    Object am = host.manager();
                    if (am == null || !Thread.holdsLock(globalLock.get(am))) return result;
                    int senderUid = calling.getInt(active), triggerUid = real.getInt(active);
                    int senderPid = pid.getInt(active), userId = user.getInt(active);
                    int targetUser = StartupUserAccess.userId(targetApp.uid);
                    if (userId != targetUser && userId != -1) return result;
                    String senderPackage = (String) callerPackage.get(active);
                    var original = (Intent) intent.get(active);
                    String action = original == null ? null : original.getAction();
                    var decision = StartupControl.Mode.NATIVE;
                    boolean cold = !registered && coldBroadcast.get() == q;
                    Object running = currentApp.get(q);
                    boolean waking = cold || running != null && uid.getInt(running) == targetApp.uid
                            && (Integer) procState.invoke(running) > 2 && !host.foreground(targetApp.uid);
                    Source source = backgroundRequests.get(active);
                    if (waking && source != null) {
                        decision = broadcastDecision(host, source.uid, targetApp, component, processName);
                    } else if (waking && !registered && senderUid == triggerUid && senderUid == Process.SYSTEM_UID
                            && senderPid == Process.myPid() && (senderPackage == null || "android".equals(senderPackage))
                            && systemBackgroundBroadcast(action)) {
                        decision = broadcastDecision(host, targetApp.uid, targetApp, component, processName);
                    }
                    String route = source != null && source.alarm ? "ALARM" : broadcastRoute(action);
                    String reason = switch (decision) {
                        case NATIVE -> "ALLOWED_NATIVE";
                        case ALLOW -> "ALLOWED_ON";
                        case DENY -> cold && source != null && source.uid != targetApp.uid ? "BLOCKED_COLD" : "BLOCKED_OFF";
                    };
                    try { host.recordLaunch(route, reason, source == null ? triggerUid : source.uid, targetApp, component, processName, -1); }
                    catch (RuntimeException ignored) { /* Diagnostic only. */ }
                    return StartupExecution.launch(decision, () -> result, "NativeComplements: background broadcast");
                } catch (ReflectiveOperationException | RuntimeException ignored) { return result; }
            });
            group.commit();
        }
        host.launchEvent("BROADCAST_READY");
    }

    private static StartupControl.Mode broadcastDecision(BackgroundHost host, int source, ApplicationInfo target,
            String component, String process) {
        var event = source == target.uid ? StartupControl.Origin.SELF_START : StartupControl.Origin.ASSOCIATED_WAKE;
        return host.launch(Path.BROADCAST, target, component, process, event);
    }

    static String broadcastRoute(String action) {
        if (action == null) return "BROADCAST";
        return switch (action) {
            case Intent.ACTION_TIME_CHANGED, Intent.ACTION_TIMEZONE_CHANGED, Intent.ACTION_DATE_CHANGED,
                 Intent.ACTION_LOCALE_CHANGED -> "BROADCAST_TIME";
            case "android.appwidget.action.APPWIDGET_UPDATE", "android.appwidget.action.APPWIDGET_ENABLED",
                 "android.appwidget.action.APPWIDGET_RESTORED" -> "BROADCAST_WIDGET";
            case Intent.ACTION_PACKAGE_ADDED, Intent.ACTION_PACKAGE_REPLACED, Intent.ACTION_PACKAGE_REMOVED,
                 Intent.ACTION_MY_PACKAGE_REPLACED, Intent.ACTION_EXTERNAL_APPLICATIONS_AVAILABLE,
                 Intent.ACTION_EXTERNAL_APPLICATIONS_UNAVAILABLE -> "BROADCAST_PACKAGE";
            case Intent.ACTION_POWER_CONNECTED, Intent.ACTION_POWER_DISCONNECTED, Intent.ACTION_BATTERY_LOW,
                 Intent.ACTION_BATTERY_OKAY, Intent.ACTION_DEVICE_STORAGE_LOW, Intent.ACTION_DEVICE_STORAGE_OK,
                 "android.net.conn.CONNECTIVITY_CHANGE" -> "BROADCAST_STATE";
            default -> "BROADCAST";
        };
    }

    static boolean systemBackgroundBroadcast(String action) {
        // A system sender alone can also be relaying a user's action. Only automatic lifecycle routes qualify.
        String route = broadcastRoute(action);
        return "BROADCAST_TIME".equals(route) || "BROADCAST_STATE".equals(route)
                || "BROADCAST_PACKAGE".equals(route) || Intent.ACTION_USER_UNLOCKED.equals(action);
    }

}
