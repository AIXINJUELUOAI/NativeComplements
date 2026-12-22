package dev.local.sunwindowdemo.features.background;

import android.content.ComponentName;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.os.IBinder;
import android.os.IInterface;
import android.os.Process;
import dev.local.sunwindowdemo.features.background.StartupControl.Identity;
import dev.local.sunwindowdemo.features.background.StartupControl.Mode;
import dev.local.sunwindowdemo.features.background.StartupControl.Origin;
import dev.local.sunwindowdemo.features.background.StartupControl.Path;
import dev.local.sunwindowdemo.hook.bridge.Hooks;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

import static dev.local.sunwindowdemo.features.background.BackgroundHost.*;

/** CDM selects the services synchronously; each connector job attempts its bind on a handler. */
final class StartupCompanionAccess {
    static final String PERMISSION = "android.permission.BIND_COMPANION_DEVICE_SERVICE";
    private enum Cause {
        PRESENCE("COMPANION_PRESENCE", Origin.ASSOCIATED_WAKE),
        ACTION("COMPANION_ACTION", Origin.ACTIVE_SESSION),
        REBIND("COMPANION_REBIND", Origin.ASSOCIATED_WAKE),
        SECONDARY("COMPANION_SECONDARY", Origin.ASSOCIATED_WAKE);

        final String route;
        final Origin origin;
        Cause(String route, Origin origin) {
            this.route = route;
            this.origin = origin;
        }
    }

    private record Selection(int user, String pkg, Cause cause) {}
    private record Posting(Object connector, int user, ComponentName component, Cause cause) {}
    private record Destination(Identity app, String process) {}
    private record Dispatch(Posting posting, Identity app) {}

    // Visible to AM only while the verified connector job makes its synchronous native bind.
    private static final ThreadLocal<Posting> binding = new ThreadLocal<>();
    private static final Map<IBinder, Boolean> automaticConnections = Collections.synchronizedMap(new WeakHashMap<>());

    private final BackgroundHost host;
    private final Class<?> connector, packageManager;
    private final Field user, service, connecting, unbinding;
    private final Method component, primary, localService, packageInfo, completeExceptionally;
    private final ThreadLocal<Cause> source = new ThreadLocal<>();
    private final ThreadLocal<Selection> selection = new ThreadLocal<>();
    private final ThreadLocal<Posting> posting = new ThreadLocal<>();
    private final Map<Object, Dispatch> queued = Collections.synchronizedMap(new WeakHashMap<>());

    private StartupCompanionAccess(ClassLoader loader, BackgroundHost host, Class<?> implementation, Class<?> job)
            throws ReflectiveOperationException {
        this.host = host;
        connector = target(loader, "companion.devicepresence.CompanionServiceConnector");
        if (!implementation.isAssignableFrom(connector)) throw new NoSuchMethodException("companion connector");
        user = field(connector, "mUserId", int.class);
        component = method(connector, "getComponentName", ComponentName.class);
        primary = method(connector, "isPrimary", boolean.class);
        service = field(implementation, "mService", IInterface.class);
        connecting = field(implementation, "mBinding", boolean.class);
        unbinding = field(implementation, "mUnbinding", boolean.class);
        completeExceptionally = method(implementation, "completeExceptionally", void.class, job, Throwable.class);
        localService = method(target(loader, "LocalServices"), "getService", Object.class, Class.class);
        packageManager = type(loader, "android.content.pm.PackageManagerInternal");
        packageInfo = method(packageManager, "getPackageInfo", PackageInfo.class, String.class, long.class, int.class, int.class);
    }

