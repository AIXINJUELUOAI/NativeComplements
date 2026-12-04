package dev.local.sunwindowdemo.features.background;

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
import android.os.UserHandle;
import io.github.libxposed.api.XposedModule;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.concurrent.atomic.AtomicInteger;

import static dev.local.sunwindowdemo.features.background.BackgroundHost.*;

/** Observe the resolved bind, then use Android's ordinary unsuccessful-bind path before bring-up. */
final class BackgroundBindAccess {
    private static final int NONEXISTENT = 20;
    private static final String ACCOUNT_ACTION = "android.accounts.AccountAuthenticator";
    private static final long ORDINARY_FLAGS = Context.BIND_AUTO_CREATE | Context.BIND_NOT_FOREGROUND
        | Context.BIND_WAIVE_PRIORITY | Context.BIND_NOT_PERCEPTIBLE;
    // Hidden Context flag; the archived JobServiceContext uses this for ordinary jobs.
    private static final long NOT_APP_COMPONENT_USAGE = 0x8000L;
    private static final long REGULAR_JOB_FLAGS = Context.BIND_AUTO_CREATE | Context.BIND_NOT_FOREGROUND
        | Context.BIND_NOT_PERCEPTIBLE | NOT_APP_COMPONENT_USAGE;
    private static final int SPECIAL_SERVICE = ServiceInfo.FLAG_ISOLATED_PROCESS
        | ServiceInfo.FLAG_EXTERNAL_SERVICE | ServiceInfo.FLAG_USE_APP_ZYGOTE;
    private static final class Bind {
        final Object services, caller, intent;
        final int uid, pid;
        final String pkg;
        final boolean ordinary, start, noActivityToken;
        final long flags;
        boolean lookedUp;

        Bind(Object services, Object caller, Object intent, int uid, int pid, String pkg,
                boolean noActivityToken, long flags, boolean start) {
            this.services = services;
            this.caller = caller;
            this.intent = intent;
            this.uid = uid;
            this.pid = pid;
            this.pkg = pkg;
            this.noActivityToken = noActivityToken;
            this.flags = flags;
            this.ordinary = noActivityToken && (flags & ~ORDINARY_FLAGS) == 0;
            this.start = start;
        }
    }

    private final BackgroundHost host;
    private static final long SYNC_FLAGS = 0x15L;
    private enum SyncRoute { PERIODIC, OTHER, PROBE }
    private record SyncRequest(SyncRoute route, int uid, String pkg) {}
    private final ThreadLocal<Bind> current = new ThreadLocal<>();
    private final ThreadLocal<SyncRequest> sync = new ThreadLocal<>();
    private record AccountCall(String route, int uid, boolean expectsUi) {}
    private record AccountBind(Intent intent, AccountCall call, boolean expectsUi) {}
    private final ThreadLocal<AccountCall> accountCall = new ThreadLocal<>();
    private final ThreadLocal<AccountBind> accountBind = new ThreadLocal<>();
    private final AtomicInteger blocked = new AtomicInteger(32), observed = new AtomicInteger(32), system = new AtomicInteger(24);
    private final Method bind, lookup, findCaller, pid, callerState, uidRecord, uidState, findProcess,
        serviceUid, serviceHost, isolationHost, idleAllowlisted, windowProcess, visibleActivities;
    private final Field am, globalLock, procLock, processes, record, targetApp, targetUser, targetProcess,
        serviceInfo, sharedIsolation, nativeIsolation, sandboxService, callerUid, callerApp;

