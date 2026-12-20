package dev.local.sunwindowdemo.features.background;

import dev.local.sunwindowdemo.hook.bridge.Hooks;
import android.Manifest;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.ApplicationInfo;
import android.content.pm.ServiceInfo;
import android.os.Binder;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Process;
import android.service.notification.NotificationListenerService;
import android.util.ArrayMap;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static dev.local.sunwindowdemo.features.background.BackgroundHost.*;

/** Observe the resolved bind, then use Android's ordinary unsuccessful-bind path before bring-up. */
final class BackgroundBindAccess {
    private static final String ACCOUNT_ACTION = "android.accounts.AccountAuthenticator";
    private static final String COMPANION_ACTION = "android.companion.CompanionDeviceService";
    private static final String COMPANION_PERMISSION = "android.permission.BIND_COMPANION_DEVICE_SERVICE";
    private static final int INTENT_SENDER_SERVICE = 4;
    private static final int INTENT_SENDER_FOREGROUND_SERVICE = 5;
    private static final long ORDINARY_FLAGS = Context.BIND_AUTO_CREATE | Context.BIND_NOT_FOREGROUND
        | Context.BIND_WAIVE_PRIORITY | Context.BIND_NOT_PERCEPTIBLE;
    // Hidden Context flag; the archived JobServiceContext uses this for ordinary jobs.
    private static final long NOT_APP_COMPONENT_USAGE = 0x8000L;
    private static final long REGULAR_JOB_FLAGS = Context.BIND_AUTO_CREATE | Context.BIND_NOT_FOREGROUND
        | Context.BIND_NOT_PERCEPTIBLE | NOT_APP_COMPONENT_USAGE;
    private static final class Bind {
        final Object services, caller, intent;
        final int uid, pid, automaticSource;
        final String pkg;
        final boolean start, noActivityToken;
        final long flags;
        boolean lookedUp;
        StartupControl.Stop explicitResume;

        Bind(Object services, Object caller, Object intent, int uid, int pid, String pkg,
                  boolean noActivityToken, long flags, boolean start, int automaticSource) {
            this.services = services;
            this.caller = caller;
            this.intent = intent;
            this.uid = uid;
            this.pid = pid;
            this.pkg = pkg;
            this.noActivityToken = noActivityToken;
            this.flags = flags;
            this.start = start;
            this.automaticSource = automaticSource;
        }
    }

    private final BackgroundHost host;
    private record SyncRequest(String route, int uid, String pkg, int source) {}
    private final ThreadLocal<Bind> current = new ThreadLocal<>();
    private final ThreadLocal<SyncRequest> sync = new ThreadLocal<>();
    private record PendingService(int creator, String pkg, int sender) {}
    private final ThreadLocal<PendingService> pendingService = new ThreadLocal<>();
    private record CompanionBind(ComponentName component, boolean primary) {}
    private final ThreadLocal<CompanionBind> companionBind = new ThreadLocal<>();
    // True for primary, false for secondary. An unobserved connector has no entry. AM lock.
    private static final Map<Object, Boolean> companionRoles = new java.util.WeakHashMap<>();
    private final AtomicInteger blocked = new AtomicInteger(32), observed = new AtomicInteger(32), system = new AtomicInteger(24);
    private final Method bind, lookup, findCaller, pid, isKilled, uidState,
         serviceUid, serviceHost, windowProcess, visibleActivities, isThreadReady;
    private final Field am, globalLock, record, targetApp, targetUser, targetProcess,
         serviceInfo, definingUid, definingPackage, sandboxService, callerUid, callerApp,
         bindings, bindingApps, received, requested, rebind;