    static void install(Hooks module, ClassLoader loader, BackgroundHost host) throws ReflectiveOperationException {
        var implementation = type(loader, "com.android.internal.infra.ServiceConnector$Impl");
        var job = type(loader, "com.android.internal.infra.ServiceConnector$Job");
        var future = type(loader, "com.android.internal.infra.AndroidFuture");
        var completion = type(loader, "com.android.internal.infra.ServiceConnector$Impl$CompletionAwareJob");
        var access = new StartupCompanionAccess(loader, host, implementation, job);
        var binder = target(loader, "companion.devicepresence.CompanionAppBinder");
        var presence = target(loader, "companion.devicepresence.DevicePresenceProcessor");
        var actions = target(loader, "companion.actionrequest.ActionRequestProcessor");
        var association = type(loader, "android.companion.AssociationInfo");
        var event = type(loader, "android.companion.DevicePresenceEvent");
        var request = type(loader, "android.companion.ActionRequest");
        var uuid = target(loader, "companion.devicepresence.ObservableUuid");
        var listener = target(loader, "companion.devicepresence.CompanionServiceConnector$Listener");
        Method presenceEvent = method(presence, "onDevicePresenceEvent", void.class, Set.class, int.class, event, boolean.class);
        Method uuidEvent = method(presence, "onDevicePresenceEventByUuid", void.class, uuid, int.class);
        Method observer = method(presence, "notifyAndExemptApp", void.class, int.class, association, String.class, int.class);
        Method removed = method(presence, "processNotifyAssociationRemoved", void.class, int.class, String.class,
                event, String.class, boolean.class);
        Method action = method(actions, "getServiceConnectorForAssociation", access.connector, association);
        Method select = method(binder, "bindCompanionApp", void.class, int.class, String.class, boolean.class, listener);
        Method rebind = method(binder, "onRebindingCompanionApplicationTimeout", void.class, int.class, String.class, access.connector);
        Method connect = method(implementation, "connect", future);
        Method enqueue = method(implementation, "enqueue", boolean.class, job);
        Method enqueueCompletion = method(implementation, "enqueue", void.class, completion);
        Method post = method(implementation, "post", future, type(loader, "com.android.internal.infra.ServiceConnector$VoidJob"));
        Method postForResult = method(implementation, "postForResult", completion, job);
        Method dispatch = method(implementation, "enqueueJobThread", void.class, job);
        Method appeared = method(access.connector, "postOnDeviceAppeared", void.class, association);
        Method disappeared = method(access.connector, "postOnDeviceDisappeared", void.class, association);
        Method notify = method(access.connector, "postOnDevicePresenceEvent", void.class, event);
        Method perform = method(access.connector, "postOnActionRequested", void.class, association, request);
        Method eventType = method(event, "getEvent", int.class);
        int associationRemoved = field(event, "EVENT_ASSOCIATION_REMOVED", int.class).getInt(null);
        for (Method edge : List.of(presenceEvent, uuidEvent, observer, removed, action, select, rebind, connect,
                appeared, disappeared, notify, perform, post, postForResult, enqueueCompletion, enqueue, dispatch,
                method(presence, "bindApplicationIfNeeded", void.class, int.class, String.class, boolean.class),
                method(presence, "notifyDevicePresenceEvent", void.class, int.class, String.class, String.class, event),
                method(presence, "legacyNotifyDevicePresenceEvent", void.class, association, boolean.class),
                method(actions, "postActionRequest", void.class, association, request))) {
            if (!module.deoptimize(edge)) throw new IllegalStateException("companion dispatch: " + edge.getName());
        }

        try (var group = module.group()) {
            for (Method entry : List.of(presenceEvent, uuidEvent, observer)) {
                hook(group, entry, chain -> scoped(chain, access.source, Cause.PRESENCE));
            }
            hook(group, removed, chain -> scoped(chain, access.source, null));
            hook(group, action, chain -> scoped(chain, access.source, Cause.ACTION));
            hook(group, select, access::select);
            hook(group, rebind, access::rebind);
            for (Method entry : List.of(appeared, disappeared)) {
                hook(group, entry, chain -> access.post(chain, Cause.PRESENCE));
            }
            hook(group, notify, chain -> access.post(chain,
                    (Integer) eventType.invoke(chain.getArg(0)) == associationRemoved ? null : Cause.PRESENCE));
            hook(group, perform, chain -> access.post(chain, Cause.ACTION));
            hook(group, enqueue, access::enqueue);
            hook(group, dispatch, access::dispatch);
            group.commit();
        }
    }

    private Object select(Hooks.Chain chain) throws Throwable {
        return scoped(chain, selection, new Selection((Integer) chain.getArg(0), (String) chain.getArg(1), source.get()));
    }

    private Object rebind(Hooks.Chain chain) throws Throwable {
        var current = posting(chain.getArg(2), Cause.REBIND);
        if (current == null || (Integer) chain.getArg(0) != current.user
                || !current.component.getPackageName().equals(chain.getArg(1))) return chain.proceed();
        return scoped(chain, posting, current);
    }

    private Posting posting(Object candidate, Cause cause) throws ReflectiveOperationException {
        if (!connector.isInstance(candidate)) return null;
        int target = user.getInt(candidate);
        if (host.startup.user(target) == null) return null;
        if (!(Boolean) primary.invoke(candidate)) cause = Cause.SECONDARY;
        if (cause == null) return null;
        var name = (ComponentName) component.invoke(candidate);
        return name == null ? null : new Posting(candidate, target, name, cause);
    }

    private Object post(Hooks.Chain chain, Cause cause) throws Throwable {
        return scoped(chain, posting, posting(chain.getThisObject(), cause));
    }