    private BackgroundBindAccess(ClassLoader loader, BackgroundHost host) throws ReflectiveOperationException {
        this.host = host;
        var services = target(loader, "am.ActiveServices");
        var manager = target(loader, "am.ActivityManagerService");
        var lock = target(loader, "am.ActivityManagerGlobalLock");
        var process = target(loader, "am.ProcessRecord");
        var processState = target(loader, "am.psc.ProcessRecordInternal");
        var uid = target(loader, "am.UidRecord");
        var processList = target(loader, "am.ProcessList");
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
        procLock = field(manager, "mProcLock", lock);
        processes = field(manager, "mProcessList", processList);
        record = field(result, "record", service);
        targetApp = field(service, "appInfo", ApplicationInfo.class);
        targetUser = field(service, "userId", int.class);
        targetProcess = field(service, "processName", String.class);
        serviceInfo = field(service, "serviceInfo", ServiceInfo.class);
        sharedIsolation = field(service, "inSharedIsolatedProcess", boolean.class);
        nativeIsolation = field(service, "mIsNativeIsolated", boolean.class);
        var serviceState = target(loader, "am.psc.ServiceRecordInternal");
        if (!serviceState.isAssignableFrom(service)) throw new NoSuchFieldException("service state controller");
        sandboxService = field(serviceState, "isSdkSandbox", boolean.class);
        callerApp = field(process, "info", ApplicationInfo.class);
        callerUid = field(processState, "uid", int.class);
        findCaller = method(manager, "getRecordForAppLOSP", process, thread);
        pid = method(process, "getPid", int.class);
        callerState = method(processState, "getCurProcState", int.class);
        uidRecord = method(processList, "getUidRecordLOSP", uid, int.class);
        uidState = method(manager, "getUidProcessStateInnerLOSP", int.class, int.class);
        findProcess = method(manager, "getProcessRecordLocked", process, String.class, int.class);
        serviceUid = method(service, "getServiceUid", int.class);
        serviceHost = method(service, "getHostProcess", process);
        isolationHost = method(service, "getIsolationHostProcess", process);
        idleAllowlisted = method(manager, "isOnDeviceIdleAllowlistLOSP", boolean.class, int.class, boolean.class);
        var window = target(loader, "wm.WindowProcessController");
        windowProcess = method(process, "getWindowProcessController", window);
        visibleActivities = method(window, "hasVisibleActivities", boolean.class);
    }

    static void install(XposedModule module, ClassLoader loader, BackgroundHost host)
            throws ReflectiveOperationException {
        var access = new BackgroundBindAccess(loader, host);
        boolean explicitCaller = access.bind.getParameterCount() == 15;
        var outer = hook(module, access.bind, chain -> {
            int uid = Binder.getCallingUid(), pid = Binder.getCallingPid();
            long flags = (Long) chain.getArg(5);
            Bind request = host.coldPolicyReady() && (flags & Context.BIND_AUTO_CREATE) != 0
                && !(Boolean) chain.getArg(7) && chain.getArg(9) == null && (Integer) chain.getArg(12) == 0
                && (!explicitCaller || (Integer) chain.getArg(13) == uid && (Integer) chain.getArg(14) == pid)
                ? new Bind(chain.getThisObject(), chain.getArg(0), chain.getArg(2), uid, pid,
                    (String) chain.getArg(11), chain.getArg(1) == null, flags, false) : null;
            return access.inRequest(chain, request);
        });
        try {
            hook(module, access.lookup, chain -> {
                Bind bind = access.current.get();
                if (bind == null || bind.services != chain.getThisObject() || bind.lookedUp
                        || (bind.uid != Process.SYSTEM_UID && chain.getArg(0) != bind.intent)
                        || !java.util.Objects.equals(chain.getArg(6), bind.pkg)
                        || (Integer) chain.getArg(7) != bind.pid || (Integer) chain.getArg(8) != bind.uid
                        || (Integer) chain.getArg(9) != 0 || !(Boolean) chain.getArg(10)
                        || chain.getArg(14) != null) return chain.proceed();
                bind.lookedUp = true;
                Object result = chain.proceed();
                try { return result != null && access.blocks(bind, result) ? null : result; }
                catch (ReflectiveOperationException | RuntimeException failure) { return result; }
            });
        } catch (RuntimeException failure) {
            outer.unhook();
            throw failure;
        }
        host.launchEvent("READY");
        try { access.installServiceStopDiagnostics(module, loader); }
        catch (ReflectiveOperationException | RuntimeException failure) { host.unavailable("SERVICE_STOP_DIAGNOSTICS", failure); }
        try { access.installStartService(module, loader); }
        catch (ReflectiveOperationException | RuntimeException failure) { host.unavailable("LAUNCH_START_SERVICE", failure); }
        try { access.installSyncScopes(module, loader); }
        catch (ReflectiveOperationException | RuntimeException failure) { host.unavailable("LAUNCH_SYNC", failure); }
        try { access.installAccountPolicy(module, loader); }
        catch (ReflectiveOperationException | RuntimeException failure) { host.unavailable("LAUNCH_ACCOUNT_DIAGNOSTICS", failure); }
    }

