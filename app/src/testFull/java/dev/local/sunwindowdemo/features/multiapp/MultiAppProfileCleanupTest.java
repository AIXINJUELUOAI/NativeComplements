package dev.local.sunwindowdemo.features.multiapp;

import android.util.ArrayMap;
import dev.local.sunwindowdemo.core.ReflectiveAccess;
import dev.local.sunwindowdemo.hook.bridge.Hooks;
import java.lang.reflect.Executable;
import java.lang.reflect.Method;
import java.util.List;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import static dev.local.sunwindowdemo.features.multiapp.MultiAppControl.ProfileCleanup;
import static dev.local.sunwindowdemo.features.multiapp.MultiAppControl.ProfileIdentity;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35, manifest = Config.NONE)
public class MultiAppProfileCleanupTest {
    private static final int REMOVABLE = 3;
    private static final ProfileIdentity TARGET = new ProfileIdentity(11, 21, 0, 1);
    private static final String APP = "example.removed";
    private Users users;
    private MultiAppProfileCleanup cleanup;
    private Method request;

    @Before public void connect() throws ReflectiveOperationException {
        users = new Users();
        Users.instance = users;
        users.mPm.states.put("android", new App(true, new AppState(true, 100, 0, null)));
        users.mPm.states.put(APP, new App(false, new AppState(false, 0, 0, null)));
        cleanup = MultiAppProfileCleanup.install(new TestHooks(users), Users.class, App.class, ignored -> {});
        request = ReflectiveAccess.method(MultiAppProfileCleanup.class, "requestRemoval", ProfileIdentity.class, String.class);
    }

    @Test public void emptyCloneRequestsNativeRemovalOfOnlyItsVerifiedId() throws ReflectiveOperationException {
        assertEquals(ProfileCleanup.REQUESTED, runRemoval());
        assertEquals(11, users.markedUser);
    }

    @Test public void reusedIdOrChangedParentSerialIsRefusedAtNativeCommit() throws ReflectiveOperationException {
        users.beforeMark = () -> users.clone.serialNumber++;
        assertEquals(ProfileCleanup.RETAINED, runRemoval());
        assertEquals(-1, users.markedUser);

        users.clone.serialNumber = 21;
        users.beforeMark = () -> users.parent.serialNumber++;
        assertEquals(ProfileCleanup.RETAINED, runRemoval());
        assertEquals(-1, users.markedUser);

        users.parent.serialNumber = 1;
        users.beforeMark = () -> users.clone.userType = "android.os.usertype.profile.MANAGED";
        assertEquals(ProfileCleanup.RETAINED, runRemoval());
        assertEquals(-1, users.markedUser);
    }

    @Test public void aLateInstallOrAnUnverifiedSystemBaselineKeepsTheProfile() throws ReflectiveOperationException {
        users.beforeMark = () -> users.mPm.states.put(APP, new App(false, new AppState(true, 200, 4, null)));
        assertEquals(ProfileCleanup.RETAINED, runRemoval());
        assertEquals(-1, users.markedUser);

        users.mPm.states.remove(APP);
        users.beforeMark = () -> users.mPm.states.remove("android");
        assertEquals(ProfileCleanup.UNKNOWN, runRemoval());
        assertEquals(-1, users.markedUser);
    }

    @Test public void viewIncludesArchivedAndRetainedDataAndNewSystemInstalls() throws ReflectiveOperationException {
        var keepProfile = List.of(
                new App(false, new AppState(false, 0, 0, new Object())),
                new App(false, new AppState(false, 220, 0, null)),
                new App(true, new AppState(true, 220, 0, null)),
                new App(true, new AppState(true, 100, 4, null)));
        for (var app : keepProfile) {
            users.mPm.states.put("example.other", app);
            assertEquals(ProfileCleanup.RETAINED, runRemoval());
            assertEquals(-1, users.markedUser);
        }
    }

