package dev.local.sunwindowdemo.features.background;

import android.os.SystemClock;
import io.github.libxposed.api.XposedModule;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.Set;
import java.util.WeakHashMap;

import static dev.local.sunwindowdemo.features.background.BackgroundHost.*;

/** Extend the native scheduling decision only for settled, unbound ordinary started services. */
final class BackgroundIdleFreezeAccess {
    private static final int SERVICE_STATE = 10;
    private static final int CPU_TIME_MASK = 0x180;
    private static final int IMPLICIT_CPU_TIME = 0x100;
    private static final int INTRINSIC_REASON = 1;
    private static final int UID_IDLE_OR_ACTIVE = 0x2 | 0x4;
    private final BackgroundHost host;
    private final Field lock, constants, settle;
    private final Method getUidRecord, uidNumber, uidState, uidIdle, uidAllowed, uidFgs, lastBackground;
    private final Method getState, getAdj, getCapability, direct, implicit, started, killed, thread, pid;
    private final Method services, foregroundService, executing, serviceCount, serviceAt, serviceConnections;
    private final Method providers, providerCount, providerAt, providerConnections, externalHandles;
    private final Method receivers, receivingBroadcast;
    // Access under mProcLock only. Keep provenance across temporary native requeues and rule changes.
    private final Set<Object> extended = Collections.newSetFromMap(new WeakHashMap<>());
    private boolean reported;

    BackgroundIdleFreezeAccess(XposedModule module, ClassLoader loader, BackgroundHost host)
            throws ReflectiveOperationException {
        this.host = host;
        Class<?> am = target(loader, "am.ActivityManagerService");
        Class<?> config = target(loader, "am.ActivityManagerConstants");
        Class<?> process = target(loader, "am.ProcessRecord");
        Class<?> record = target(loader, "am.psc.ProcessRecordInternal");
        Class<?> uid = target(loader, "am.psc.UidRecordInternal");
        Class<?> serviceSet = target(loader, "am.psc.ProcessServiceRecordInternal");
        Class<?> service = target(loader, "am.psc.ServiceRecordInternal");
        Class<?> providerSet = target(loader, "am.psc.ProcessProviderRecordInternal");
        Class<?> provider = target(loader, "am.psc.ContentProviderRecordInternal");
        lock = field(am, "mProcLock", target(loader, "am.ActivityManagerGlobalLock"));
        constants = field(am, "mConstants", config);
        settle = field(config, "BACKGROUND_SETTLE_TIME", long.class);
        getUidRecord = method(record, "getUidRecord", uid);
        uidNumber = method(uid, "getUid", int.class);
        uidState = method(uid, "getCurProcState", int.class);
        uidIdle = method(uid, "isIdle", boolean.class);
        uidAllowed = method(uid, "isCurAllowListed", boolean.class);
        uidFgs = method(uid, "getHasForegroundServices", boolean.class);
        lastBackground = method(uid, "getLastBackgroundTime", long.class);
        getState = method(record, "getCurProcState", int.class);
        getAdj = method(record, "getCurAdj", int.class);
        getCapability = method(record, "getCurCapability", int.class);
        direct = method(record, "getCurCpuTimeReasons", int.class);
        implicit = method(record, "getCurImplicitCpuTimeReasons", int.class);
        started = method(record, "getHasStartedServices", boolean.class);
        killed = method(record, "isKilled", boolean.class);
        thread = method(process, "getThread", type(loader, "android.app.IApplicationThread"));
        pid = method(process, "getPid", int.class);
        services = method(record, "getServices", serviceSet);
        executing = method(serviceSet, "hasExecutingServices", boolean.class);
        serviceCount = method(serviceSet, "numberOfRunningServices", int.class);
        serviceAt = method(serviceSet, "getRunningServiceInternalAt", service, int.class);
        serviceConnections = method(service, "getConnectionsSize", int.class);
        providers = method(record, "getProviders", providerSet);
        providerCount = method(providerSet, "numberOfProviders", int.class);
        providerAt = method(providerSet, "getProviderInternalAt", provider, int.class);
        providerConnections = method(provider, "numberOfConnections", int.class);
        externalHandles = method(provider, "getHasExternalProcessHandles", boolean.class);
        Class<?> receiverSet = target(loader, "am.psc.ProcessReceiverRecordInternal");
        receivers = method(record, "getReceivers", receiverSet);
        receivingBroadcast = method(receiverSet, "isReceivingBroadcast", boolean.class);
        foregroundService = method(serviceSet, "hasForegroundServices", boolean.class);
        Method uidChange = method(am, "enqueueUidChangeLocked", void.class,
            target(loader, "am.UidRecord"), int.class, int.class);
        hook(module, uidChange, chain -> {
            Object result = chain.proceed();
            Object state = chain.getArg(0);
            int changes = (Integer) chain.getArg(2);
            // AMS publishes some changes after releasing mProcLock. Only use the event to request a recheck.
            if (state != null && (changes & UID_IDLE_OR_ACTIVE) != 0 && host.enabled()) {
                int owner = (Integer) uidNumber.invoke(state);
                if (owner >= 10000 && owner < 100000) host.recomputeLater();
            }
            return result;
        });
    }

