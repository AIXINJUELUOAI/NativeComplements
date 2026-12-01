package dev.local.sunwindowdemo.features.background;

import android.os.Handler;
import android.content.pm.ApplicationInfo;
import java.time.Duration;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.LooperMode;
import org.robolectric.Shadows;
import org.robolectric.util.ReflectionHelpers;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35, manifest = Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
public class BackgroundHostLifecycleTest {
    private static final int UID = 10123, OTHER = 10124;
    private BackgroundHost host;
    private Object previous;

    private static void field(Object target, String name, Object value) throws Exception {
        Field field = BackgroundHost.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }

    @Before public void setup() throws Exception {
        Constructor<BackgroundHost> constructor = BackgroundHost.class.getDeclaredConstructor(Consumer.class);
        constructor.setAccessible(true);
        host = constructor.newInstance((Consumer<String>) message -> {});
        Field live = BackgroundHost.class.getDeclaredField("live");
        live.setAccessible(true); previous = live.get(null); live.set(null, host);
        Class<?> snapshot = Class.forName(BackgroundHost.class.getName() + "$Snapshot");
        Constructor<?> state = snapshot.getDeclaredConstructor(BackgroundPolicy.Settings.class, Map.class, Map.class);
        state.setAccessible(true);
        field(host, "state", state.newInstance(new BackgroundPolicy.Settings(true, Map.of()),
            Map.of(UID, "example.app", OTHER, "example.other"), Map.of()));
        field(host, "uidStateReady", true); field(host, "visibilityReady", true);
        field(host, "playbackReady", true); field(host, "gpsReady", true);
    }

    @After public void cleanup() throws Exception {
        field(null, "live", previous);
        host.worker.removeCallbacksAndMessages(null);
        host.worker.getLooper().quitSafely();
    }

    @Test public void handoffProtectsBothOwnersAndReleasesOnlyTheFinishedOwner() {
        BackgroundHost.visibleWindows(UID, OTHER, UID, -1, 1000, 110123);
        assertTrue(host.foreground(UID)); assertTrue(host.foreground(OTHER));
        assertTrue(BackgroundHost.protectsFromCleanup(UID));
        assertFalse(host.foreground(110123)); assertFalse(host.canReclaim(UID));
        long generation = host.foregroundChange(UID);
        BackgroundHost.visibleWindows(OTHER);
        assertFalse(host.foreground(UID)); assertTrue(host.foreground(OTHER));
        assertFalse(BackgroundHost.protectsFromCleanup(UID));
        assertTrue(host.canReclaim(UID)); assertTrue(host.foregroundChange(UID) > generation);
        BackgroundHost.visibleWindows(); assertFalse(host.foreground(OTHER));
    }

    @Test public void repeatedFramesDoNotRestartTheBackgroundDeadline() {
        BackgroundHost.visibleWindows(UID);
        long generation = host.foregroundChange(UID);
        BackgroundHost.visibleWindows(UID, UID);
        assertEquals(generation, host.foregroundChange(UID));
        BackgroundHost.visibleWindows();
        generation = host.foregroundChange(UID);
        BackgroundHost.visibleWindows(UID); BackgroundHost.visibleWindows();
        assertTrue(host.foregroundChange(UID) > generation);
    }

    @Test public void WorkStartAndEndInvalidateOldFreezeAndReclaimRequests() {
        long generation = host.reclaimSession(UID);
        host.playback(Set.of(UID));
        assertFalse(host.canReclaim(UID)); assertTrue(host.reclaimSession(UID) > generation);
        long active = host.foregroundChange(UID);
        host.playback(Set.of());
        assertTrue(host.foregroundChange(UID) > active); assertTrue(host.canReclaim(UID));
        active = host.foregroundChange(UID);
        host.gps(Set.of(UID)); assertFalse(host.canReclaim(UID));
        host.gps(Set.of());
        assertTrue(host.foregroundChange(UID) > active); assertTrue(host.canReclaim(UID));
    }