    private BackgroundBindAccess(ClassLoader loader, BackgroundHost host) throws ReflectiveOperationException {
        this.host = host;
        var services = target(loader, "am.ActiveServices");
        var manager = target(loader, "am.ActivityManagerService");
        var lock = target(loader, "am.ActivityManagerGlobalLock");
        var process = target(loader, "am.ProcessRecord");
        var processState = target(loader, "am.psc.ProcessRecordInternal");
        var service = target(loader, "am.ServiceRecord");
        var result = target(loader, "am.ActiveServices$ServiceLookupResult");
        var thread = type(loader, "android.app.IApplicationThread");
        var connection = type(loader, "android.app.IServiceConnection");
        Class<?>[] base = {thread, IBinder.class, Intent.class, String.class, connection, long.class,
            String.class, boolean.class, int.class, String.class, thread, String.class, int.class};
        Class<?>[] extended = java.util.Arrays.copyOf(base, base.length + 2);
        extended[base.length] = extended[base.length + 1] = int.class;
        Method entry;
        try { entry = method(services, "bindServiceLocked", int.class, extended); }
        catch (NoSuchMethodException missing) { entry = method(services, "bindServiceLocked", int.class, base); }
        bind = entry;
        lookup = method(services, "retrieveServiceLocked", result, Intent.class, String.class, boolean.class,
            int.class, String.class, String.class, String.class, int.class, int.class, int.class,
            boolean.class, boolean.class, boolean.class, boolean.class,
            type(loader, "android.app.ForegroundServiceDelegationOptions"), boolean.class, boolean.class, boolean.class);
        if (!processState.isAssignableFrom(process)) {
            throw new NoSuchMethodException("process / UID state controller");
        }
        am = field(services, "mAm", manager);
        globalLock = field(manager, "mGlobalLock", lock);
        record = field(result, "record", service);
        targetApp = field(service, "appInfo", ApplicationInfo.class);
        targetUser = field(service, "userId", int.class);
        targetProcess = field(service, "processName", String.class);
        serviceInfo = field(service, "serviceInfo", ServiceInfo.class);
        definingUid = field(service, "definingUid", int.class);
        definingPackage = field(service, "definingPackageName", String.class);
        var serviceState = target(loader, "am.psc.ServiceRecordInternal");
        if (!serviceState.isAssignableFrom(service)) throw new NoSuchFieldException("service state controller");
        sandboxService = field(serviceState, "isSdkSandbox", boolean.class);
        callerApp = field(process, "info", ApplicationInfo.class);
        callerUid = field(processState, "uid", int.class);
        findCaller = method(manager, "getRecordForAppLOSP", process, thread);
        pid = method(process, "getPid", int.class);
        isKilled = method(processState, "isKilled", boolean.class);
        isThreadReady = method(process, "isThreadReady", boolean.class);
        uidState = method(manager, "getUidProcessStateInnerLOSP", int.class, int.class);
        serviceUid = method(service, "getServiceUid", int.class);
        serviceHost = method(service, "getHostProcess", process);
        var window = target(loader, "wm.WindowProcessController");
        windowProcess = method(process, "getWindowProcessController", window);
        visibleActivities = method(window, "hasVisibleActivities", boolean.class);
        var intentBinding = target(loader, "am.IntentBindRecord");
        bindings = field(service, "bindings", ArrayMap.class);
        bindingApps = field(intentBinding, "apps", ArrayMap.class);
        received = field(intentBinding, "received", boolean.class);
        requested = field(intentBinding, "requested", boolean.class);
        rebind = field(intentBinding, "doRebind", boolean.class);
    }

