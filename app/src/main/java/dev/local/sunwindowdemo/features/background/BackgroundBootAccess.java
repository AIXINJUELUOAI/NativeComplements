package dev.local.sunwindowdemo.features.background;

import dev.local.sunwindowdemo.hook.bridge.Hooks;
import dev.local.sunwindowdemo.features.background.StartupControl.Path;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.ResolveInfo;
import android.os.Process;
import android.os.SystemClock;
import java.lang.reflect.Field;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static dev.local.sunwindowdemo.features.background.BackgroundHost.*;

/** Apply startup policy to each real boot record and its resolved same-user receiver. */
final class BackgroundBootAccess {
    static final int BOOT_SAMPLE_LIMIT = 8;
    // Android 17 inlines this BroadcastRecord state in the platform DEX.
    private static final int DELIVERY_DELIVERED = 1;

    private record BootRecord(Field intent, Field user, Field uid, Field pid, Field pkg, Field caller) {
        Intent userBoot(Object record) throws IllegalAccessException {
            Intent original = (Intent) intent.get(record);
            return isUserBoot(original, user.getInt(record), uid.getInt(record), pid.getInt(record),
                    Process.myPid(), (String) pkg.get(record), caller.get(record)) ? original : null;
        }
        boolean owns(Object record, ApplicationInfo app) throws IllegalAccessException {
            return app != null && user.getInt(record) == StartupUserAccess.userId(app.uid);
        }
    }

    static void install(Hooks module, ClassLoader loader, BackgroundHost host)
            throws ReflectiveOperationException {
        Class<?> record = target(loader, "am.BroadcastRecord");
        var boot = new BootRecord(field(record, "intent", Intent.class), field(record, "userId", int.class),
                field(record, "callingUid", int.class), field(record, "callingPid", int.class),
                field(record, "callerPackage", String.class), field(record, "callerApp", target(loader, "am.ProcessRecord")));
        var skip = method(target(loader, "am.BroadcastSkipPolicy"), "shouldSkipMessage", String.class,
            record, ResolveInfo.class, boolean.class);
        var lockedSamples = new AtomicInteger(BOOT_SAMPLE_LIMIT);
        var fullSamples = new AtomicInteger(BOOT_SAMPLE_LIMIT);
        var unready = new AtomicInteger(2);
        hook(module, skip, chain -> {
            Object nativeResult = chain.proceed();
            if (nativeResult != null || (Boolean) chain.getArg(2)) return nativeResult;
            Object broadcast = chain.getArg(0);
            var intent = boot.userBoot(broadcast);
            if (intent == null) return nativeResult;
            var receiver = ((ResolveInfo) chain.getArg(1)).activityInfo;
            if (receiver == null || receiver.applicationInfo == null || receiver.packageName == null
                    || !receiver.packageName.equals(receiver.applicationInfo.packageName)
                    || !boot.owns(broadcast, receiver.applicationInfo)
                    || !BackgroundStore.startupApp(receiver.applicationInfo)) return nativeResult;
            boolean locked = Intent.ACTION_LOCKED_BOOT_COMPLETED.equals(intent.getAction());
            int user = StartupUserAccess.userId(receiver.applicationInfo.uid);
            if (!host.startup.control.enabled(host.startup.user(user))) {
                if (takeBootSample(unready)) host.worker.post(() -> host.freezerEvent("AUTOSTART phase=gate boot="
                    + (locked ? "locked" : "full") + " result=policy_unready"));
                return nativeResult;
            }
            String component = receiver.name == null ? null : new ComponentName(receiver.packageName, receiver.name).flattenToString();
            var mode = host.launch(Path.BOOT, receiver.applicationInfo, component, receiver.processName, StartupControl.Origin.SELF_START);
            if (mode == StartupControl.Mode.NATIVE) return nativeResult;
            boolean blocked = mode == StartupControl.Mode.DENY;
            try {
                host.recordLaunch(locked ? "BOOT_LOCKED" : "BOOT", blocked ? "BLOCKED_OFF" : "ALLOWED_ON",
                    Process.SYSTEM_UID, receiver.applicationInfo,
                    receiver.name == null ? null : new ComponentName(receiver.packageName, receiver.name).flattenToShortString(),
                    receiver.processName, -1);
            } catch (RuntimeException ignored) { /* Diagnostic only. */ }
            if (!blocked) return nativeResult;
            if (takeBootSample(locked ? lockedSamples : fullSamples)) {
                int uid = receiver.applicationInfo.uid;
                host.worker.post(() -> host.freezerEvent("AUTOSTART phase=gate user=" + user + " uid=" + uid
                    + " boot=" + (locked ? "locked" : "full") + " result=blocked_off"));
            }
            return "NativeComplements: boot autostart off";
        });
        host.freezerEvent("AUTOSTART_BOOT_READY");
        host.installPath(Path.BOOT_SCHEDULING, "STARTUP_BOOT_SCHEDULE", () -> scheduleOriginal(module, loader, host, record, boot));
    }

