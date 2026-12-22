package dev.local.sunwindowdemo.features.multiapp;

import android.app.ActivityManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.icu.util.ULocale;
import android.os.Handler;
import android.os.LocaleList;
import android.os.Process;
import android.os.UserHandle;
import android.os.UserManager;
import android.provider.Settings;
import dev.local.sunwindowdemo.contracts.PackageNames;
import dev.local.sunwindowdemo.core.ModuleIdentity;
import dev.local.sunwindowdemo.core.ReflectiveAccess;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.text.NumberFormat;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import static dev.local.sunwindowdemo.features.multiapp.MultiAppControl.Install;

/** Android's user and package APIs, called only from the system host worker. */
final class MultiAppPlatform {
    static final String CLONE = "android.os.usertype.profile.CLONE";
    private static final String ADD_CLONE = "no_add_clone_profile";
    private static final int PER_USER_RANGE = 100000;
    private static final int FLAGS = PackageManager.MATCH_DIRECT_BOOT_AWARE | PackageManager.MATCH_DIRECT_BOOT_UNAWARE;
    private static final String MODULE = ModuleIdentity.CURRENT.packageName();

    record Owner(int user, long serial, Context context) {}
    record Profile(int user, long serial, String name, boolean enabled, boolean ready, Context context) {}

    private final Context system;
    private final UserManager users;
    private final Method asUser, register, getProfiles, getParent, isClone, isEnabled, remaining, create, identifier;
    private final Method getAm, start, getPm, install;
    private final Field id, name;
    private final UserHandle all;

    MultiAppPlatform(Context context) throws ReflectiveOperationException {
        system = context;
        users = system.getSystemService(UserManager.class);
        if (users == null) throw new IllegalStateException("user service");
        Class<?> info = Class.forName("android.content.pm.UserInfo");
        asUser = ReflectiveAccess.method(Context.class, "createContextAsUser", UserHandle.class, int.class);
        register = ReflectiveAccess.method(Context.class, "registerReceiverAsUser", BroadcastReceiver.class,
                UserHandle.class, IntentFilter.class, String.class, Handler.class, int.class);
        getProfiles = ReflectiveAccess.method(UserManager.class, "getProfiles", int.class);
        getParent = ReflectiveAccess.method(UserManager.class, "getProfileParent", int.class);
        isClone = ReflectiveAccess.method(info, "isCloneProfile");
        isEnabled = ReflectiveAccess.method(info, "isEnabled");
        id = ReflectiveAccess.field(info, "id");
        name = ReflectiveAccess.field(info, "name");
        remaining = ReflectiveAccess.method(UserManager.class, "getRemainingCreatableProfileCount", String.class);
        create = ReflectiveAccess.method(UserManager.class, "createProfile", String.class, String.class, Set.class);
        identifier = ReflectiveAccess.method(UserHandle.class, "getIdentifier");
        all = (UserHandle) ReflectiveAccess.field(UserHandle.class, "ALL").get(null);
        getAm = ReflectiveAccess.method(ActivityManager.class, "getService");
        start = ReflectiveAccess.method(Class.forName("android.app.IActivityManager"), "startProfile", int.class);
        getPm = ReflectiveAccess.method(Class.forName("android.app.AppGlobals"), "getPackageManager");
        install = ReflectiveAccess.method(Class.forName("android.content.pm.IPackageManager"),
                "installExistingPackageAsUser", String.class, int.class, int.class, int.class, List.class);
    }

    void register(BroadcastReceiver receiver, IntentFilter filter, String permission, Handler worker, int flags)
            throws ReflectiveOperationException {
        register.invoke(system, receiver, all, filter, permission, worker, flags);
    }

    static int user(int uid) { return uid < 0 ? -1 : uid / PER_USER_RANGE; }