    static void install(Hooks module, ClassLoader loader, BackgroundHost host)
            throws ReflectiveOperationException {
        var access = new BackgroundBindAccess(loader, host);
        boolean explicitCaller = access.bind.getParameterCount() == 15;
        if (!module.deoptimize(access.bind)) throw new IllegalStateException("service bind dispatch");
        try (var group = module.group()) {
            hook(group, access.bind, chain -> {
                int uid = Binder.getCallingUid(), pid = Binder.getCallingPid();
                long flags = (Long) chain.getArg(5);
                Bind request = host.startupLive()
                    && !(Boolean) chain.getArg(7) && (Integer) chain.getArg(12) == 0
                    && (!explicitCaller || (Integer) chain.getArg(13) == uid && (Integer) chain.getArg(14) == pid)
                    ? new Bind(chain.getThisObject(), chain.getArg(0), chain.getArg(2), uid, pid,
                          (String) chain.getArg(11), chain.getArg(1) == null, flags, false, -1) : null;
                return access.inRequest(chain, request);
            });
            hook(group, access.lookup, chain -> {
                Bind bind = access.current.get();
                int user = (Integer) chain.getArg(9);
                if (bind == null || bind.services != chain.getThisObject() || bind.lookedUp
                        || (bind.uid != Process.SYSTEM_UID && chain.getArg(0) != bind.intent)
                        || !java.util.Objects.equals(chain.getArg(6), bind.pkg)
                        || (Integer) chain.getArg(7) != bind.pid || (Integer) chain.getArg(8) != bind.uid
                        || user != 0 && !(user == -2 && bind.start && (bind.uid == 0 || bind.uid == 2000))
                        || !(Boolean) chain.getArg(10)
                        || chain.getArg(14) != null) return chain.proceed();
                bind.lookedUp = true;
                Object result = chain.proceed();
                try {
                    var decision = result != null && access.blocks(bind, result) ? StartupControl.Mode.DENY : StartupControl.Mode.NATIVE;
                    return StartupExecution.launch(decision, () -> result, null);
                }
                catch (ReflectiveOperationException | RuntimeException failure) { return result; }
            });
            group.commit();
        }
        host.launchEvent("READY");
        try { access.installServiceStopDiagnostics(module, loader); }
        catch (ReflectiveOperationException | RuntimeException | LinkageError failure) { host.unavailable("SERVICE_STOP_DIAGNOSTICS", failure); }
        try { access.installStartService(module, loader); }
        catch (ReflectiveOperationException | RuntimeException | LinkageError failure) { host.unavailable("LAUNCH_START_SERVICE", failure); }
        try { access.installPendingServiceScope(module, loader); }
        catch (ReflectiveOperationException | RuntimeException | LinkageError failure) { host.unavailable("LAUNCH_PENDING_SERVICE", failure); }
        try { access.installSyncScopes(module, loader); }
        catch (ReflectiveOperationException | RuntimeException | LinkageError failure) { host.unavailable("LAUNCH_SYNC", failure); }
        try { access.installCompanionScope(module, loader); }
        catch (ReflectiveOperationException | RuntimeException | LinkageError failure) { host.unavailable("LAUNCH_COMPANION", failure); }
    }

    private void installCompanionScope(Hooks module, ClassLoader loader) throws ReflectiveOperationException {
        var connector = target(loader, "companion.devicepresence.CompanionServiceConnector");
        var implementation = type(loader, "com.android.internal.infra.ServiceConnector$Impl");
        var bind = method(implementation, "bindService", boolean.class, ServiceConnection.class);
        var enqueue = method(implementation, "enqueueJobThread", void.class,
                type(loader, "com.android.internal.infra.ServiceConnector$Job"));
        var user = field(connector, "mUserId", int.class);
        var component = method(connector, "getComponentName", ComponentName.class);
        var primary = method(connector, "isPrimary", boolean.class);
        if (!module.deoptimize(enqueue) || !module.deoptimize(bind)) throw new IllegalStateException("companion dispatch");
        hook(module, bind, chain -> {
            Object source = chain.getThisObject();
            if (!connector.isInstance(source) || user.getInt(source) != 0) return chain.proceed();
            var previous = companionBind.get();
            companionBind.set(new CompanionBind((ComponentName) component.invoke(source), (Boolean) primary.invoke(source)));
            try { return chain.proceed(); }
            finally { if (previous == null) companionBind.remove(); else companionBind.set(previous); }
        });
        host.launchEvent("COMPANION_READY");
    }

    static boolean isSecondaryCompanionBinding(Object service) {
        return Boolean.FALSE.equals(companionRoles.get(service));
    }