    boolean holdsLock() throws IllegalAccessException {
        Object am = host.manager();
        return am != null && Thread.holdsLock(lock.get(am));
    }

    boolean hasNativeCpuProtection(Object record) throws ReflectiveOperationException {
        return ((Integer) getCapability.invoke(record) & CPU_TIME_MASK) != 0;
    }

    boolean wasExtended(Object record) { return extended.contains(record); }

    void remember(Object record) {
        extended.add(record);
        if (!reported) {
            reported = true;
            host.worker.post(() -> host.freezerEvent("SMART_IDLE_ELIGIBLE"));
        }
    }

    static boolean settledService(int state, int adj, int direct, int implicit, int cap,
                                  long lastBackground, long now, long settle) {
        // Only bypass the intrinsic reason assigned by the adj cutoff, never direct or propagated work.
        return state == SERVICE_STATE && (adj == 500 || adj == 800) && direct == 0
            && implicit == INTRINSIC_REASON && (cap & CPU_TIME_MASK) == IMPLICIT_CPU_TIME
            && lastBackground > 0 && now >= lastBackground && settle > 0 && now - lastBackground >= settle;
    }

    boolean allows(Object record, int uid) throws ReflectiveOperationException {
        Object am = host.manager();
        if (am == null || !host.canLimitWakeLock(uid)) return false; // Same observed visibility, media and GPS gates.
        Object state = getUidRecord.invoke(record);
        if (state == null || (Integer) uidNumber.invoke(state) != uid || (Integer) uidState.invoke(state) != SERVICE_STATE
                || !(Boolean) uidIdle.invoke(state) || (Boolean) uidAllowed.invoke(state) || (Boolean) uidFgs.invoke(state)) return false;
        if (!settledService((Integer) getState.invoke(record), (Integer) getAdj.invoke(record),
                (Integer) direct.invoke(record), (Integer) implicit.invoke(record), (Integer) getCapability.invoke(record),
                (Long) lastBackground.invoke(state), SystemClock.elapsedRealtime(), settle.getLong(constants.get(am)))
                || (Boolean) killed.invoke(record) || (Integer) pid.invoke(record) <= 1 || thread.invoke(record) == null
                || !(Boolean) started.invoke(record)) return false;
        Object running = services.invoke(record);
        if ((Boolean) executing.invoke(running) || (Boolean) foregroundService.invoke(running)
                || (Boolean) receivingBroadcast.invoke(receivers.invoke(record))) return false;
        int count = (Integer) serviceCount.invoke(running);
        if (count == 0) return false;
        for (int i = 0; i < count; i++) {
            if ((Integer) serviceConnections.invoke(serviceAt.invoke(running, i)) != 0) return false;
        }
        Object published = providers.invoke(record);
        count = (Integer) providerCount.invoke(published);
        for (int i = 0; i < count; i++) {
            Object provider = providerAt.invoke(published, i);
            if ((Integer) providerConnections.invoke(provider) != 0 || (Boolean) externalHandles.invoke(provider)) return false;
        }
        return true;
    }
}