    private Object enqueue(Hooks.Chain chain) throws Throwable {
        var current = posting.get();
        var selected = selection.get();
        if (current == null && selected != null) {
            current = posting(chain.getThisObject(), selected.cause);
            if (current != null && (current.user != selected.user || !current.component.getPackageName().equals(selected.pkg)))
                current = null;
        }
        if (current == null || current.connector != chain.getThisObject()) return chain.proceed();
        Object job = chain.getArg(0);
        var target = destination(current);
        if (target == null) return chain.proceed();
        // enqueue(Job) posts this same native job object; package or connector alone cannot carry an action.
        queued.put(job, new Dispatch(current, target.app));
        boolean accepted = false;
        try {
            accepted = (Boolean) chain.proceed();
            return accepted;
        } finally {
            if (!accepted) queued.remove(job);
        }
    }

    private Object dispatch(Hooks.Chain chain) throws Throwable {
        Object connector = chain.getThisObject();
        if (!this.connector.isInstance(connector)) return chain.proceed();
        Object job = chain.getArg(0);
        var request = queued.remove(job);
        if (request == null || request.posting.connector != connector
                || unbinding.getBoolean(connector) || connecting.getBoolean(connector) || service.get(connector) != null) {
            return chain.proceed();
        }
        var current = request.posting;
        if (user.getInt(connector) != current.user || !current.component.equals(component.invoke(connector))) return chain.proceed();
        var target = destination(current);
        if (target == null) return chain.proceed();
        boolean stale = !request.app.equals(target.app);
        if (decide(current.component, target, current.cause, stale) == Mode.DENY) {
            // Use the connector's own failure completion before it offers the job to mQueue.
            // CDM's subscription stays registered so a later real action can submit its own job.
            completeExceptionally.invoke(connector, job, new IllegalStateException("Companion bind not admitted"));
            return null;
        }
        return scoped(chain, binding, current);
    }

    private PackageInfo packageInfo(String pkg, int user) throws ReflectiveOperationException {
        Object pm = localService.invoke(null, packageManager);
        return pm == null ? null : (PackageInfo) packageInfo.invoke(pm, pkg, (long) PackageManager.GET_SERVICES,
                Process.SYSTEM_UID, user);
    }

    private Destination destination(Posting posting) throws ReflectiveOperationException {
        var component = posting.component;
        var user = host.startup.user(posting.user);
        if (user == null) return null;
        var pkg = packageInfo(component.getPackageName(), posting.user);
        if (!BackgroundStore.startupEligible(pkg) || pkg.services == null
                || StartupUserAccess.userId(pkg.applicationInfo.uid) != posting.user
                || !component.getPackageName().equals(pkg.applicationInfo.packageName)) return null;
        for (ServiceInfo service : pkg.services) {
            if (component.getClassName().equals(service.name) && component.getPackageName().equals(service.packageName)
                    && PERMISSION.equals(service.permission) && service.processName != null
                    && (service.flags & ServiceInfo.FLAG_EXTERNAL_SERVICE) == 0) {
                var app = new Identity(pkg.applicationInfo.packageName, pkg.applicationInfo.uid, pkg.firstInstallTime, user);
                return new Destination(app, service.processName);
            }
        }
        return null;
    }

    private Mode decide(ComponentName component, Destination target, Cause cause, boolean stale) {
        boolean ready = host.startup.control.capability(Path.COMPANION_BIND) == StartupControl.Capability.READY;
        boolean available = host.startup.control.enabled(target.app.user());
        boolean rejectStale = stale && ready && available;
        var mode = rejectStale ? Mode.DENY : host.startup.control.launch(Path.COMPANION_BIND,
                target.app, component.flattenToString(), target.process, cause.origin);
        String result = rejectStale ? "BLOCKED_STALE" : switch (mode) {
            case DENY -> "BLOCKED_OFF";
            case ALLOW -> "ALLOWED_ON";
            case NATIVE -> ready && available ? "ALLOWED_NATIVE" : "ALLOWED_UNREADY";
        };
        try {
            // CDM's binder and the originating user's request may be on different threads.
            host.recordLaunch(cause.route, result, -1, target.app.pkg(), target.app.uid(),
                    component.flattenToShortString(), target.process, -1);
        } catch (RuntimeException ignored) { /* Diagnostic only. */ }
        return mode;
    }

    static Origin bindOrigin(ComponentName component, int user) {
        var current = binding.get();
        return current != null && current.user == user && current.component.equals(component) ? current.cause.origin : null;
    }

    static void connectionAccepted(IBinder connection, Origin origin) {
        if (origin == Origin.ASSOCIATED_WAKE) automaticConnections.put(connection, true);
        else automaticConnections.remove(connection);
    }

    static boolean automaticConnection(Object connection) { return automaticConnections.containsKey(connection); }

    private static <T> Object scoped(Hooks.Chain chain, ThreadLocal<T> scope, T value) throws Throwable {
        T previous = scope.get();
        if (value == null) scope.remove(); else scope.set(value);
        try { return chain.proceed(); }
        finally { if (previous == null) scope.remove(); else scope.set(previous); }
    }
}