    private void installServiceStopDiagnostics(Hooks module, ClassLoader loader) throws ReflectiveOperationException {
        Class<?> service = target(loader, "am.ServiceRecord");
        Method stop = method(bind.getDeclaringClass(), "bringDownServiceLocked", void.class, service, boolean.class, int.class);
        Method bound = method(service, "hasAutoCreateConnections", boolean.class);
        AtomicInteger samples = new AtomicInteger(32);
        hook(module, stop, chain -> {
            try {
                Object record = chain.getArg(0);
                ApplicationInfo target = (ApplicationInfo) targetApp.get(record);
                Object app = serviceHost.invoke(record);
                if (host.startupLive() && host.startupManaged(target) && app != null
                        && (Boolean) bound.invoke(record) && BackgroundBootAccess.takeBootSample(samples)) {
                    int owner = target.uid, process = (Integer) pid.invoke(app), caller = Binder.getCallingUid();
                    boolean force = (Boolean) chain.getArg(1);
                    int reason = (Integer) chain.getArg(2);
                    String route = serviceStopRoute(Thread.currentThread().getStackTrace());
                    host.worker.post(() -> host.launchEvent("BOUND_SERVICE_STOP uid=" + owner + " pid=" + process
                        + " callerUid=" + caller + " force=" + force + " reason=" + reason + " route=" + route));
                }
            } catch (ReflectiveOperationException | RuntimeException ignored) { /* Observe only; keep native teardown. */ }
            return chain.proceed();
        });
        host.launchEvent("SERVICE_STOP_DIAGNOSTICS_READY");
    }

    static String serviceStopRoute(StackTraceElement[] stack) {
        for (StackTraceElement frame : stack) {
            if (!frame.getClassName().equals("com.android.server.am.ActiveServices")) continue;
            String method = frame.getMethodName();
            if (method.equals("killServicesLocked")) return "process_death";
            if (method.equals("stopInBackgroundLocked")) return "uid_idle";
            if (method.equals("stopServiceTokenLocked")) return "stop_self";
            if (method.equals("stopServiceLocked")) return "stop_service";
            if (method.equals("bringDownDisabledPackageServicesLocked")) return "package_stop";
        }
        return "other";
    }

    private void installSyncScopes(Hooks module, ClassLoader loader) throws ReflectiveOperationException {
        var manager = target(loader, "content.SyncManager");
        var handler = target(loader, "content.SyncManager$SyncHandler");
        var operation = target(loader, "content.SyncOperation");
        var dispatch = method(handler, "dispatchSyncOperation", boolean.class, operation);
        var reason = field(operation, "reason", int.class);
        var source = field(operation, "syncSource", int.class);
        var parent = field(operation, "sourcePeriodicId", int.class);
        var exemption = field(operation, "syncExemptionFlag", int.class);
        var owningUid = field(operation, "owningUid", int.class);
        var owningPkg = field(operation, "owningPackage", String.class);
        var endpointType = target(loader, "content.SyncStorageEngine$EndPoint");
        var endpoint = field(operation, "target", endpointType);
        var user = field(endpointType, "userId", int.class);
        var adapter = type(loader, "android.content.pm.RegisteredServicesCache$ServiceInfo");
        var adapterUid = field(adapter, "uid", int.class);
        var adapterComponent = field(adapter, "componentName", ComponentName.class);
        var probe = method(manager, "sendOnUnsyncableAccount", void.class, Context.class, adapter, int.class,
                target(loader, "content.SyncManager$OnReadyCallback"));
        var schedule = method(manager, "scheduleSync", void.class, type(loader, "android.accounts.Account"),
                int.class, int.class, String.class, Bundle.class, int.class, long.class, boolean.class,
                int.class, int.class, int.class, String.class);
        var probeReason = new ThreadLocal<Integer>();
        if (!module.deoptimize(schedule) || !module.deoptimize(probe)) throw new IllegalStateException("sync dispatch");
        try (var group = module.group()) {
            hook(group, dispatch, chain -> {
                Object op = chain.getArg(0);
                SyncRequest request = null;
                if (host.startupLive() && user.getInt(endpoint.get(op)) == 0) {
                    int why = reason.getInt(op);
                    String route = automaticSyncRoute(why, source.getInt(op), parent.getInt(op), exemption.getInt(op));
                    if (route != null) request = new SyncRequest(route, owningUid.getInt(op),
                            (String) owningPkg.get(op), why >= 0 ? why : Process.SYSTEM_UID);
                }
                return inSync(chain, request);
            });
            hook(group, schedule, chain -> {
                int why = (Integer) chain.getArg(2);
                var previous = probeReason.get();
                if (host.startupLive() && automaticSyncRoute(why, -1, -1, (Integer) chain.getArg(8)) != null
                        && (why < 0 || !host.foreground(why))) probeReason.set(why);
                else probeReason.remove();
                try { return chain.proceed(); }
                finally { if (previous == null) probeReason.remove(); else probeReason.set(previous); }
            });
            hook(group, probe, chain -> {
                Integer why = probeReason.get();
                if (why == null || (Integer) chain.getArg(2) != 0) return inSync(chain, null);
                Object detail = chain.getArg(1);
                var component = (ComponentName) adapterComponent.get(detail);
                return inSync(chain, new SyncRequest("SYNC_PROBE", adapterUid.getInt(detail),
                        component.getPackageName(), why >= 0 ? why : Process.SYSTEM_UID));
            });
            group.commit();
        }
        host.launchEvent("SYNC_READY");
    }

