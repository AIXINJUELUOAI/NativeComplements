package dev.local.sunwindowdemo.features.background;

import android.content.ComponentName;
import android.content.Intent;
import android.util.SparseBooleanArray;
import dev.local.sunwindowdemo.hook.bridge.Hooks;
import java.util.List;
import org.junit.Test;

import static org.junit.Assert.*;

public class StartupPlatformTargetsTest {
    @Test public void resolvedQpr2CardMustCarryTheOriginalCallerAndNativeReason() throws Exception {
        var legacy = StartupLifecycleAccess.TaskRemoval.resolve(LegacyTasks.class, Task.class);
        var modern = StartupLifecycleAccess.TaskRemoval.resolve(Qpr2Tasks.class, Task.class);
        assertEquals(2, legacy.byId().getParameterCount());
        assertEquals(4, modern.byId().getParameterCount());
        var task = new Task();
        assertTrue(legacy.matchesCaller(new Arguments(task, "remove-by-pid#285"), 10234, 285));
        assertTrue(modern.matchesCaller(new Arguments(task, "remove-by-pid#285", 10234, 285), 10234, 285));
        assertFalse(modern.matchesCaller(new Arguments(task, "remove-by-pid#285", 1120234, 285), 10234, 285));
        assertFalse(modern.matchesCaller(new Arguments(task, "remove-by-pid#285", 10234, 286), 10234, 285));
        assertFalse(modern.matchesCaller(new Arguments(task, "other removal", 10234, 285), 10234, 285));
        assertThrows(NoSuchMethodException.class,
                () -> StartupLifecycleAccess.TaskRemoval.resolve(IncompleteTasks.class, Task.class));
    }

    @Test public void nativeStopPreflightSelectsTheCommitMethodRatherThanTheLegacyOverload() throws Exception {
        assertEquals("forceStopPackageLocked", StartupStopAccess.packageStopTarget(LegacyStops.class).getName());
        var stop = StartupStopAccess.packageStopTarget(Qpr2Stops.class);
        assertEquals("forceStopPackageInternalLocked", stop.getName());
        assertEquals(15, stop.getParameterCount());
        assertEquals(2, StartupStopAccess.runningAppStopTarget(LegacyStops.class).getParameterCount());
        assertEquals(4, StartupStopAccess.runningAppStopTarget(Qpr2Stops.class).getParameterCount());
        assertEquals("restoreRecentTasksLocked", StartupLifecycleAccess.restoreTarget(LegacyTasks.class, Files.class).getName());
        assertEquals("restoreRecentTasks", StartupLifecycleAccess.restoreTarget(Qpr2Tasks.class, Files.class).getName());
    }

    @Test public void teardownKeepsTheServiceAndNativeCallerAndDoesNotRetry() throws Exception {
        Object service = new Service();
        var old = new LegacyServices();
        var modern = new Qpr2Services();
        var oldMethod = ServiceTeardownAccess.resolve(LegacyServices.class, "bringDownServiceLocked", Service.class);
        var modernMethod = ServiceTeardownAccess.resolve(Qpr2Services.class, "bringDownServiceLocked", Service.class);
        assertEquals("cleanUpServices", StartupLifecycleAccess.serviceCleanupTarget(LegacyServices.class).getName());
        assertEquals("cleanUpServicesLocked", StartupLifecycleAccess.serviceCleanupTarget(Qpr2Services.class).getName());
        var explicit = new Arguments(service, true, 2, 1120234, 285);
        ServiceTeardownAccess.bringDown(oldMethod, old, service, 2, 1120234, 285);
        ServiceTeardownAccess.bringDown(modernMethod, modern, service, 2,
                ServiceTeardownAccess.callingUid(explicit), ServiceTeardownAccess.callingPid(explicit));
        assertEquals(List.of(service, true, 2), old.call);
        assertEquals(List.of(service, true, 2, 1120234, 285), modern.call);
        modern.fail = true;
        assertThrows(java.lang.reflect.InvocationTargetException.class,
                () -> ServiceTeardownAccess.bringDown(modernMethod, modern, service, 0, -1, -1));
        assertEquals(List.of(service, true, 0, -1, -1), modern.call);
        assertEquals(2, modern.invocations);
    }

    static final class Task {}
    static final class Files {}
    static final class LegacyTasks {
        boolean removeTask(int task, String reason) { return true; }
        void removeTask(Task task, String reason) {}
        void restoreRecentTasksLocked(int user, SparseBooleanArray persisted, Files files) {}
    }
    static final class Qpr2Tasks {
        boolean removeTask(int task, String reason, int uid, int pid) { return true; }
        void removeTask(Task task, String reason, int uid, int pid) {}
        void restoreRecentTasks(int user, SparseBooleanArray persisted, Files files) {}
    }
    static final class IncompleteTasks {
        boolean removeTask(int task, String reason, int uid, int pid) { return true; }
        void removeTask(Task task, String reason, int uid) {}
    }
    static class LegacyStops {
        boolean forceStopPackageLocked(String pkg, int appId, boolean callerWillRestart, boolean purgeCache,
                boolean doit, boolean persistent, boolean uninstalling, boolean stopped, int user, String reason) {
            return doit;
        }
        void stopAppForUserInternal(String pkg, int user) {}
    }
    static final class Qpr2Stops extends LegacyStops {
        boolean forceStopPackageInternalLocked(String pkg, int appId, boolean callerWillRestart, boolean purgeCache,
                boolean doit, boolean persistent, boolean uninstalling, boolean stopped, int user, String reason,
                int exitReason, int subReason, int oomAdj, int uid, int pid) {
            return doit;
        }
        void stopAppForUserInternal(String pkg, int user, int uid, int pid) {}
    }
    static final class Service {}
    static final class LegacyServices {
        List<?> call;
        void bringDownServiceLocked(Service service, boolean enqueue, int policy) {
            call = List.of(service, enqueue, policy);
        }
        void cleanUpServices(int user, ComponentName component, Intent intent) {}
    }
    static final class Qpr2Services {
        List<?> call;
        int invocations;
        boolean fail;
        void bringDownServiceLocked(Service service, boolean enqueue, int policy, int uid, int pid) {
            invocations++;
            call = List.of(service, enqueue, policy, uid, pid);
            if (fail) throw new IllegalStateException("native teardown");
        }
        void cleanUpServicesLocked(int user, ComponentName component, Intent intent) {}
    }
    private record Arguments(List<Object> getArgs) implements Hooks.Chain {
        Arguments(Object... arguments) { this(List.of(arguments)); }
        public Object getThisObject() { throw new AssertionError("no receiver needed"); }
        public Object getArg(int index) { return getArgs.get(index); }
        public Object proceed() { throw new AssertionError("resolution must not dispatch"); }
        public Object proceed(Object[] args) { throw new AssertionError("resolution must not dispatch"); }
    }
}