    private void installServiceStopDiagnostics(XposedModule module, ClassLoader loader) throws ReflectiveOperationException {
        Class<?> service = target(loader, "am.ServiceRecord");
        Method stop = method(bind.getDeclaringClass(), "bringDownServiceLocked", void.class, service, boolean.class, int.class);
        Method bound = method(service, "hasAutoCreateConnections", boolean.class);
        AtomicInteger samples = new AtomicInteger(32);
        hook(module, stop, chain -> {
            try {
                Object record = chain.getArg(0);
                ApplicationInfo target = (ApplicationInfo) targetApp.get(record);
                Object app = serviceHost.invoke(record);
                if (host.enabled() && target != null && host.rule(target) != null && app != null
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

    private void installAccountPolicy(XposedModule module, ClassLoader loader) throws ReflectiveOperationException {
        var manager = target(loader, "accounts.AccountManagerService");
        var session = target(loader, "accounts.AccountManagerService$Session");
        var expectedUi = field(session, "mExpectActivityLaunch", boolean.class);
        var response = type(loader, "android.accounts.IAccountManagerResponse");
        var account = type(loader, "android.accounts.Account");
        Method token = method(manager, "getAuthToken", void.class, response, account, String.class, boolean.class, boolean.class, Bundle.class);
        Method features = method(manager, "hasFeatures", void.class, response, account, String[].class, int.class, String.class);
        Method accounts = method(manager, "getAccountsByFeatures", void.class, response, String.class, String[].class, String.class);
        Method add = method(manager, "addAccount", void.class, response, String.class, String.class,
            String[].class, boolean.class, Bundle.class);
        Method addAsUser = method(manager, "addAccountAsUser", void.class, response, String.class, String.class,
            String[].class, boolean.class, Bundle.class, int.class);
        Method addSession = method(manager, "startAddAccountSession", void.class, response, String.class, String.class,
            String[].class, boolean.class, Bundle.class);
        var contextBind = method(type(loader, "android.app.ContextImpl"), "bindServiceAsUser", boolean.class,
            Intent.class, ServiceConnection.class, Context.BindServiceFlags.class, UserHandle.class);
        var hooks = new java.util.ArrayList<io.github.libxposed.api.XposedInterface.HookHandle>();
        try {
            for (Method entry : new Method[]{token, features, accounts, add, addAsUser, addSession}) {
                hooks.add(hook(module, entry, chain -> {
                    AccountCall previous = accountCall.get();
                    int uid = previous == null ? Binder.getCallingUid() : previous.uid;
                    boolean adding = entry == add || entry == addAsUser || entry == addSession;
                    boolean interactive = adding ? (Boolean) chain.getArg(4)
                        : entry == token && ((Boolean) chain.getArg(3) || (Boolean) chain.getArg(4));
                    interactive |= previous != null && previous.expectsUi;
                    String route = adding ? "ACCOUNT_ADD" : entry == token ? "ACCOUNT_TOKEN" : "ACCOUNT_FEATURES";
                    // Capture Binder identity before the native entry clears it. Never trust Bundle caller fields.
                    accountCall.set(new AccountCall(route, uid, interactive));
                    try { return chain.proceed(); }
                    finally { if (previous == null) accountCall.remove(); else accountCall.set(previous); }
                }));
            }
            hooks.add(hook(module, contextBind, chain -> {
                Object connection = chain.getArg(1);
                if (!(chain.getArg(0) instanceof Intent intent) || !session.isInstance(connection)
                        || !ACCOUNT_ACTION.equals(intent.getAction()) || intent.getComponent() == null) return chain.proceed();
                AccountBind previous = accountBind.get();
                try {
                    AccountCall call = accountCall.get();
                    accountBind.set(new AccountBind(intent, call, expectedUi.getBoolean(connection)
                        || call != null && call.expectsUi));
                } catch (ReflectiveOperationException | RuntimeException ignored) { accountBind.remove(); }
                try { return chain.proceed(); }
                finally { if (previous == null) accountBind.remove(); else accountBind.set(previous); }
            }));
        } catch (RuntimeException failure) {
            for (var handle : hooks) handle.unhook();
            throw failure;
        }
        host.launchEvent("ACCOUNT_POLICY_READY");
    }

    private void installSyncScopes(XposedModule module, ClassLoader loader) throws ReflectiveOperationException {
        var handler = target(loader, "content.SyncManager$SyncHandler");
        var operation = target(loader, "content.SyncOperation");
        var dispatch = method(handler, "dispatchSyncOperation", boolean.class, operation);
        var reason = field(operation, "reason", int.class);
        var source = field(operation, "syncSource", int.class);
        var periodic = field(operation, "isPeriodic", boolean.class);
        var parent = field(operation, "sourcePeriodicId", int.class);
        var retries = field(operation, "retries", int.class);
        var exemption = field(operation, "syncExemptionFlag", int.class);
        var expediteFallback = field(operation, "scheduleEjAsRegularJob", boolean.class);
        var owningUid = field(operation, "owningUid", int.class);
        var owningPkg = field(operation, "owningPackage", String.class);
        var endpointType = target(loader, "content.SyncStorageEngine$EndPoint");
        var endpoint = field(operation, "target", endpointType);
        var user = field(endpointType, "userId", int.class);
        var extras = method(operation, "getClonedExtras", Bundle.class);
        var expedited = method(operation, "isExpedited", boolean.class);
        var expeditedJob = method(operation, "isScheduledAsExpeditedJob", boolean.class);
        var init = method(operation, "isInitialization", boolean.class);
        var probe = method(target(loader, "content.SyncManager"), "sendOnUnsyncableAccount", void.class, Context.class,
            type(loader, "android.content.pm.RegisteredServicesCache$ServiceInfo"), int.class,
            target(loader, "content.SyncManager$OnReadyCallback"));
        var dispatchHook = hook(module, dispatch, chain -> {
            Object op = chain.getArg(0);
            SyncRequest request = null;
            try {
                boolean automatic = host.coldPolicyReady() && user.getInt(endpoint.get(op)) == 0
                    && periodicSync(periodic.getBoolean(op), reason.getInt(op), source.getInt(op), parent.getInt(op),
                        retries.getInt(op), exemption.getInt(op), expediteFallback.getBoolean(op)
                            || (Boolean) expedited.invoke(op) || (Boolean) expeditedJob.invoke(op) || (Boolean) init.invoke(op),
                        (Bundle) extras.invoke(op));
                request = new SyncRequest(automatic ? SyncRoute.PERIODIC : SyncRoute.OTHER,
                    owningUid.getInt(op), (String) owningPkg.get(op));
            } catch (ReflectiveOperationException | RuntimeException ignored) { /* Preserve native dispatch. */ }
            return inSync(chain, request);
        });
        try { hook(module, probe, chain -> inSync(chain, new SyncRequest(SyncRoute.PROBE, -1, null))); }
        catch (RuntimeException failure) { dispatchHook.unhook(); throw failure; }
        host.launchEvent("SYNC_READY");
    }

    private Object inSync(io.github.libxposed.api.XposedInterface.Chain chain, SyncRequest request) throws Throwable {
        SyncRequest previous = sync.get();
        sync.set(request);
        try { return chain.proceed(); }
        finally { if (previous == null) sync.remove(); else sync.set(previous); }
    }

    static boolean periodicSync(boolean periodic, int reason, int source, int parent, int retries,
            int exemption, boolean protectedRequest, Bundle extras) {
        // One-time operations with different reasons can merge. Only a native recurring run is unambiguous.
        return periodic && reason == -4 && source == 4 && parent == -1 && retries == 0 && exemption == 0
            && !protectedRequest && extras != null && !extras.getBoolean("force") && !extras.getBoolean("ignore_settings")
            && !extras.getBoolean("ignore_backoff") && !extras.getBoolean("upload");
    }

    private void installStartService(XposedModule module, ClassLoader loader) throws ReflectiveOperationException {
        Class<?> thread = type(loader, "android.app.IApplicationThread");
        Class<?> privileges = type(loader, "android.app.BackgroundStartPrivileges");
        Object noPrivileges = field(privileges, "NONE", privileges).get(null);
        Method start = method(bind.getDeclaringClass(), "startServiceLocked", ComponentName.class, thread,
            Intent.class, String.class, int.class, int.class, boolean.class, String.class, String.class,
            int.class, privileges, boolean.class, int.class, String.class, String.class);
        hook(module, start, chain -> {
            Object caller = chain.getArg(0);
            int uid = (Integer) chain.getArg(4), pid = (Integer) chain.getArg(3);
            boolean knownCaller = caller != null && uid >= 10000 && uid < 100000
                || uid == Process.SYSTEM_UID && pid == Process.myPid() && "android".equals(chain.getArg(6));
            Bind request = host.coldPolicyReady() && knownCaller
                && !(Boolean) chain.getArg(5) && (Integer) chain.getArg(8) == 0
                && chain.getArg(9) == noPrivileges && !(Boolean) chain.getArg(10)
                ? new Bind(chain.getThisObject(), caller, chain.getArg(1), uid, pid, (String) chain.getArg(6), true, 0, true) : null;
            return inRequest(chain, request);
        });
    }

    private Object inRequest(io.github.libxposed.api.XposedInterface.Chain chain, Bind request) throws Throwable {
        Bind previous = current.get();
        if (request == null) current.remove(); else current.set(request);
        try { return chain.proceed(); }
        finally { if (previous == null) current.remove(); else current.set(previous); }
    }

    private boolean blocks(Bind bind, Object result) throws ReflectiveOperationException {
        Object service = record.get(result);
        if (service == null || targetUser.getInt(service) != 0) return false;
        ApplicationInfo target = (ApplicationInfo) targetApp.get(service);
        if (target == null || !host.coldPolicyReady() || host.rule(target) == null
                || target.uid == bind.uid || (Integer) serviceUid.invoke(service) != target.uid) return false;
        var detail = (ServiceInfo) serviceInfo.get(service);
        String name = (String) targetProcess.get(service);
        Object manager = am.get(bind.services);
        if (detail == null || name == null || !target.packageName.equals(detail.packageName)
                || (detail.flags & SPECIAL_SERVICE) != 0 || sharedIsolation.getBoolean(service)
                || nativeIsolation.getBoolean(service) || sandboxService.getBoolean(service)
                || manager != host.manager() || !Thread.holdsLock(globalLock.get(manager))) return false;
        synchronized (procLock.get(manager)) {
            Object list = processes.get(manager);
            boolean cold = uidRecord.invoke(list, target.uid) == null && (Integer) uidState.invoke(manager, target.uid) == NONEXISTENT
                && serviceHost.invoke(service) == null && isolationHost.invoke(service) == null
                && findProcess.invoke(manager, name, target.uid) == null;
            if (detail.name == null || !(bind.intent instanceof Intent request)) return false;
            ComponentName component = new ComponentName(detail.packageName, detail.name);
            String route = serviceRoute(bind.start, detail.permission, request.getAction());
            if ("ACCOUNT".equals(route) && !bind.start && bind.uid == Process.SYSTEM_UID && bind.pid == Process.myPid()
                    && "android".equals(bind.pkg) && component.equals(request.getComponent())
                    && ACCOUNT_ACTION.equals(request.getAction())) {
                return accountRequest(request, target, component, name, cold);
            }
            if (!cold && bind.uid == Process.SYSTEM_UID) return false;
            var operation = sync.get();
            if ("SYNC".equals(route) && operation != null) {
                if (operation.route == SyncRoute.PROBE) route = "SYNC_PROBE";
                else if (operation.route == SyncRoute.PERIODIC && operation.uid == target.uid
                        && target.packageName.equals(operation.pkg)) route = "SYNC_PERIODIC";
            }
            String reason = bind.uid == Process.SYSTEM_UID
                ? systemDecision(bind, request, component, route, detail, target, manager)
                : detail.permission == null ? appDecision(bind, target, manager, list, cold) : "ALLOWED_ROLE";
            try {
                host.recordLaunch(route, reason, bind.uid, target, component.flattenToShortString(), name, -1);
            } catch (RuntimeException ignored) { /* Diagnostic only. */ }
            boolean denied = "BLOCKED_OFF".equals(reason) || "BLOCKED_COLD".equals(reason) || "BLOCKED_BACKGROUND".equals(reason);
            note(denied ? blocked : bind.uid == Process.SYSTEM_UID ? system : observed, bind.uid, target.uid,
                bind.start ? "START_SERVICE" : "BIND", reason.toLowerCase(java.util.Locale.ROOT));
            return denied;
        }
    }

    private boolean accountRequest(Intent request, ApplicationInfo target, ComponentName component, String process,
            boolean cold) {
        var scope = accountBind.get();
        if (scope != null && scope.intent != request) scope = null;
        if (scope != null) accountBind.remove(); // Join only the matching synchronous bind, once.
        var origin = scope == null ? null : scope.call;
        String reason = origin == null ? "ALLOWED_UNKNOWN"
            : host.accountDecision(origin.uid, target, origin.route, scope.expectsUi);
        try {
            host.recordLaunch(origin == null ? !cold ? "ACCOUNT_WARM" : "ACCOUNT_UNKNOWN" : origin.route,
                reason, origin == null ? -1 : origin.uid, target, component.flattenToShortString(), process, -1);
        } catch (RuntimeException ignored) { /* Diagnostics never change the decision. */ }
        // retrieveServiceLocked's null result follows native bind failure and Session.onError/close.
        return "BLOCKED_OFF".equals(reason) || "BLOCKED_ACCOUNT_RATE".equals(reason);
    }

    private String systemDecision(Bind bind, Intent request, ComponentName component, String route,
            ServiceInfo info, ApplicationInfo target, Object manager) throws ReflectiveOperationException {
        if (bind.pid != Process.myPid() || !"android".equals(bind.pkg) || !component.equals(request.getComponent())) {
            return "ALLOWED_UNKNOWN";
        }
        if (!systemColdBind(route, info.permission, bind.noActivityToken, bind.flags, request.getFlags())) {
            return "ALLOWED_ROLE";
        }
        if (!host.systemAutostartReady()) return "ALLOWED_NATIVE";
        var rule = host.rule(target);
        if (rule == null) return "ALLOWED_UNKNOWN";
        if (rule.autostart()) return "ALLOWED_ON";
        if (host.protectsColdTarget(target.uid) || (Boolean) idleAllowlisted.invoke(manager, target.uid, false)) {
            return "ALLOWED_NATIVE";
        }
        return "BLOCKED_OFF";
    }

    private String appDecision(Bind bind, ApplicationInfo target, Object manager, Object list, boolean cold)
            throws ReflectiveOperationException {
        if (!bind.ordinary || bind.caller == null || bind.pid <= 0 || bind.pkg == null
                || bind.uid < 10000 || bind.uid >= 100000) return "ALLOWED_ROLE";
        Object caller = findCaller.invoke(manager, bind.caller);
        if (caller == null || callerUid.getInt(caller) != bind.uid || (Integer) pid.invoke(caller) != bind.pid) {
            return "ALLOWED_UNKNOWN";
        }
        var source = (ApplicationInfo) callerApp.get(caller);
        if (source == null || source.uid != bind.uid || !bind.pkg.equals(source.packageName)) return "ALLOWED_UNKNOWN";
        Object window = windowProcess.invoke(caller);
        if (uidRecord.invoke(list, bind.uid) == null || window == null || (Boolean) visibleActivities.invoke(window)
                || !cached((Integer) callerState.invoke(caller)) || !cached((Integer) uidState.invoke(manager, bind.uid))
                || (Boolean) idleAllowlisted.invoke(manager, target.uid, false)
                || (Boolean) idleAllowlisted.invoke(manager, bind.uid, false)) return "ALLOWED_NATIVE";
        if (host.blocksColdStart(source, target)) return cold ? "BLOCKED_COLD" : "BLOCKED_BACKGROUND";
        return "ALLOWED_NATIVE";
    }

    static String serviceRoute(boolean start, String permission, String action) {
        if ("android.permission.BIND_JOB_SERVICE".equals(permission)) return "JOB";
        if ("android.accounts.AccountAuthenticator".equals(action)
                || "android.permission.BIND_ACCOUNT_AUTHENTICATOR".equals(permission)) return "ACCOUNT";
        if ("android.content.SyncAdapter".equals(action)
                || "android.permission.BIND_SYNC_ADAPTER".equals(permission)) return "SYNC";
        return start ? "STARTED_SERVICE" : "BOUND_SERVICE";
    }

    static boolean systemColdBind(String route, String permission, boolean noActivityToken, long flags, int intentFlags) {
        if (!noActivityToken) return false;
        if ("SYNC_PERIODIC".equals(route)) return flags == SYNC_FLAGS
            && (permission == null || "android.permission.BIND_SYNC_ADAPTER".equals(permission));
        if ((intentFlags & Intent.FLAG_FROM_BACKGROUND) == 0) return false;
        if ("JOB".equals(route)) return flags == REGULAR_JOB_FLAGS;
        if ("STARTED_SERVICE".equals(route)) return permission == null && flags == 0;
        return "BOUND_SERVICE".equals(route) && permission == null && (flags & Context.BIND_AUTO_CREATE) != 0
            && (flags & ~ORDINARY_FLAGS) == 0;
    }

    static boolean cached(int state) { return state >= 16 && state <= 19; }

    private void note(AtomicInteger samples, int caller, int target, String route, String result) {
        if (BackgroundBootAccess.takeBootSample(samples)) {
            host.worker.post(() -> host.launchEvent(route + " callerUid=" + caller + " targetUid=" + target + " result=" + result));
        }
    }
}