    private Object inSync(Hooks.Chain chain, SyncRequest request) throws Throwable {
        SyncRequest previous = sync.get();
        sync.set(request);
        try { return chain.proceed(); }
        finally { if (previous == null) sync.remove(); else sync.set(previous); }
    }

    static String automaticSyncRoute(int reason, int source, int parent, int exemption) {
        // The native reason and parent survive serialization and conversion to a one-off retry.
        // SOURCE_USER / manual extras are app-supplied. They do not prove foreground interaction.
        if (reason == -4 || source == 4 || parent >= 0) return "SYNC_PERIODIC";
        if (reason == -2 || reason == -3 || reason == -5 || source == 1) return "SYNC_AUTOMATIC";
        // ContentService gives the stronger promotion to top/bound-top requests. Without the
        // original interaction, keep those and the Settings-triggered native reasons native.
        return reason >= 10000 && reason < 100000 && exemption < 2 ? "SYNC_AUTOMATIC" : null;
    }

    private void installStartService(Hooks module, ClassLoader loader) throws ReflectiveOperationException {
        Class<?> thread = type(loader, "android.app.IApplicationThread");
        Class<?> privileges = type(loader, "android.app.BackgroundStartPrivileges");
        Method start = method(bind.getDeclaringClass(), "startServiceLocked", ComponentName.class, thread,
            Intent.class, String.class, int.class, int.class, boolean.class, String.class, String.class,
            int.class, privileges, boolean.class, int.class, String.class, String.class);
        if (!module.deoptimize(start)) throw new IllegalStateException("service start dispatch");
        hook(module, start, chain -> {
            Object caller = chain.getArg(0);
            int uid = (Integer) chain.getArg(4), pid = (Integer) chain.getArg(3);
            int user = (Integer) chain.getArg(8);
            String pkg = (String) chain.getArg(6);
            var source = StartupScheduleAccess.alarmSource();
            boolean alarm = caller == null && pid == -1 && source != null && source.matches(uid, pkg);
            var forwarded = pendingService.get();
            boolean forwardedDelivery = caller == null && pid == -1 && forwarded != null
                    && forwarded.creator == uid && forwarded.pkg.equals(pkg);
            int automaticSource = alarm ? source.schedulerUid() : forwardedDelivery ? forwarded.sender : -1;
            boolean shell = caller == null && (uid == 0 || uid == 2000);
            boolean knownCaller = caller != null && uid >= 10000 && uid < 100000
                    || shell || uid == Process.SYSTEM_UID && pid == Process.myPid() && "android".equals(pkg);
            Bind request = host.startupLive() && (automaticSource >= 0 || knownCaller)
                    && (user == 0 || shell && user == -2) && !(Boolean) chain.getArg(10) && chain.getArg(13) == null
                     ? new Bind(chain.getThisObject(), caller, chain.getArg(1), uid, pid, pkg, true, 0, true, automaticSource) : null;
            Object result = inRequest(chain, request);
            if (request != null && request.explicitResume != null && result instanceof ComponentName resolved
                    && request.explicitResume.name().equals(resolved.flattenToString())) {
                host.startup.resume(request.explicitResume);
            }
            return result;
        });
    }

