package dev.local.sunwindowdemo.features.background;

import android.app.Notification;
import android.content.ComponentName;
import android.content.pm.ApplicationInfo;
import dev.local.sunwindowdemo.hook.bridge.Hooks;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.function.Consumer;
import static dev.local.sunwindowdemo.features.background.BackgroundHost.*;

/** Keep the native FGS quota ledger; defer its callbacks only for the authorized service generation. */
final class StartupServiceTimeoutAccess {
    private record Service(StartupControl.Identity app, String component, String process,
                           long startSequence, int serviceType, int startId) {}
    private record Deferred(Service service, Method callback) {}

    private StartupServiceTimeoutAccess() {}

    static Consumer<Set<Integer>> install(Hooks module, ClassLoader loader, BackgroundHost host)
            throws ReflectiveOperationException {
        var active = target(loader, "am.ActiveServices");
        var manager = target(loader, "am.ActivityManagerService");
        var record = target(loader, "am.ServiceRecord");
        var base = target(loader, "am.psc.ServiceRecordInternal");
        var proc = target(loader, "am.ProcessRecord");
        var am = field(active, "mAm", manager);
        var amLock = field(manager, "mGlobalLock", target(loader, "am.ActivityManagerGlobalLock"));
        var services = field(manager, "mServices", active);
        var info = field(record, "appInfo", ApplicationInfo.class);
        var name = field(record, "name", ComponentName.class);
        var processName = field(record, "processName", String.class);
        var process = method(record, "getHostProcess", proc);
        var sequence = method(proc, "getStartSeq", long.class);
        var startId = method(record, "getLastStartId", int.class);
        var isForeground = method(base, "isForeground", boolean.class);
        var type = method(base, "getForegroundServiceType", int.class);
        var promote = method(active, "setServiceForegroundInnerLocked", void.class, record, int.class,
                Notification.class, int.class, int.class, int.class, boolean.class);
        var lastExpiration = method(target(loader, "am.ServiceRecord$TimeLimitedFgsInfo"), "getTimeLimitExceededAt", long.class);
        var timeout = method(active, "onFgsTimeout", void.class, record);
        var crash = method(active, "onFgsCrashTimeout", void.class, record);
        var stopped = method(active, "maybeStopFgsTimeoutLocked", void.class, record);
        var updated = method(active, "maybeUpdateFgsTrackingLocked", void.class, record, int.class);
        var promotion = new ThreadLocal<Service>();
        Map<Integer, WeakHashMap<Object, Deferred>> deferred = new HashMap<>(); // AM lock
        if (!module.deoptimize(promote)) throw new IllegalStateException("foreground service quota caller");

        ServiceReader read = (service, app) -> {
            Object owner = process.invoke(service);
            if (app == null || owner == null) return null;
            var component = (ComponentName) name.get(service);
            if (component == null || !app.pkg().equals(component.getPackageName())) return null;
            return new Service(app, component.flattenToString(), (String) processName.get(service),
                    (Long) sequence.invoke(owner), (Integer) type.invoke(service), (Integer) startId.invoke(service));
        };
        try (var group = module.group()) {
            hook(group, promote, chain -> {
                Object service = chain.getArg(0);
                var previous = promotion.get();
                promotion.set(host.startupLive() ? read.read(service, host.startup.target((ApplicationInfo) info.get(service))) : null);
                try { return chain.proceed(); }
                finally { if (previous == null) promotion.remove(); else promotion.set(previous); }
            });
            hook(group, lastExpiration, chain -> {
                var service = promotion.get();
                return keeps(host, service) ? Long.MIN_VALUE : chain.proceed();
            });
            for (var event : new Method[]{timeout, crash}) {
                hook(group, event, chain -> {
                    if (!host.startupLive()) return chain.proceed();
                    synchronized (amLock.get(am.get(chain.getThisObject()))) {
                        Object service = chain.getArg(0);
                        var app = host.startup.target((ApplicationInfo) info.get(service));
                        var target = read.read(service, app);
                        if (!keeps(host, target) || !Boolean.TRUE.equals(isForeground.invoke(service))) return chain.proceed();
                        deferred.computeIfAbsent(app.uid(), unused -> new WeakHashMap<>()).put(service, new Deferred(target, event));
                        return null;
                    }
                });
            }
            for (var event : new Method[]{stopped, updated}) {
                hook(group, event, chain -> {
                    Object service = chain.getArg(0);
                    var appInfo = (ApplicationInfo) info.get(service);
                    if (appInfo != null) synchronized (amLock.get(am.get(chain.getThisObject()))) {
                        var queue = deferred.get(appInfo.uid);
                        if (queue != null) {
                            queue.remove(service);
                            if (queue.isEmpty()) deferred.remove(appInfo.uid);
                        }
                    }
                    return chain.proceed();
                });
            }
            group.commit();
        }
        return uids -> {
            Object owner = host.manager();
            if (owner == null) return;
            try {
                synchronized (amLock.get(owner)) {
                    Object serviceOwner = services.get(owner);
                    for (int uid : uids) {
                        var queue = deferred.remove(uid);
                        if (queue == null) continue;
                        // Remove before invoking native code; native teardown can reenter these hooks.
                        for (var entry : queue.entrySet()) {
                            Object service = entry.getKey();
                            var item = entry.getValue();
                            if (service == null || !Boolean.TRUE.equals(isForeground.invoke(service))) continue;
                            var target = read.read(service, host.startup.target((ApplicationInfo) info.get(service)));
                            if (!item.service.equals(target)) continue;
                            if (keeps(host, target)) {
                                deferred.computeIfAbsent(uid, unused -> new WeakHashMap<>()).put(service, item);
                            } else item.callback.invoke(serviceOwner, service);
                        }
                    }
                }
            } catch (ReflectiveOperationException | RuntimeException failure) {
                host.unavailable("STARTUP_SERVICE_TIMEOUT_CHANGE", failure);
            }
        };
    }

    private interface ServiceReader {
        Service read(Object service, StartupControl.Identity app) throws ReflectiveOperationException;
    }

    private static boolean keeps(BackgroundHost host, Service service) {
        return host.startupLive() && service != null && service.startSequence > 0
                && host.startup.control.protect(service.app, service.component, service.process);
    }
}
