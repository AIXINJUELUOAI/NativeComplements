package dev.local.sunwindowdemo.features.multiapp;

import android.content.pm.PackageManager;
import android.os.Binder;
import android.os.Build;
import android.os.Process;
import android.os.UserManager;
import android.util.ArrayMap;
import dev.local.sunwindowdemo.core.ReflectiveAccess;
import dev.local.sunwindowdemo.hook.bridge.Hooks;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Map;
import java.util.function.Consumer;

import static dev.local.sunwindowdemo.features.multiapp.MultiAppControl.ProfileCleanup;
import static dev.local.sunwindowdemo.features.multiapp.MultiAppControl.ProfileIdentity;
import static dev.local.sunwindowdemo.features.multiapp.MultiAppPlatform.Owner;
import static dev.local.sunwindowdemo.features.multiapp.MultiAppPlatform.Profile;

/** Adds a last-app check to the native removal transaction for this feature's own requests. */
final class MultiAppProfileCleanup {
    private final Object users, packages, usersLock, packagesLock;
    private final Method removeUser, userInfo, profileParent, isProfile, snapshot, packageStates;
    private final Field userId, serial, partial, userType;
    private final PackageInventory inventory;
    private final int removable, refused;
    private final Consumer<String> note;
    private final ThreadLocal<Attempt> active = new ThreadLocal<>();

    private static final class Attempt {
        final ProfileIdentity target;
        final String uninstalled;
        ProfileCleanup refusal = ProfileCleanup.RESTRICTED;
        Throwable checkFailure;
        boolean identityChecked, inventoryChecked;

        Attempt(ProfileIdentity target, String uninstalled) {
            this.target = target;
            this.uninstalled = uninstalled;
        }
    }

    static MultiAppProfileCleanup install(Hooks hooks, ClassLoader loader, Consumer<String> note) {
        if (Build.VERSION.SDK_INT != 37) return null;
        try {
            var service = Class.forName("com.android.server.pm.UserManagerService", false, loader);
            var packageState = Class.forName("com.android.server.pm.pkg.PackageStateInternal", false, loader);
            return install(hooks, service, packageState, note);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
            note.accept("MULTIAPP_PROFILE_CLEANUP_UNAVAILABLE " + failure.getClass().getSimpleName());
            return null;
        }
    }

    static MultiAppProfileCleanup install(Hooks hooks, Class<?> service, Class<?> packageState, Consumer<String> note)
            throws ReflectiveOperationException {
        var cleanup = new MultiAppProfileCleanup(service, packageState, note);
        var check = ReflectiveAccess.method(service, "getUserRemovabilityLockedLU", int.class);
        var select = ReflectiveAccess.method(service, "removeUserWithProfilesUnchecked", int.class);
        var mark = ReflectiveAccess.method(service, "removeUserUnchecked", int.class);
        if (check.getReturnType() != int.class || select.getReturnType() != boolean.class
                || mark.getReturnType() != boolean.class || cleanup.removeUser.getReturnType() != boolean.class
                || Modifier.isStatic(check.getModifiers()) || Modifier.isStatic(cleanup.removeUser.getModifiers())) {
            throw new NoSuchMethodException("native profile removal transaction");
        }
        if (!hooks.deoptimize(cleanup.removeUser) || !hooks.deoptimize(select) || !hooks.deoptimize(mark)) {
            throw new IllegalStateException("profile removal callers");
        }
        hooks.hook(check).intercept(cleanup::checkRemovability);
        return cleanup;
    }