    private void installPendingServiceScope(Hooks module, ClassLoader loader) throws ReflectiveOperationException {
        var pending = target(loader, "am.PendingIntentRecord");
        var keyType = target(loader, "am.PendingIntentRecord$Key");
        var key = field(pending, "key", keyType);
        var kindField = field(keyType, "type", int.class);
        var creator = field(pending, "uid", int.class);
        var pkg = method(pending, "getPackageName", String.class);
        var send = method(pending, "sendInner", int.class, type(loader, "android.app.IApplicationThread"), int.class,
                Intent.class, String.class, IBinder.class, type(loader, "android.content.IIntentReceiver"), String.class,
                IBinder.class, String.class, int.class, int.class, int.class, Bundle.class);
        hook(module, send, chain -> {
            PendingService previous = pendingService.get(), current = null;
            int sender = Binder.getCallingUid();
            if (host.startupLive() && host.strictSignalsReady() && sender >= 10000 && sender < 100000
                    && Binder.getCallingPid() > 1 && !host.foreground(sender)) {
                Object record = chain.getThisObject();
                int kind = kindField.getInt(key.get(record));
                if (kind == INTENT_SENDER_SERVICE || kind == INTENT_SENDER_FOREGROUND_SERVICE) {
                    String owner = (String) pkg.invoke(record);
                    if (owner != null) current = new PendingService(creator.getInt(record), owner, sender);
                }
            }
            if (current == null) pendingService.remove(); else pendingService.set(current);
            try { return chain.proceed(); }
            finally { if (previous == null) pendingService.remove(); else pendingService.set(previous); }
        });
    }

    private Object inRequest(Hooks.Chain chain, Bind request) throws Throwable {
        Bind previous = current.get();
        if (request == null) current.remove(); else current.set(request);
        try { return chain.proceed(); }
        finally { if (previous == null) current.remove(); else current.set(previous); }
    }