    public static final class NativeProcess {
        public final ApplicationInfo info = new ApplicationInfo();
        public int uid = UID, cpuWork, implicitWork, kills;
        public String processName = "example.app:worker";
        public int adj() { return 950; }
        public int pid() { return 1234; }
        public long sequence() { return 1; }
        public Object thread() { return this; }
        public int direct() { return cpuWork; }
        public int implicit() { return implicitWork; }
        public void kill(String reason, String detail, int code, int subcode, Object anr, boolean noisy, boolean group) { kills++; }
    }
    public static final class Manager { public final Object processLock = new Object(); }

    @Test public void oldTrimTimerCannotEndAProcessAfterWorkAndANewBackgroundDelay() throws Exception {
        var process = new NativeProcess();
        process.info.uid = UID; process.info.packageName = "example.app"; process.info.processName = "example.app";
        var rule = new BackgroundPolicy.AppRule(BackgroundPolicy.Mode.STRICT, null,
            Map.of(process.processName, BackgroundPolicy.Action.TRIM), true, false, false);
        Class<?> snapshot = Class.forName(BackgroundHost.class.getName() + "$Snapshot");
        Constructor<?> state = snapshot.getDeclaredConstructor(BackgroundPolicy.Settings.class, Map.class, Map.class);
        state.setAccessible(true);
        field(host, "state", state.newInstance(new BackgroundPolicy.Settings(true, Map.of("example.app", rule)),
            Map.of(UID, "example.app"), Map.of()));
        field(host, "manager", new Manager());
        Set<String> observed = java.util.concurrent.ConcurrentHashMap.newKeySet(); observed.add(process.processName);
        field(host, "reportedProcesses", new java.util.concurrent.ConcurrentHashMap<>(Map.of("example.app", observed)));
        Class<?> unsafe = Class.forName("sun.misc.Unsafe"); Field singleton = unsafe.getDeclaredField("theUnsafe"); singleton.setAccessible(true);
        Object access = unsafe.getMethod("allocateInstance", Class.class).invoke(singleton.get(null), BackgroundProcessAccess.class);
        ReflectionHelpers.setField(access, "host", host); ReflectionHelpers.setField(access, "process", NativeProcess.class);
        ReflectionHelpers.setField(access, "appInfo", NativeProcess.class.getField("info"));
        ReflectionHelpers.setField(access, "realUid", NativeProcess.class.getField("uid"));
        ReflectionHelpers.setField(access, "name", NativeProcess.class.getField("processName"));
        ReflectionHelpers.setField(access, "processLock", Manager.class.getField("processLock"));
        for (String[] method : new String[][]{{"getAdj","adj"},{"getPid","pid"},{"getStartSequence","sequence"},{"getThread","thread"}})
            ReflectionHelpers.setField(access, method[0], NativeProcess.class.getMethod(method[1]));
        ReflectionHelpers.setField(access, "kill", NativeProcess.class.getMethod("kill", String.class, String.class, int.class, int.class, Object.class, boolean.class, boolean.class));
        ReflectionHelpers.setField(access, "pendingTrim", new java.util.WeakHashMap<>());
        ReflectionHelpers.setField(access, "reclaimCandidates", new java.util.WeakHashMap<>());
        Class<?> work = Class.forName(BackgroundProcessAccess.class.getName() + "$WorkAccess");
        Constructor<?> workConstructor = work.getDeclaredConstructor(java.lang.reflect.Method.class, java.lang.reflect.Method.class); workConstructor.setAccessible(true);
        ReflectionHelpers.setField(access, "nativeWork", workConstructor.newInstance(NativeProcess.class.getMethod("direct"), NativeProcess.class.getMethod("implicit")));
        var apply = BackgroundProcessAccess.class.getDeclaredMethod("apply", Object.class); apply.setAccessible(true);
        var clock = Shadows.shadowOf(host.worker.getLooper());
        apply.invoke(access, process); clock.idleFor(Duration.ofSeconds(2));
        process.implicitWork = 1; apply.invoke(access, process); // A bound client starts real native work.
        clock.idleFor(Duration.ofSeconds(1)); process.implicitWork = 0; apply.invoke(access, process);
        clock.idleFor(Duration.ofSeconds(2)); assertEquals(0, process.kills); // Old deadline at t=5s.
        clock.idleFor(Duration.ofSeconds(3)); assertEquals(1, process.kills); // Fresh delay completes at t=8s.
    }
}