    private MultiAppProfileCleanup(Class<?> service, Class<?> packageState, Consumer<String> note)
            throws ReflectiveOperationException {
        users = ReflectiveAccess.method(service, "getInstance").invoke(null);
        packages = ReflectiveAccess.field(service, "mPm").get(users);
        usersLock = ReflectiveAccess.field(service, "mUsersLock").get(users);
        packagesLock = ReflectiveAccess.field(service, "mPackagesLock").get(users);
        if (usersLock == null || packagesLock == null || usersLock == packagesLock
                || packagesLock != ReflectiveAccess.field(packages.getClass(), "mLock").get(packages)) {
            throw new IllegalStateException("native package state lock");
        }
        removeUser = ReflectiveAccess.method(service, "removeUser", int.class);
        userInfo = ReflectiveAccess.method(service, "getUserInfoNoChecks", int.class);
        profileParent = ReflectiveAccess.method(service, "getProfileParentLU", int.class);
        var info = userInfo.getReturnType();
        isProfile = ReflectiveAccess.method(info, "isProfile");
        userId = ReflectiveAccess.field(info, "id");
        serial = ReflectiveAccess.field(info, "serialNumber");
        partial = ReflectiveAccess.field(info, "partial");
        userType = ReflectiveAccess.field(info, "userType");
        snapshot = ReflectiveAccess.method(packages.getClass(), "snapshotComputer");
        packageStates = snapshot.getReturnType().getMethod("getPackageStates");
        if (packageStates.getReturnType() != ArrayMap.class || profileParent.getReturnType() != info) {
            throw new NoSuchMethodException("native profile and package state");
        }
        inventory = PackageInventory.resolve(packageState);
        removable = ReflectiveAccess.field(UserManager.class, "REMOVE_RESULT_USER_IS_REMOVABLE").getInt(null);
        refused = ReflectiveAccess.field(UserManager.class, "REMOVE_RESULT_ERROR_UNKNOWN").getInt(null);
        if (removable < 0 || refused >= 0) throw new IllegalStateException("native removal result");
        this.note = note;
    }

    ProfileCleanup removeEmpty(Owner owner, Profile profile, ProfileIdentity target, String uninstalled) {
        if (Binder.getCallingUid() != Process.SYSTEM_UID || active.get() != null) return ProfileCleanup.UNAVAILABLE;
        if (target.user() <= 0 || target.user() == target.parent() || target.serial() == target.parentSerial()
                || target.user() != profile.user() || target.serial() != profile.serial()
                || target.parent() != owner.user() || target.parentSerial() != owner.serial()) {
            return ProfileCleanup.RETAINED;
        }
        try {
            if (owner.context().getSystemService(UserManager.class).hasUserRestriction(UserManager.DISALLOW_REMOVE_USER)) {
                return ProfileCleanup.RESTRICTED;
            }
            if (!profile.context().getPackageManager().getPackageInstaller().getAllSessions().isEmpty()) {
                return ProfileCleanup.RETAINED;
            }
            if (!inventory.empty(currentPackages(), target.user(), uninstalled)) return ProfileCleanup.RETAINED;
        } catch (SecurityException forbidden) {
            return ProfileCleanup.RESTRICTED;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
            note.accept("MULTIAPP_PROFILE_PREFLIGHT_FAILED " + failure.getClass().getSimpleName());
            return ProfileCleanup.UNAVAILABLE;
        }
        return requestRemoval(target, uninstalled);
    }

    private ProfileCleanup requestRemoval(ProfileIdentity target, String uninstalled) {
        var request = new Attempt(target, uninstalled);
        active.set(request);
        try {
            boolean accepted = (boolean) removeUser.invoke(users, target.user());
            if (request.checkFailure != null) {
                note.accept("MULTIAPP_PROFILE_CHECK_FAILED " + request.checkFailure.getClass().getSimpleName());
            }
            if (!accepted) return request.inventoryChecked ? ProfileCleanup.UNKNOWN : request.refusal;
            return request.inventoryChecked ? ProfileCleanup.REQUESTED : ProfileCleanup.UNKNOWN;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
            if (MultiAppPlatform.denied(failure) && !request.inventoryChecked) return ProfileCleanup.RESTRICTED;
            note.accept("MULTIAPP_PROFILE_CLEANUP_FAILED " + failure.getClass().getSimpleName());
            return ProfileCleanup.UNKNOWN;
        } finally {
            active.remove();
        }
    }

