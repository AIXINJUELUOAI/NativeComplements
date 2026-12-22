package dev.local.sunwindowdemo.features.background;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.ServiceInfo;
import android.os.Process;
import android.util.ArrayMap;
import dev.local.sunwindowdemo.hook.bridge.Hooks;
import dev.local.sunwindowdemo.features.background.StartupControl.Path;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import static dev.local.sunwindowdemo.features.background.BackgroundHost.*;

/** Apply policy to a restart that Android itself scheduled for a resolved service. */
final class StartupServiceRestartAccess {
    private static final int SERVICE_BIND_OOMADJ_POLICY_LEGACY = 0;
    private final BackgroundHost host;
    private final Field serviceApp, serviceName, serviceProcess, serviceInfo, serviceIntent, processUid;
    private final Method startRequested, serviceConnections, autoCreate, connectionClient, clientThread, clientKilled;

    private StartupServiceRestartAccess(ClassLoader loader, BackgroundHost host) throws ReflectiveOperationException {
        this.host = host;
        var service = target(loader, "am.ServiceRecord");
        var process = target(loader, "am.ProcessRecord");
        var processState = target(loader, "am.psc.ProcessRecordInternal");
        serviceApp = field(service, "appInfo", ApplicationInfo.class);
        serviceName = field(service, "name", ComponentName.class);
        serviceProcess = field(service, "processName", String.class);
        serviceInfo = field(service, "serviceInfo", ServiceInfo.class);
        serviceIntent = field(service, "intent", Intent.FilterComparison.class);
        processUid = field(processState, "uid", int.class);
        startRequested = method(target(loader, "am.psc.ServiceRecordInternal"), "isStartRequested", boolean.class);
        serviceConnections = method(service, "getConnections", ArrayMap.class);
        autoCreate = method(target(loader, "am.psc.ConnectionRecordInternal"), "hasFlag", boolean.class, int.class);
        connectionClient = method(target(loader, "am.ConnectionRecord"), "getClient", process);
        clientThread = method(process, "getThread", type(loader, "android.app.IApplicationThread"));
        clientKilled = method(processState, "isKilled", boolean.class);
    }

    static void install(Hooks module, ClassLoader loader, BackgroundHost host) throws ReflectiveOperationException {
        var access = new StartupServiceRestartAccess(loader, host);
        var active = target(loader, "am.ActiveServices");
        var service = access.serviceApp.getDeclaringClass();
        var restart = method(active, "scheduleServiceRestartLocked", boolean.class, service, boolean.class);
        var perform = method(active, "performServiceRestartLocked", void.class, service);
        var restarting = field(active, "mRestartingServices", ArrayList.class);
        var down = ServiceTeardownAccess.resolve(active, "bringDownServiceLocked", service);
        if (!module.deoptimize(method(active, "killServicesLocked", void.class, access.clientThread.getDeclaringClass(),
                boolean.class))) throw new IllegalStateException("service restart dispatch");
        try (var group = module.group()) {
            hook(group, restart, chain -> {
                // killServicesLocked interprets false as teardown; the immediate creation-error
                // path ignores it. Handle that path on entry to its native restarter.
                if (Boolean.TRUE.equals(chain.getArg(1)) && access.denied(chain.getArg(0))) return false;
                return chain.proceed();
            });
            hook(group, perform, chain -> {
                Object record = chain.getArg(0);
                if (!((ArrayList<?>) restarting.get(chain.getThisObject())).contains(record) || !access.denied(record)) {
                    return chain.proceed();
                }
                // Like the native app-idle rejection, a scheduled restart has no synchronous caller.
                ServiceTeardownAccess.bringDown(down, chain.getThisObject(), record, SERVICE_BIND_OOMADJ_POLICY_LEGACY,
                        -1, -1);
                return null;
            });
            group.commit();
        }
    }

    private boolean denied(Object record) throws ReflectiveOperationException {
        if (!host.startupLive()) return false;
        var app = (ApplicationInfo) serviceApp.get(record);
        var component = (ComponentName) serviceName.get(record);
        if (component == null || !host.startupManaged(app)) return false;
        String name = (String) serviceProcess.get(record);
        var decision = host.launch(Path.SERVICE_RESTART, app, component.flattenToString(), name, origin(record, app.uid));
        if (decision != StartupControl.Mode.DENY) return false;
        try {
            host.recordLaunch("SERVICE_RESTART", "BLOCKED_OFF", app.uid, app, component.flattenToShortString(), name, -1);
        } catch (RuntimeException ignored) { /* Diagnostic only. */ }
        return true;
    }

    private StartupControl.Origin origin(Object record, int ownerUid) throws ReflectiveOperationException {
        var declared = (ServiceInfo) serviceInfo.get(record);
        var bound = (Intent.FilterComparison) serviceIntent.get(record);
        if (declared == null || bound == null) return StartupControl.Origin.ACTIVE_SESSION;
        String route = BackgroundBindAccess.serviceRoute(false, declared.permission, bound.getIntent().getAction());
        boolean companion = "COMPANION".equals(route);
        boolean ownerInBackground = host.strictSignalsReady() && !host.foreground(ownerUid);
        if (!companion && !ownerInBackground) return StartupControl.Origin.ACTIVE_SESSION;
        boolean automatic = (Boolean) startRequested.invoke(record);
        boolean automaticCompanion = false;
        var connections = (ArrayMap<?, ?>) serviceConnections.invoke(record);
        for (int i = 0; i < connections.size(); i++) {
            for (Object connection : (ArrayList<?>) connections.valueAt(i)) {
                if (!(Boolean) autoCreate.invoke(connection, Context.BIND_AUTO_CREATE)) continue;
                Object client = connectionClient.invoke(connection);
                if (client == null) return StartupControl.Origin.ACTIVE_SESSION;
                int uid = processUid.getInt(client);
                if (companion && uid == Process.SYSTEM_UID
                        && StartupCompanionAccess.automaticConnection(connections.keyAt(i))) {
                    automaticCompanion = true;
                } else if (Process.isApplicationUid(uid)) {
                    if (clientThread.invoke(client) != null && !(Boolean) clientKilled.invoke(client)
                            && host.foreground(uid)) return StartupControl.Origin.ACTIVE_SESSION;
                    if (!ownerInBackground) return StartupControl.Origin.ACTIVE_SESSION;
                } else if (!"NOTIFICATION_LISTENER".equals(route)) {
                    // An account, wallet or accessory action can still own this service.
                    return StartupControl.Origin.ACTIVE_SESSION;
                }
                automatic = true;
            }
        }
        if (automaticCompanion) return StartupControl.Origin.ASSOCIATED_WAKE;
        if (!ownerInBackground) return StartupControl.Origin.ACTIVE_SESSION;
        return automatic ? StartupControl.Origin.SELF_START : StartupControl.Origin.ACTIVE_SESSION;
    }
}