    private static void scheduleOriginal(Hooks module, ClassLoader loader, BackgroundHost host, Class<?> record, BootRecord boot)
            throws ReflectiveOperationException {
        var queue = target(loader, "am.BroadcastProcessQueue");
        var queueOwner = target(loader, "am.BroadcastQueueImpl");
        var args = type(loader, "com.android.internal.os.SomeArgs");
        var lock = field(target(loader, "am.ActivityManagerService"), "mGlobalLock", target(loader, "am.ActivityManagerGlobalLock"));
        var runnableAt = method(queue, "getRunnableAt", long.class);
        var peek = method(queue, "peekNextBroadcast", args);
        var blocked = method(record, "isBlocked", boolean.class, int.class);
        var forced = field(queue, "mForcedDelayedDurationMs", long.class);
        var receivers = field(record, "receivers", List.class);
        var enqueued = field(record, "enqueueTime", long.class);
        var head = field(args, "arg1", Object.class);
        var index = field(args, "argi1", int.class);
        var process = target(loader, "am.ProcessRecord");
        var setState = method(queueOwner, "setDeliveryState", void.class, queue, process, record, int.class, Object.class,
                int.class, String.class);
        var getState = method(record, "getDeliveryState", int.class, int.class);
        var pid = method(process, "getPid", int.class);
        try (var group = module.group()) {
            hook(group, runnableAt, chain -> {
                long nativeAt = (Long) chain.proceed();
                Object am = host.manager(), current = chain.getThisObject();
                if (nativeAt == Long.MAX_VALUE || nativeAt <= SystemClock.uptimeMillis() || !host.startup.control.enabled() || am == null
                        || !Thread.holdsLock(lock.get(am)) || forced.getLong(current) != 0) return nativeAt;
                Object entry = peek.invoke(current);
                if (entry == null) return nativeAt;
                Object broadcast = head.get(entry);
                int i = index.getInt(entry);
                Intent intent = boot.userBoot(broadcast);
                if (intent == null || (Boolean) blocked.invoke(broadcast, i)
                        || !(((List<?>) receivers.get(broadcast)).get(i) instanceof ResolveInfo resolved)) return nativeAt;
                ActivityInfo receiver = resolved.activityInfo;
                if (receiver == null || !boot.owns(broadcast, receiver.applicationInfo)
                        || (receiver.applicationInfo.flags & ApplicationInfo.FLAG_STOPPED) != 0
                        || Intent.ACTION_LOCKED_BOOT_COMPLETED.equals(intent.getAction()) && !receiver.directBootAware
                        || receiver.name == null || !host.protects(receiver.applicationInfo,
                                new ComponentName(receiver.packageName, receiver.name).flattenToString(), receiver.processName)) return nativeAt;
                // Use the original queue and receiver. Cold-start slots, ordered dependencies
                // and the final native permission / Direct Boot checks still decide dispatch.
                return enqueued.getLong(broadcast);
            });
            hook(group, setState, chain -> {
                Object broadcast = chain.getArg(2);
                int i = (Integer) chain.getArg(3);
                Intent bootIntent = (Integer) chain.getArg(5) == DELIVERY_DELIVERED && host.startup.control.enabled()
                        ? boot.userBoot(broadcast) : null;
                boolean transition = bootIntent != null && (Integer) getState.invoke(broadcast, i) != DELIVERY_DELIVERED;
                Object result = chain.proceed();
                if (transition && chain.getArg(1) != null && chain.getArg(4) instanceof ResolveInfo resolved
                        && resolved.activityInfo != null && (Integer) getState.invoke(broadcast, i) == DELIVERY_DELIVERED) {
                    var app = resolved.activityInfo;
                    var component = app.name == null ? null : new ComponentName(app.packageName, app.name);
                    if (component != null && boot.owns(broadcast, app.applicationInfo)
                            && host.launch(Path.BOOT_SCHEDULING, app.applicationInfo, component.flattenToString(), app.processName,
                            StartupControl.Origin.SELF_START) == StartupControl.Mode.ALLOW) {
                        host.recordLaunch(Intent.ACTION_LOCKED_BOOT_COMPLETED.equals(bootIntent.getAction()) ? "BOOT_LOCKED" : "BOOT",
                                "DELIVERED", Process.SYSTEM_UID, app.applicationInfo,
                                component.flattenToShortString(),
                                app.processName, (Integer) pid.invoke(chain.getArg(1)));
                    }
                }
                return result;
            });
            group.commit();
        }
    }

    static boolean isUserBoot(Intent intent, int user, int uid, int pid, int systemPid,
            String callerPackage, Object callerApp) {
        if (user < 0 || uid != Process.SYSTEM_UID || pid != systemPid || callerPackage != null
                || callerApp != null || intent == null || intent.getPackage() != null || intent.getComponent() != null) return false;
        // Keep Android's deferred per-package replay after an app was started through another route.
        String action = intent.getAction();
        return Intent.ACTION_LOCKED_BOOT_COMPLETED.equals(action) || Intent.ACTION_BOOT_COMPLETED.equals(action);
    }

    static boolean takeBootSample(AtomicInteger remaining) {
        return remaining.get() > 0 && remaining.getAndUpdate(count -> Math.max(0, count - 1)) > 0;
    }
}
