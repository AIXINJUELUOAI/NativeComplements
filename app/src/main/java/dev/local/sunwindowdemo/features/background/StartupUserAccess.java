package dev.local.sunwindowdemo.features.background;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.IntentFilter;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.os.Handler;
import android.os.UserHandle;
import android.os.UserManager;
import dev.local.sunwindowdemo.core.ModuleIdentity;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static dev.local.sunwindowdemo.features.background.BackgroundHost.field;
import static dev.local.sunwindowdemo.features.background.BackgroundHost.method;
import static dev.local.sunwindowdemo.features.background.BackgroundHost.type;

/** Android user directory and owner-specific contexts. Lookups that contact Android happen off hook locks. */
final class StartupUserAccess {
    private static final int PER_USER_RANGE = 100000;
    static final int PACKAGE_FLAGS = PackageManager.MATCH_DIRECT_BOOT_AWARE | PackageManager.MATCH_DIRECT_BOOT_UNAWARE;
    record Entry(StartupControl.User user, String name, int ownerId, int parentId, Context context,
                 boolean running, boolean hasManager) {}

    private final Context system;
    private final UserManager users;
    private final Method getUsers, getParent, isEnabled, isClone, asUser, register;
    private final Field id, serial, name;
    private final UserHandle all;

    StartupUserAccess(Context system) throws ReflectiveOperationException {
        this.system = system;
        users = system.getSystemService(UserManager.class);
        if (users == null) throw new IllegalStateException("UserManager");
        var info = type(system.getClassLoader(), "android.content.pm.UserInfo");
        getUsers = method(UserManager.class, "getUsers", List.class, boolean.class);
        getParent = method(UserManager.class, "getProfileParent", info, int.class);
        isEnabled = method(info, "isEnabled", boolean.class);
        isClone = method(info, "isCloneProfile", boolean.class);
        id = field(info, "id", int.class);
        serial = field(info, "serialNumber", int.class);
        name = field(info, "name", String.class);
        asUser = method(Context.class, "createContextAsUser", Context.class, UserHandle.class, int.class);
        register = method(Context.class, "registerReceiverAsUser", android.content.Intent.class,
                BroadcastReceiver.class, UserHandle.class, IntentFilter.class, String.class, Handler.class, int.class);
        all = (UserHandle) field(UserHandle.class, "ALL", UserHandle.class).get(null);
    }

    void observe(BroadcastReceiver receiver, IntentFilter filter, Handler handler) throws ReflectiveOperationException {
        register.invoke(system, receiver, all, filter, null, handler, Context.RECEIVER_NOT_EXPORTED);
    }

    Map<Integer, Entry> directory() throws ReflectiveOperationException {
        var result = new HashMap<Integer, Entry>();
        for (Object info : (List<?>) getUsers.invoke(users, true)) {
            int userId = id.getInt(info), number = serial.getInt(info);
            if (userId < 0 || number < 0 || uid(userId, 0) < 0) continue;
            var handle = handle(userId);
            Context context = userId == 0 ? system : (Context) asUser.invoke(system, handle, 0);
            Object parent = getParent.invoke(users, userId);
            int parentId = parent == null ? -1 : id.getInt(parent);
            if (parentId == userId) parentId = -1;
            int ownerId = Boolean.TRUE.equals(isClone.invoke(info)) ? parentId : userId;
            boolean running = Boolean.TRUE.equals(isEnabled.invoke(info)) && users.isUserRunning(handle)
                    && !users.isQuietModeEnabled(handle);
            boolean hasManager = ownerId == userId && managerInstalled(context, userId);
            result.put(userId, new Entry(new StartupControl.User(userId, number), (String) name.get(info),
                    ownerId, parentId, context, running, hasManager));
        }
        return Map.copyOf(result);
    }

    static boolean managerInstalled(Context context, int user) {
        try {
            var app = context.getPackageManager().getApplicationInfo(ModuleIdentity.CURRENT.packageName(), PACKAGE_FLAGS);
            return userId(app.uid) == user && (app.flags & ApplicationInfo.FLAG_INSTALLED) != 0;
        } catch (PackageManager.NameNotFoundException absent) { return false; }
    }

    static int userId(int uid) { return uid < 0 ? -1 : uid / PER_USER_RANGE; }

    static int uid(int user, int appId) {
        long value = (long) user * PER_USER_RANGE + appId;
        return user < 0 || appId < 0 || appId >= PER_USER_RANGE || value > Integer.MAX_VALUE ? -1 : (int) value;
    }

    static UserHandle handle(int user) { return UserHandle.getUserHandleForUid(uid(user, 0)); }
}