    private Object checkRemovability(Hooks.Chain chain) throws Throwable {
        var result = chain.proceed();
        var request = active.get();
        if (request == null) return result;
        try {
            if (chain.getThisObject() != users || !(result instanceof Integer nativeResult)) {
                request.refusal = ProfileCleanup.UNKNOWN;
                return refused;
            }
            if (nativeResult != removable) return result;
            boolean willMark = Thread.holdsLock(packagesLock);
            if (!Thread.holdsLock(usersLock) || willMark != request.identityChecked || request.inventoryChecked) {
                request.refusal = ProfileCleanup.UNAVAILABLE;
                return refused;
            }
            if ((int) chain.getArg(0) != request.target.user() || !matches(request.target)) {
                request.refusal = ProfileCleanup.RETAINED;
                return refused;
            }
            if (!willMark) {
                request.identityChecked = true;
                return result;
            }
            // This is Android's second check, under the same lock that commits package installs.
            // No Binder calls, disk reads or extra locks between this check and native marking.
            if (!inventory.empty(currentPackages(), request.target.user(), request.uninstalled)) {
                request.refusal = ProfileCleanup.RETAINED;
                return refused;
            }
            request.inventoryChecked = true;
            return result;
        } catch (Throwable failure) {
            // Refuse our removal before the protective bridge could reuse the native allow result.
            request.refusal = ProfileCleanup.UNKNOWN;
            request.checkFailure = failure;
            return refused;
        }
    }

    private Map<?, ?> currentPackages() throws ReflectiveOperationException {
        return (Map<?, ?>) packageStates.invoke(snapshot.invoke(packages));
    }

    private boolean matches(ProfileIdentity target) throws ReflectiveOperationException {
        var child = userInfo.invoke(users, target.user());
        var parent = profileParent.invoke(users, target.user());
        return matches(child, target.user(), target.serial()) && matches(parent, target.parent(), target.parentSerial())
                && (boolean) isProfile.invoke(child) && !(boolean) isProfile.invoke(parent)
                && MultiAppPlatform.CLONE.equals(userType.get(child));
    }

    private boolean matches(Object info, int id, long expectedSerial) throws IllegalAccessException {
        return info != null && !partial.getBoolean(info) && userId.getInt(info) == id && serial.getInt(info) == expectedSerial;
    }

    private record PackageInventory(Method perUser, Method system, Method installed, Method firstInstall,
                                    Method reason, Method archive) {
        static PackageInventory resolve(Class<?> state) throws NoSuchMethodException {
            var perUser = state.getMethod("getUserStateOrDefault", int.class);
            var userState = perUser.getReturnType();
            var system = state.getMethod("isSystem");
            var installed = userState.getMethod("isInstalled");
            var firstInstall = userState.getMethod("getFirstInstallTimeMillis");
            var reason = userState.getMethod("getInstallReason");
            var archive = userState.getMethod("getArchiveState");
            if (system.getReturnType() != boolean.class || installed.getReturnType() != boolean.class
                    || firstInstall.getReturnType() != long.class || reason.getReturnType() != int.class
                    || archive.getReturnType().isPrimitive()) throw new NoSuchMethodException("package user state");
            return new PackageInventory(perUser, system, installed, firstInstall, reason, archive);
        }

        boolean empty(Map<?, ?> states, int user, String uninstalled) throws ReflectiveOperationException {
            // Settings.createNewUserLI assigns one install timestamp to all provisioned system packages.
            var android = states.get("android");
            if (android == null) throw new IllegalStateException("missing platform package");
            var platform = perUser.invoke(android, user);
            long provisioned = (long) firstInstall.invoke(platform);
            if (provisioned <= 0 || !(boolean) system.invoke(android) || !(boolean) installed.invoke(platform)) {
                throw new IllegalStateException("unknown system package baseline");
            }
            for (var entry : states.entrySet()) {
                var state = perUser.invoke(entry.getValue(), user);
                if (archive.invoke(state) != null) return false;
                long time = (long) firstInstall.invoke(state);
                if (!(boolean) installed.invoke(state)) {
                    if (time != 0) return false; // Uninstalled with data kept.
                } else if (uninstalled.equals(entry.getKey()) || !(boolean) system.invoke(entry.getValue())
                        || time != provisioned || (int) reason.invoke(state) != PackageManager.INSTALL_REASON_UNKNOWN) {
                    return false;
                }
            }
            return true;
        }
    }
}
