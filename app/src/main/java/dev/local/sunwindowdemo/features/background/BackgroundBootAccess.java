package dev.local.sunwindowdemo.features.background;

import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.ResolveInfo;
import android.os.Process;
import io.github.libxposed.api.XposedModule;
import java.util.concurrent.atomic.AtomicInteger;

import static dev.local.sunwindowdemo.features.background.BackgroundHost.*;

/** Skip the original owner-user boot delivery before the native queue starts its receiver. */
final class BackgroundBootAccess {
    static final int BOOT_SAMPLE_LIMIT = 8;

    static void install(XposedModule module, ClassLoader loader, BackgroundHost host)
            throws ReflectiveOperationException {
        Class<?> record = target(loader, "am.BroadcastRecord");
        var broadcastIntent = field(record, "intent", Intent.class);
        var callerApp = field(record, "callerApp", target(loader, "am.ProcessRecord"));
        var callerPackage = field(record, "callerPackage", String.class);
        var callingPid = field(record, "callingPid", int.class);
        var callingUid = field(record, "callingUid", int.class);
        var user = field(record, "userId", int.class);
        var skip = method(target(loader, "am.BroadcastSkipPolicy"), "shouldSkipMessage", String.class,
            record, ResolveInfo.class, boolean.class);
        var lockedSamples = new AtomicInteger(BOOT_SAMPLE_LIMIT);
        var fullSamples = new AtomicInteger(BOOT_SAMPLE_LIMIT);
        var unready = new AtomicInteger(2);
        hook(module, skip, chain -> {
            Object nativeResult = chain.proceed();
            if (nativeResult != null || (Boolean) chain.getArg(2)) return nativeResult;
            Object broadcast = chain.getArg(0);
            var intent = (Intent) broadcastIntent.get(broadcast);
            if (!isOwnerBoot(intent, user.getInt(broadcast), callingUid.getInt(broadcast),
                    callingPid.getInt(broadcast), Process.myPid(), (String) callerPackage.get(broadcast),
                    callerApp.get(broadcast))) return nativeResult;
            var receiver = ((ResolveInfo) chain.getArg(1)).activityInfo;
            if (receiver == null || receiver.applicationInfo == null || receiver.packageName == null
                    || !receiver.packageName.equals(receiver.applicationInfo.packageName)
                    || !BackgroundStore.eligible(receiver.applicationInfo)) return nativeResult;
            boolean locked = Intent.ACTION_LOCKED_BOOT_COMPLETED.equals(intent.getAction());
            if (!host.bootPolicyConfigured()) {
                if (takeBootSample(unready)) host.worker.post(() -> host.freezerEvent("AUTOSTART phase=gate boot="
                    + (locked ? "locked" : "full") + " result=config_unready"));
                return nativeResult;
            }
            var rule = host.bootAutostartRule(receiver.applicationInfo);
            if (rule == null) return nativeResult;
            boolean blocked = !rule.autostart();
            try {
                host.recordLaunch(locked ? "BOOT_LOCKED" : "BOOT", blocked ? "BLOCKED_OFF" : "ALLOWED_ON",
                    Process.SYSTEM_UID, receiver.applicationInfo,
                    receiver.name == null ? null : new ComponentName(receiver.packageName, receiver.name).flattenToShortString(),
                    receiver.processName, -1);
            } catch (RuntimeException ignored) { /* Diagnostic only. */ }
            if (!blocked) return nativeResult;
            if (takeBootSample(locked ? lockedSamples : fullSamples)) {
                int uid = receiver.applicationInfo.uid;
                host.worker.post(() -> host.freezerEvent("AUTOSTART phase=gate user=0 uid=" + uid
                    + " boot=" + (locked ? "locked" : "full") + " result=blocked_off"));
            }
            return "NativeComplements: boot autostart off";
        });
        host.freezerEvent("AUTOSTART_BOOT_READY");
    }

    static boolean isOwnerBoot(Intent intent, int user, int uid, int pid, int systemPid,
            String callerPackage, Object callerApp) {
        if (user != 0 || uid != Process.SYSTEM_UID || pid != systemPid || callerPackage != null
                || callerApp != null || intent == null || intent.getPackage() != null || intent.getComponent() != null) return false;
        // Keep Android's deferred per-package replay after an app was started through another route.
        String action = intent.getAction();
        return Intent.ACTION_LOCKED_BOOT_COMPLETED.equals(action) || Intent.ACTION_BOOT_COMPLETED.equals(action);
    }

    static boolean takeBootSample(AtomicInteger remaining) {
        return remaining.get() > 0 && remaining.getAndUpdate(count -> Math.max(0, count - 1)) > 0;
    }
}