    @Test public void missingPackageLockRefusesAndNativeFailureAfterMarkingIsUnknown() throws ReflectiveOperationException {
        users.usePackageLock = false;
        assertEquals(ProfileCleanup.UNAVAILABLE, runRemoval());
        assertEquals(-1, users.markedUser);

        users.usePackageLock = true;
        users.stopAccepted = false;
        assertEquals(ProfileCleanup.UNKNOWN, runRemoval());
        assertEquals(11, users.markedUser);
    }

    private ProfileCleanup runRemoval() throws ReflectiveOperationException {
        return (ProfileCleanup) request.invoke(cleanup, TARGET, APP);
    }

    private static final class Users {
        static Users instance;
        final Packages mPm = new Packages();
        final Object mPackagesLock = mPm.mLock;
        final Object mUsersLock = new Object();
        final User parent = new User(0, 1, "android.os.usertype.full.SYSTEM");
        final User clone = new User(11, 21, MultiAppPlatform.CLONE);
        Hooks.Hooker check;
        Runnable beforeMark = () -> {};
        boolean usePackageLock = true;
        boolean stopAccepted = true;
        int markedUser = -1;

        static Users getInstance() { return instance; }
        User getUserInfoNoChecks(int id) { return id == clone.id ? clone : null; }
        User getProfileParentLU(int id) { return id == clone.id ? parent : null; }
        boolean removeUser(int id) { return removeUserWithProfilesUnchecked(id); }

        boolean removeUserWithProfilesUnchecked(int id) {
            synchronized (mUsersLock) {
                if (getUserRemovabilityLockedLU(id) != REMOVABLE) return false;
            }
            beforeMark.run();
            return removeUserUnchecked(id);
        }

        boolean removeUserUnchecked(int id) {
            if (!usePackageLock) return mark(id);
            synchronized (mPackagesLock) { return mark(id); }
        }

        private boolean mark(int id) {
            synchronized (mUsersLock) {
                if (getUserRemovabilityLockedLU(id) != REMOVABLE) return false;
                markedUser = id;
                return stopAccepted;
            }
        }

        int getUserRemovabilityLockedLU(int id) {
            try {
                return (int) check.intercept(new Hooks.Chain() {
                    @Override public Object getThisObject() { return Users.this; }
                    @Override public List<Object> getArgs() { return List.of(id); }
                    @Override public Object getArg(int index) { return getArgs().get(index); }
                    @Override public Object proceed() { return REMOVABLE; }
                    @Override public Object proceed(Object[] args) { throw new AssertionError("unexpected arguments"); }
                });
            } catch (Throwable failure) {
                throw new AssertionError(failure);
            }
        }
    }

    private static final class User {
        final int id;
        int serialNumber;
        final boolean partial = false;
        String userType;

        User(int id, int serialNumber, String type) {
            this.id = id;
            this.serialNumber = serialNumber;
            userType = type;
        }

        boolean isProfile() { return id != 0; }
    }

    public static final class Packages {
        final Object mLock = new Object();
        final ArrayMap<String, App> states = new ArrayMap<>();
        public Packages snapshotComputer() { return this; }
        public ArrayMap<String, App> getPackageStates() { return states; }
    }

    public record App(boolean system, AppState state) {
        public boolean isSystem() { return system; }
        public AppState getUserStateOrDefault(int user) {
            if (user != TARGET.user()) throw new AssertionError("wrong package-state user");
            return state;
        }
    }

    public record AppState(boolean installed, long time, int reason, Object archive) {
        public boolean isInstalled() { return installed; }
        public long getFirstInstallTimeMillis() { return time; }
        public int getInstallReason() { return reason; }
        public Object getArchiveState() { return archive; }
    }

    private record TestHooks(Users users) implements Hooks {
        @Override public boolean deoptimize(Executable target) { return true; }
        @Override public void log(int priority, String tag, String message, Throwable error) {}
        @Override public HookHandle register(Executable target, Integer priority, boolean propagate, Hooker callback) {
            assertEquals("getUserRemovabilityLockedLU", target.getName());
            assertFalse(propagate);
            users.check = callback;
            return () -> users.check = null;
        }
    }
}