    private boolean blocks(Bind bind, Object result) throws ReflectiveOperationException {
        Object service = record.get(result);
        if (service == null || targetUser.getInt(service) != 0) return false;
        ApplicationInfo target = (ApplicationInfo) targetApp.get(service);
        if (target == null || !host.startupLive() || !host.startupManaged(target)
                || (Integer) serviceUid.invoke(service) != target.uid) return false;
        var detail = (ServiceInfo) serviceInfo.get(service);
        String name = (String) targetProcess.get(service);
        Object manager = am.get(bind.services);
        if (detail == null || name == null || !target.packageName.equals(detail.packageName)
                || definingUid.getInt(service) != target.uid || !target.packageName.equals(definingPackage.get(service))
                || (detail.flags & ServiceInfo.FLAG_EXTERNAL_SERVICE) != 0 || sandboxService.getBoolean(service)
                || manager != host.manager() || !Thread.holdsLock(globalLock.get(manager))) return false;
        if (detail.name == null || !(bind.intent instanceof Intent request)) return false;
        ComponentName component = new ComponentName(detail.packageName, detail.name);
        if (bind.start && bind.caller == null && (bind.uid == 0 || bind.uid == 2000)) {
            bind.explicitResume = host.startup.control.serviceStop(host.startup.target(target), component.flattenToString());
            return false;
        }
        Object existingHost = serviceHost.invoke(service);
        boolean cold = existingHost == null || !(Boolean) isThreadReady.invoke(existingHost);
        boolean wakes = bind.start || wakesService(bind, service, existingHost, request);
        String route = serviceRoute(bind.start, detail.permission, request.getAction());
        String decision;
        int source = bind.uid;
        var companion = companionBind.get();
        var syncRequest = sync.get();
        if ("COMPANION".equals(route) && companion != null && companion.component.equals(component)
                && bind.uid == Process.SYSTEM_UID && bind.pid == Process.myPid()
                && "android".equals(bind.pkg) && component.equals(request.getComponent())) {
            route = companion.primary ? "COMPANION_PRIMARY" : "COMPANION_SECONDARY";
            companionRoles.put(service, companion.primary);
            if (companion.primary) {
                var mode = host.launch(target, component.flattenToString(), name, StartupControl.Origin.ACTIVE_SESSION);
                decision = wakes && mode == StartupControl.Mode.DENY ? "BLOCKED_OFF" : "ALLOWED_ROLE";
            } else {
                decision = wakes ? requestDecision(source, target, component, name, "BLOCKED_OFF") : "ALLOWED_NATIVE";
            }
        } else if ("SYNC".equals(route) && syncRequest != null && syncRequest.uid == target.uid
                && target.packageName.equals(syncRequest.pkg) && bind.uid == Process.SYSTEM_UID && bind.pid == Process.myPid()
                && "android".equals(bind.pkg) && component.equals(request.getComponent())) {
            // startSync follows even if the binder was already published.
            route = syncRequest.route;
            source = syncRequest.source;
            decision = requestDecision(source, target, component, name, "BLOCKED_OFF");
        } else if (bind.automaticSource >= 0) {
            source = bind.automaticSource;
            if (StartupScheduleAccess.alarmSource() != null) route = "ALARM";
            decision = requestDecision(source, target, component, name, "BLOCKED_OFF");
        } else if ("NOTIFICATION_LISTENER".equals(route) && bind.uid == Process.SYSTEM_UID
                && bind.pid == Process.myPid() && "android".equals(bind.pkg) && component.equals(request.getComponent())
                && (bind.flags & Context.BIND_AUTO_CREATE) != 0) {
            // ManagedServices establishes a new listener connection even if onBind needn't run.
            decision = requestDecision(source, target, component, name, "BLOCKED_OFF");
        } else if (!wakes) {
            decision = "ALLOWED_NATIVE";
        } else if (bind.uid == Process.SYSTEM_UID) {
            decision = systemDecision(bind, request, component, route, detail, target, name);
        } else {
            decision = appDecision(bind, target, manager, cold, component, name);
        }
        try { host.recordLaunch(route, decision, source, target, component.flattenToShortString(), name, -1); }
        catch (RuntimeException ignored) { /* Diagnostic only. */ }
        boolean denied = decision.startsWith("BLOCKED_");
        note(denied ? blocked : bind.uid == Process.SYSTEM_UID ? system : observed, source, target.uid,
                bind.start ? "START_SERVICE" : "BIND", decision.toLowerCase(java.util.Locale.ROOT));
        return denied;
    }

    private boolean wakesService(Bind bind, Object service, Object app, Intent intent) throws ReflectiveOperationException {
        if (app == null || !(Boolean) isThreadReady.invoke(app)) return (bind.flags & Context.BIND_AUTO_CREATE) != 0;
        var binding = ((ArrayMap<?, ?>) bindings.get(service)).get(new Intent.FilterComparison(intent));
        if (binding == null) return true;
        if (received.getBoolean(binding)) {
            return rebind.getBoolean(binding) && ((ArrayMap<?, ?>) bindingApps.get(binding)).isEmpty();
        }
        return !requested.getBoolean(binding);
    }

    private String systemDecision(Bind bind, Intent request, ComponentName component, String route,
            ServiceInfo info, ApplicationInfo target, String processName) {
        if (bind.pid != Process.myPid() || !"android".equals(bind.pkg) || !component.equals(request.getComponent())) {
            return "ALLOWED_UNKNOWN";
        }
        if (!systemColdBind(route, info.permission, bind.noActivityToken, bind.flags, request.getFlags())) {
            return "NFC_HCE".equals(route) ? "ALLOWED_ROLE" : "ALLOWED_UNKNOWN";
        }
        return requestDecision(bind.uid, target, component, processName, "BLOCKED_OFF");
    }