    static UserHandle handle(int user) {
        if (user < 0 || user > Integer.MAX_VALUE / PER_USER_RANGE) throw new IllegalArgumentException("user");
        return UserHandle.getUserHandleForUid(user * PER_USER_RANGE);
    }

    Owner owner(int uid) throws ReflectiveOperationException {
        return Process.isApplicationUid(uid) ? ownerForUser(user(uid)) : null;
    }

    Owner ownerOfProfile(int user) throws ReflectiveOperationException {
        var parent = getParent.invoke(users, user);
        return parent == null ? null : ownerForUser(id.getInt(parent));
    }

    private Owner ownerForUser(int user) throws ReflectiveOperationException {
        if (!users.isUserUnlocked(handle(user))) return null;
        long serial = users.getSerialNumberForUser(handle(user));
        return serial < 0 || getParent.invoke(users, user) != null ? null : new Owner(user, serial, context(user));
    }

    boolean sameSerial(int user, long serial) {
        return serial >= 0 && users.getSerialNumberForUser(handle(user)) == serial;
    }

    private Context context(int user) throws ReflectiveOperationException {
        return user == 0 ? system : (Context) asUser.invoke(system, handle(user), 0);
    }

    List<Profile> profiles(Owner owner) throws ReflectiveOperationException {
        var result = new ArrayList<Profile>();
        for (Object entry : (List<?>) getProfiles.invoke(users, owner.user())) {
            if (!Boolean.TRUE.equals(isClone.invoke(entry))) continue;
            int user = id.getInt(entry);
            Object parent = getParent.invoke(users, user);
            if (parent == null || id.getInt(parent) != owner.user()) continue;
            UserHandle handle = handle(user);
            long serial = users.getSerialNumberForUser(handle);
            if (serial < 0) continue;
            boolean enabled = Boolean.TRUE.equals(isEnabled.invoke(entry)) && !users.isQuietModeEnabled(handle);
            boolean ready = enabled && users.isUserRunning(handle) && users.isUserUnlocked(handle);
            result.add(new Profile(user, serial, (String) name.get(entry), enabled, ready, context(user)));
        }
        return result;
    }

    Profile profile(Owner owner, long serial) throws ReflectiveOperationException {
        return profiles(owner).stream().filter(profile -> profile.serial() == serial).findFirst().orElse(null);
    }

    boolean installAllowed(Owner owner) {
        return !owner.context().getSystemService(UserManager.class).hasUserRestriction(UserManager.DISALLOW_INSTALL_APPS);
    }

    int remaining(Owner owner) throws ReflectiveOperationException {
        var manager = owner.context().getSystemService(UserManager.class);
        return manager.hasUserRestriction(ADD_CLONE) ? 0 : (int) remaining.invoke(manager, CLONE);
    }

    Profile create(Owner owner) throws ReflectiveOperationException {
        var manager = owner.context().getSystemService(UserManager.class);
        var names = profiles(owner).stream().map(Profile::name).toList();
        var created = (UserHandle) create.invoke(manager, nextProfileName(owner.context(), names), CLONE, Set.of());
        if (created == null) return null;
        int user = (int) identifier.invoke(created);
        var verified = profile(owner, users.getSerialNumberForUser(created));
        return verified != null && verified.user() == user ? verified : null;
    }

