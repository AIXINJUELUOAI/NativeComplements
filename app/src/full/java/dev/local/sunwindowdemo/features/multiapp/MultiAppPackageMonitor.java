package dev.local.sunwindowdemo.features.multiapp;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Binder;
import android.os.Bundle;
import android.os.Handler;
import android.os.Process;
import android.os.UserHandle;
import android.os.UserManager;
import dev.local.sunwindowdemo.contracts.PackageNames;
import dev.local.sunwindowdemo.core.ReflectiveAccess;
import java.lang.reflect.Proxy;
import java.util.function.Consumer;
import java.util.function.IntToLongFunction;

import static dev.local.sunwindowdemo.features.multiapp.MultiAppControl.PackageRemoval;

/** Private PackageManager callback for complete per-user uninstalls outside the manager. */
final class MultiAppPackageMonitor {
    private static final String RESULT = "android.content.pm.extra.EXTRA_PACKAGE_MONITOR_CALLBACK_RESULT";
    private static final String USER_ID = "android.intent.extra.user_handle";
    private static final String REMOVED_FOR_ALL_USERS = "android.intent.extra.REMOVED_FOR_ALL_USERS";
    private static final String SYSTEM_UPDATE_UNINSTALL = "android.intent.extra.SYSTEM_UPDATE_UNINSTALL";

    private MultiAppPackageMonitor() {}

    static void register(Context context, Handler worker, Consumer<PackageRemoval> receive, Consumer<String> note)
            throws ReflectiveOperationException {
        var users = context.getSystemService(UserManager.class);
        if (users == null || Process.myUid() != Process.SYSTEM_UID) throw new IllegalStateException("system package monitor");

        var remote = Class.forName("android.os.RemoteCallback");
        var listener = Class.forName("android.os.RemoteCallback$OnResultListener");
        var callback = Class.forName("android.os.IRemoteCallback");
        var register = ReflectiveAccess.method(PackageManager.class, "registerPackageMonitorCallback", callback, int.class);
        var getInterface = ReflectiveAccess.method(remote, "getInterface");
        var onResult = listener.getMethod("onResult", Bundle.class);
        if (register.getReturnType() != void.class || getInterface.getReturnType() != callback
                || onResult.getReturnType() != void.class) {
            throw new NoSuchMethodException("PackageManager monitor callback");
        }

        var bridge = Proxy.newProxyInstance(listener.getClassLoader(), new Class<?>[]{listener},
                (self, method, args) -> {
                    if (!method.equals(onResult)) return null;
                    if (Binder.getCallingUid() != Process.SYSTEM_UID || !(args[0] instanceof Bundle data)) return null;
                    try {
                        var intent = data.getParcelable(RESULT, Intent.class);
                        // Pin the profile generation before handing the event to the feature worker.
                        var removal = decode(intent, user -> users.getSerialNumberForUser(MultiAppPlatform.handle(user)));
                        if (removal != null) worker.post(() -> receive.accept(removal));
                    } catch (RuntimeException | LinkageError failure) {
                        note.accept("MULTIAPP_PACKAGE_EVENT_FAILED " + failure.getClass().getSimpleName());
                    }
                    return null;
                });
        var transport = remote.getConstructor(listener).newInstance(bridge);
        var all = (UserHandle) ReflectiveAccess.field(UserHandle.class, "ALL").get(null);
        var identifier = ReflectiveAccess.method(UserHandle.class, "getIdentifier");
        register.invoke(context.getPackageManager(), getInterface.invoke(transport), identifier.invoke(all));
    }

    static PackageRemoval decode(Intent intent, IntToLongFunction userSerial) {
        if (intent == null || !Intent.ACTION_PACKAGE_REMOVED.equals(intent.getAction())
                || !intent.getBooleanExtra(Intent.EXTRA_DATA_REMOVED, false)
                || !intent.getBooleanExtra(Intent.EXTRA_USER_INITIATED, false)
                || intent.getBooleanExtra(Intent.EXTRA_REPLACING, false)
                || intent.getBooleanExtra(Intent.EXTRA_ARCHIVAL, false)
                || intent.getBooleanExtra(REMOVED_FOR_ALL_USERS, false)
                || intent.getBooleanExtra(SYSTEM_UPDATE_UNINSTALL, false)) return null;

        var data = intent.getData();
        String pkg = data != null && "package".equals(data.getScheme()) ? data.getSchemeSpecificPart() : null;
        int user = intent.getIntExtra(USER_ID, -1);
        int uid = intent.getIntExtra(Intent.EXTRA_UID, -1);
        if (!PackageNames.platformName(pkg) || user <= 0 || !Process.isApplicationUid(uid)
                || MultiAppPlatform.user(uid) != user) return null;
        long serial = userSerial.applyAsLong(user);
        return serial >= 0 ? new PackageRemoval(pkg, user, serial, uid) : null;
    }
}