    private String appDecision(Bind bind, ApplicationInfo target, Object manager, boolean cold,
                                ComponentName component, String processName)
            throws ReflectiveOperationException {
        if (bind.caller == null || bind.pid <= 0 || bind.pkg == null
                || bind.uid < 10000 || bind.uid >= 100000) return "ALLOWED_UNKNOWN";
        Object caller = findCaller.invoke(manager, bind.caller);
        if (caller == null || callerUid.getInt(caller) != bind.uid || (Integer) pid.invoke(caller) != bind.pid
                || (Boolean) isKilled.invoke(caller)) {
            return "ALLOWED_UNKNOWN";
        }
        var source = (ApplicationInfo) callerApp.get(caller);
        if (source == null || source.uid != bind.uid || !bind.pkg.equals(source.packageName)) return "ALLOWED_UNKNOWN";
        boolean self = source.uid == target.uid && source.packageName.equals(target.packageName);
        Object window = windowProcess.invoke(caller);
        if ((window != null && (Boolean) visibleActivities.invoke(window)) || host.foreground(bind.uid)
                || (Integer) uidState.invoke(manager, bind.uid) <= 2)
            return "ALLOWED_NATIVE";
        return requestDecision(source.uid, target, component, processName, cold && !self ? "BLOCKED_COLD" : "BLOCKED_OFF");
    }

    private String requestDecision(int source, ApplicationInfo target, ComponentName component, String processName, String denied) {
        var origin = source == target.uid ? StartupControl.Origin.SELF_START : StartupControl.Origin.ASSOCIATED_WAKE;
        return switch (host.launch(target, component.flattenToString(), processName, origin)) {
            case ALLOW -> "ALLOWED_ON";
            case DENY -> denied;
            case NATIVE -> "ALLOWED_NATIVE";
        };
    }

    static String serviceRoute(boolean start, String permission, String action) {
        if (!start && Manifest.permission.BIND_NOTIFICATION_LISTENER_SERVICE.equals(permission)
                && NotificationListenerService.SERVICE_INTERFACE.equals(action)) return "NOTIFICATION_LISTENER";
        if (!start && android.Manifest.permission.BIND_NFC_SERVICE.equals(permission)
                && android.nfc.cardemulation.HostApduService.SERVICE_INTERFACE.equals(action)) return "NFC_HCE";
        if (!start && COMPANION_PERMISSION.equals(permission) && COMPANION_ACTION.equals(action)) return "COMPANION";
        if ("android.permission.BIND_JOB_SERVICE".equals(permission)) return "JOB";
        if ("android.accounts.AccountAuthenticator".equals(action)
                || "android.permission.BIND_ACCOUNT_AUTHENTICATOR".equals(permission)) return "ACCOUNT";
        if ("android.content.SyncAdapter".equals(action)
                || "android.permission.BIND_SYNC_ADAPTER".equals(permission)) return "SYNC";
        return start ? "STARTED_SERVICE" : "BOUND_SERVICE";
    }

    static boolean systemColdBind(String route, String permission, boolean noActivityToken, long flags, int intentFlags) {
        if (!noActivityToken) return false;
        if ("NOTIFICATION_LISTENER".equals(route)) {
            return Manifest.permission.BIND_NOTIFICATION_LISTENER_SERVICE.equals(permission)
                    && (flags & Context.BIND_AUTO_CREATE) != 0;
        }
        if ((intentFlags & Intent.FLAG_FROM_BACKGROUND) == 0) return false;
        if ("JOB".equals(route)) return flags == REGULAR_JOB_FLAGS;
        if ("STARTED_SERVICE".equals(route)) return permission == null && flags == 0;
        return "BOUND_SERVICE".equals(route) && permission == null && (flags & Context.BIND_AUTO_CREATE) != 0
            && (flags & ~ORDINARY_FLAGS) == 0;
    }

    private void note(AtomicInteger samples, int caller, int target, String route, String result) {
        if (BackgroundBootAccess.takeBootSample(samples)) {
            host.worker.post(() -> host.launchEvent(route + " callerUid=" + caller + " targetUid=" + target + " result=" + result));
        }
    }
}