    static String nextProfileName(Context owner, List<String> existing) {
        // This resolver belongs to the parent user, even when system_server is serving another user.
        var preferred = LocaleList.forLanguageTags(Settings.System.getString(owner.getContentResolver(), "system_locales"));
        var config = new Configuration(owner.getResources().getConfiguration());
        var locales = preferred.isEmpty() ? config.getLocales() : preferred;
        Locale locale = locales.isEmpty() ? Locale.ENGLISH : locales.get(0);
        String prefix;
        if ("zh".equals(locale.getLanguage())) {
            boolean traditional = "Hant".equals(ULocale.addLikelySubtags(ULocale.forLocale(locale)).getScript());
            prefix = traditional ? "多開應用使用者" : "多开应用用户";
        } else if ("en".equals(locale.getLanguage())) {
            prefix = "App Clone ";
        } else {
            config.setLocale(locale);
            var resources = owner.createConfigurationContext(config).getResources();
            int label = resources.getIdentifier("profile_label_clone", "string", "android");
            prefix = (label == 0 ? "App Clone" : resources.getString(label)) + " ";
        }
        var digits = NumberFormat.getIntegerInstance(locale);
        digits.setGroupingUsed(false);
        // Count every existing clone, regardless of which locale was used to name it.
        int slot = existing.size() + 1;
        String candidate = prefix + digits.format(slot);
        while (existing.contains(candidate)) candidate = prefix + digits.format(++slot);
        return candidate;
    }

    boolean start(Profile profile) throws ReflectiveOperationException {
        return users.isUserRunning(handle(profile.user())) || (boolean) start.invoke(getAm.invoke(null), profile.user());
    }

    boolean install(Profile profile, String pkg) throws ReflectiveOperationException {
        // Reuse the installed full package without requesting extra permission allowlisting.
        int result = (int) install.invoke(getPm.invoke(null), pkg, profile.user(), 0,
                PackageManager.INSTALL_REASON_USER, null);
        return result == 1; // PackageManager.INSTALL_SUCCEEDED
    }

    static boolean eligible(PackageInfo info) {
        var app = info == null ? null : info.applicationInfo;
        int excluded = ApplicationInfo.FLAG_SYSTEM | ApplicationInfo.FLAG_UPDATED_SYSTEM_APP | ApplicationInfo.FLAG_PERSISTENT;
        return app != null && PackageNames.platformName(info.packageName) && !MODULE.equals(info.packageName)
                && (app.flags & ApplicationInfo.FLAG_INSTALLED) != 0 && (app.flags & excluded) == 0
                && info.sharedUserId == null && Process.isApplicationUid(app.uid) && info.firstInstallTime > 0;
    }

    static PackageInfo packageInfo(Context context, String pkg) {
        return packageInfo(context, pkg, FLAGS);
    }

    private static PackageInfo packageInfo(Context context, String pkg, int flags) {
        try { return context.getPackageManager().getPackageInfo(pkg, flags); }
        catch (PackageManager.NameNotFoundException absent) { return null; }
    }

    static boolean isInstalled(Context context, String pkg) {
        var info = packageInfo(context, pkg, FLAGS | PackageManager.MATCH_UNINSTALLED_PACKAGES);
        return info != null && info.applicationInfo != null
                && (info.applicationInfo.flags & ApplicationInfo.FLAG_INSTALLED) != 0;
    }

    static Install identity(PackageInfo info, int user, long serial) {
        if (!eligible(info) || user(info.applicationInfo.uid) != user) return null;
        return new Install(info.packageName, serial, info.applicationInfo.uid, info.firstInstallTime);
    }

    static List<Install> installed(Profile profile) {
        var result = new ArrayList<Install>();
        for (var info : profile.context().getPackageManager().getInstalledPackages(FLAGS)) {
            var identity = identity(info, profile.user(), profile.serial());
            if (identity != null) result.add(identity);
        }
        return result;
    }

    static boolean launchable(Owner owner, Install install) {
        var intent = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(install.pkg());
        return owner.context().getPackageManager().queryIntentActivities(intent, FLAGS).stream()
                .anyMatch(result -> result.activityInfo != null && result.activityInfo.exported
                        && result.activityInfo.applicationInfo != null
                        && result.activityInfo.applicationInfo.uid == install.uid());
    }

    static boolean denied(Throwable failure) {
        // A returned native rejection differs from a lost binder result.
        return failure instanceof InvocationTargetException
                && (failure.getCause() instanceof UserManager.UserOperationException
                    || failure.getCause() instanceof SecurityException
                    || failure.getCause() instanceof IllegalArgumentException);
    }
}
