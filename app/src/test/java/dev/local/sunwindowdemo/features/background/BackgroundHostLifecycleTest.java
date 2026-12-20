package dev.local.sunwindowdemo.features.background;

import dev.local.sunwindowdemo.contracts.BackgroundProtection.Eligibility;

import android.content.Intent;
import android.content.pm.ApplicationInfo;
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
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35, manifest = Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
public class BackgroundHostLifecycleTest {
    private static final int UID = 10123, OTHER = 10124;
    private BackgroundHost host;
    private final dev.local.sunwindowdemo.contracts.BackgroundProtection windows = BackgroundHost.windowProtection();
    private Object previous;

    private void visibleWindows(Integer... owners) {
        windows.replace(new java.util.HashSet<>(java.util.Arrays.asList(owners)));
    }

    @Test public void missingActivityManagerCannotReplaceWorkingHost() throws Exception {
        var messages = new java.util.ArrayList<String>();
        var empty = new ClassLoader(null) {
            @Override public Class<?> loadClass(String name) throws ClassNotFoundException {
                throw new ClassNotFoundException(name);
            }
        };
        BackgroundHost.install(null, empty, messages::add);
        assertEquals(1, messages.size());
        assertTrue(messages.get(0).contains("CONFIG"));
        visibleWindows(UID);
        assertTrue(host.foreground(UID));
    }

    @Test public void ownersReleaseOnlyTheirClaimsAndClosedHandlesStayClosed() {
        var other = BackgroundHost.windowProtection();
        visibleWindows(UID, OTHER);
        other.replace(Set.of(UID));
        windows.close();
        assertTrue(host.foreground(UID));
        assertFalse(host.foreground(OTHER));
        windows.replace(Set.of(OTHER));
        assertFalse(host.foreground(OTHER));
        assertFalse(windows.protectsFromCleanup(UID));
        assertEquals(Eligibility.UNKNOWN, windows.parking(UID));
        other.close();
        assertFalse(host.foreground(UID));
    }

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
        field(host, "state", state.newInstance(new BackgroundPolicy.Settings(true, false, Map.of()),
            Map.of(UID, "example.app", OTHER, "example.other"), Map.of()));
        field(host, "uidStateReady", true); field(host, "visibilityReady", true);
        field(host, "playbackReady", true); field(host, "gpsReady", true);
    }

    @After public void cleanup() throws Exception {
        windows.close();
        field(null, "live", previous);
        host.worker.removeCallbacksAndMessages(null);
        host.worker.getLooper().quitSafely();
    }

    @Test public void accountBindingsHonorIdentityWorkExemptionsAndRepeatedBackgroundRequests() throws Exception {
        Class<?> snapshot = Class.forName(BackgroundHost.class.getName() + "$Snapshot");
        var constructor = snapshot.getDeclaredConstructor(BackgroundPolicy.Settings.class, Map.class, Map.class);
        constructor.setAccessible(true);
        Map<Integer, String> apps = Map.of(UID, "example.app", OTHER, "example.other");
        field(host, "state", constructor.newInstance(new BackgroundPolicy.Settings(true, true, Map.of()), apps, Map.of()));
        field(host, "configLive", true);
        var target = new ApplicationInfo(); target.uid = OTHER; target.packageName = "example.other";
        assertEquals("ALLOWED_NATIVE", host.accountDecision(1000, target, "ACCOUNT_FEATURES", false));
        assertEquals("BLOCKED_OFF", host.accountDecision(UID, target, "ACCOUNT_FEATURES", false));
        assertEquals("ALLOWED_NATIVE", host.accountDecision(110123, target, "ACCOUNT_FEATURES", false));
        target.uid = UID;
        assertEquals("ALLOWED_NATIVE", host.accountDecision(UID, target, "ACCOUNT_FEATURES", false));
        target.uid = OTHER;
        host.gps(Set.of(OTHER));
        assertEquals("ALLOWED_NATIVE", host.accountDecision(UID, target, "ACCOUNT_FEATURES", false));
        host.gps(Set.of());
        visibleWindows(OTHER);
        assertEquals("ALLOWED_NATIVE", host.accountDecision(UID, target, "ACCOUNT_FEATURES", false));
        visibleWindows();
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(11));
        assertEquals("ALLOWED_ACCOUNT_UI", host.accountDecision(UID, target, "ACCOUNT_FEATURES", true));
        visibleWindows(UID);
        assertEquals("BLOCKED_OFF", host.accountDecision(UID, target, "ACCOUNT_FEATURES", false));
        assertEquals("ALLOWED_NATIVE", host.accountDecision(UID, target, "ACCOUNT_TOKEN", false));
        visibleWindows();
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(11));
        for (int i = 0; i < 3; i++) assertEquals("ALLOWED_NATIVE", host.accountDecision(OTHER, target, "ACCOUNT_TOKEN", false));
        assertEquals("BLOCKED_ACCOUNT_RATE", host.accountDecision(OTHER, target, "ACCOUNT_TOKEN", false));
        host.playback(Set.of(OTHER));
        assertEquals("ALLOWED_NATIVE", host.accountDecision(OTHER, target, "ACCOUNT_TOKEN", false));
        host.playback(Set.of());
        var exempt = new BackgroundPolicy.AppRule(BackgroundPolicy.Mode.SMART, null, Map.of(), true, false, false, true, Set.of());
        field(host, "state", constructor.newInstance(new BackgroundPolicy.Settings(true, true, Map.of(target.packageName, exempt)), apps, Map.of()));
        assertEquals("ALLOWED_NATIVE", host.accountDecision(UID, target, "ACCOUNT_FEATURES", false));
        field(host, "configLive", false);
        assertEquals("ALLOWED_NATIVE", host.accountDecision(UID, target, "ACCOUNT_FEATURES", false));
    }

    @Test public void accountAdditionBlocksOnlyBackgroundCrossAppRequestsAfterLoginGrace() throws Exception {
        Class<?> snapshot = Class.forName(BackgroundHost.class.getName() + "$Snapshot");
        var constructor = snapshot.getDeclaredConstructor(BackgroundPolicy.Settings.class, Map.class, Map.class);
        constructor.setAccessible(true);
        Map<Integer, String> apps = Map.of(UID, "example.app", OTHER, "example.other");
        field(host, "state", constructor.newInstance(new BackgroundPolicy.Settings(true, true, Map.of()), apps, Map.of()));
        field(host, "configLive", true);
        var target = new ApplicationInfo(); target.uid = OTHER; target.packageName = "example.other";
        assertEquals("BLOCKED_OFF", host.accountDecision(UID, target, "ACCOUNT_ADD", false));
        assertEquals("ALLOWED_NATIVE", host.accountDecision(1000, target, "ACCOUNT_ADD", false));
        assertEquals("ALLOWED_NATIVE", host.accountDecision(110123, target, "ACCOUNT_ADD", false));
        assertEquals("ALLOWED_NATIVE", host.accountDecision(OTHER, target, "ACCOUNT_ADD", false));
        assertEquals("ALLOWED_ACCOUNT_UI", host.accountDecision(UID, target, "ACCOUNT_ADD", true));
        visibleWindows(UID);
        assertEquals("ALLOWED_ACCOUNT_VISIBLE", host.accountDecision(UID, target, "ACCOUNT_ADD", false));
        visibleWindows();
        assertEquals("ALLOWED_NATIVE", host.accountDecision(UID, target, "ACCOUNT_ADD", false));
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(11));
        assertEquals("BLOCKED_OFF", host.accountDecision(UID, target, "ACCOUNT_ADD", false));
        visibleWindows(OTHER);
        assertEquals("ALLOWED_NATIVE", host.accountDecision(UID, target, "ACCOUNT_ADD", false));
        visibleWindows();
        assertEquals("ALLOWED_NATIVE", host.accountDecision(UID, target, "ACCOUNT_ADD", false));
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(11));
        host.playback(Set.of(UID));
        assertEquals("ALLOWED_NATIVE", host.accountDecision(UID, target, "ACCOUNT_ADD", false));
        host.playback(Set.of());
        host.gps(Set.of(OTHER));
        assertEquals("ALLOWED_NATIVE", host.accountDecision(UID, target, "ACCOUNT_ADD", false));
        host.gps(Set.of());
        assertEquals("ALLOWED_NATIVE", host.accountDecision(UID, target, "ACCOUNT_ADD", false));
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(11));
        assertEquals("BLOCKED_OFF", host.accountDecision(UID, target, "ACCOUNT_ADD", false));
        var exempt = new BackgroundPolicy.AppRule(BackgroundPolicy.Mode.SMART, null, Map.of(), true, false, false, true, Set.of());
        field(host, "state", constructor.newInstance(new BackgroundPolicy.Settings(true, true, Map.of(target.packageName, exempt)), apps, Map.of()));
        assertEquals("ALLOWED_NATIVE", host.accountDecision(UID, target, "ACCOUNT_ADD", false));
        field(host, "state", constructor.newInstance(new BackgroundPolicy.Settings(true, true, Map.of()), apps, Map.of()));
        field(host, "configLive", false);
        assertEquals("ALLOWED_NATIVE", host.accountDecision(UID, target, "ACCOUNT_ADD", false));
    }

    @Test public void autostartRejectsMissingOptInAndUsesKnownBootSnapshotBeforeLiveConfig() throws Exception {
        var on = new BackgroundPolicy.AppRule(BackgroundPolicy.Mode.SMART, null, Map.of(), true, false, false, true, Set.of());
        var saved = new BackgroundPolicy.Settings(true, true, Map.of());
        Map<Integer, String> installed = Map.of(UID, "example.app", OTHER, "example.other");
        Class<?> snapshot = Class.forName(BackgroundHost.class.getName() + "$Snapshot");
        var constructor = snapshot.getDeclaredConstructor(BackgroundPolicy.Settings.class, Map.class, Map.class);
        constructor.setAccessible(true);
        field(host, "state", constructor.newInstance(saved, installed, Map.of()));
        var target = new ApplicationInfo();
        target.uid = OTHER;
        target.packageName = "example.other";
        var caller = new ApplicationInfo();
        caller.uid = UID;
        caller.packageName = "example.app";
        assertTrue(host.bootPolicyConfigured());
        assertFalse(host.bootAutostartRule(target).autostart());
        assertFalse(host.systemAutostartReady());
        assertFalse(host.blocksColdStart(caller, target));
        field(host, "configLive", true);
        assertTrue(host.systemAutostartReady());
        assertTrue(host.blocksColdStart(caller, target));
        assertFalse(host.blocksColdStart(target, target));
        host.playback(Set.of(OTHER));
        assertFalse(host.blocksColdStart(caller, target));
        host.playback(Set.of());
        host.gps(Set.of(OTHER));
        assertFalse(host.blocksColdStart(caller, target));
        host.gps(Set.of());
        var keep = new BackgroundPolicy.AppRule(BackgroundPolicy.Mode.SMART, null, Map.of(), true, true, false, false, Set.of());
        field(host, "state", constructor.newInstance(new BackgroundPolicy.Settings(true, true, Map.of(target.packageName, keep)), installed, Map.of()));
        assertFalse(host.blocksColdStart(caller, target));
        field(host, "state", constructor.newInstance(saved, installed, Map.of()));
        var optedIn = Map.of("example.other", on);
        field(host, "state", constructor.newInstance(new BackgroundPolicy.Settings(true, true, optedIn), installed, Map.of()));
        assertTrue(host.bootAutostartRule(target).autostart());
        assertTrue(host.blocksColdStart(caller, target));
        field(host, "state", constructor.newInstance(new BackgroundPolicy.Settings(true, false, optedIn), installed, Map.of()));
        assertNull(host.bootAutostartRule(target));
        assertFalse(host.systemAutostartReady());
        assertTrue(host.rule(target).autostart()); // retained while the global toggle is off
        assertTrue(host.coldPolicyReady());
        assertTrue(host.blocksColdStart(caller, target));
        field(host, "state", constructor.newInstance(saved, installed, Map.of()));
        visibleWindows(UID);
        assertFalse(host.blocksColdStart(caller, target));
        target.uid = UID;
        assertNull(host.bootAutostartRule(target)); // mismatched identity
        target.uid = OTHER;
        target.flags = ApplicationInfo.FLAG_SYSTEM;
        assertNull(host.bootAutostartRule(target));
        target.flags = 0;
        field(host, "state", constructor.newInstance(new BackgroundPolicy.Settings(false, true, saved.rules()), installed, Map.of()));
        assertNull(host.bootAutostartRule(target));
        assertFalse(host.systemAutostartReady());
        assertFalse(host.coldPolicyReady());
        Field empty = BackgroundHost.class.getDeclaredField("EMPTY");
        empty.setAccessible(true);
        field(host, "state", empty.get(null));
        assertFalse(host.bootPolicyConfigured());
        assertNull(host.bootAutostartRule(target));
    }

    @Test public void bootGateDoesNotConfuseTargetedReplayOrOtherCallersWithOriginalBoot() {
        Intent boot = new Intent(Intent.ACTION_BOOT_COMPLETED);
        assertTrue(BackgroundBootAccess.isOwnerBoot(boot, 0, 1000, 200, 200, null, null));
        assertFalse(BackgroundBootAccess.isOwnerBoot(boot, 10, 1000, 200, 200, null, null));
        assertFalse(BackgroundBootAccess.isOwnerBoot(boot, 0, 1000, 201, 200, null, null));
        assertFalse(BackgroundBootAccess.isOwnerBoot(boot, 0, UID, 200, 200, null, null));
        assertFalse(BackgroundBootAccess.isOwnerBoot(boot.setPackage("example.app"), 0, 1000, 200, 200, null, null));
    }

    @Test public void hiddenWindowNeedsKnownWorkSignalsAndAnIdleOwner() throws Exception {
        assertEquals(Eligibility.ALLOWED, windows.parking(UID));
        host.playback(Set.of(UID));
        assertEquals(Eligibility.DENIED, windows.parking(UID));
        host.playback(Set.of());
        host.gps(Set.of(UID));
        assertEquals(Eligibility.DENIED, windows.parking(UID));
        host.gps(Set.of());
        field(host, "gpsReady", false);
        assertEquals(Eligibility.UNKNOWN, windows.parking(UID));
    }

    @Test public void handoffProtectsBothOwnersAndReleasesOnlyTheFinishedOwner() {
        visibleWindows(UID, OTHER, UID, -1, 1000, 110123);
        assertTrue(host.foreground(UID)); assertTrue(host.foreground(OTHER));
        assertTrue(windows.protectsFromCleanup(UID));
        assertFalse(host.foreground(110123)); assertFalse(host.canLimitWakeLock(UID));
        long generation = host.foregroundChange(UID);
        visibleWindows(OTHER);
        assertFalse(host.foreground(UID)); assertTrue(host.foreground(OTHER));
        assertFalse(windows.protectsFromCleanup(UID));
        assertTrue(host.canLimitWakeLock(UID)); assertTrue(host.foregroundChange(UID) > generation);
        visibleWindows(); assertFalse(host.foreground(OTHER));
    }

    @Test public void repeatedFramesDoNotRestartTheBackgroundDeadline() {
        visibleWindows(UID);
        long generation = host.foregroundChange(UID);
        visibleWindows(UID, UID);
        assertEquals(generation, host.foregroundChange(UID));
        visibleWindows();
        generation = host.foregroundChange(UID);
        visibleWindows(UID); visibleWindows();
        assertTrue(host.foregroundChange(UID) > generation);
    }

    @Test public void WorkStartAndEndRefreshWakeLockProtection() {
        long generation = host.foregroundChange(UID);
        host.playback(Set.of(UID));
        assertFalse(host.canLimitWakeLock(UID)); assertTrue(host.foregroundChange(UID) > generation);
        long active = host.foregroundChange(UID);
        host.playback(Set.of());
        assertTrue(host.foregroundChange(UID) > active); assertTrue(host.canLimitWakeLock(UID));
        active = host.foregroundChange(UID);
        host.gps(Set.of(UID)); assertFalse(host.canLimitWakeLock(UID));
        host.gps(Set.of());
        assertTrue(host.foregroundChange(UID) > active); assertTrue(host.canLimitWakeLock(UID));
    }
}
