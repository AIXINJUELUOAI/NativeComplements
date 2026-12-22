package dev.local.sunwindowdemo.features.background;

import dev.local.sunwindowdemo.contracts.BackgroundProtection.Eligibility;
import dev.local.sunwindowdemo.features.background.StartupControl.Path;

import android.Manifest;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.ResolveInfo;
import android.content.pm.ServiceInfo;
import android.provider.Settings;
import android.view.inputmethod.InputMethod;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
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
        BackgroundHost.install(null, empty, messages::add, new StartupControl());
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
        Class<?> owner = target == null ? BackgroundHost.class : target.getClass();
        Field field = owner.getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }

    @Before public void setup() throws Exception {
        Constructor<BackgroundHost> constructor = BackgroundHost.class.getDeclaredConstructor(Consumer.class, StartupControl.class);
        constructor.setAccessible(true);
        host = constructor.newInstance((Consumer<String>) message -> {}, new StartupControl());
        for (var path : new Path[]{Path.BOOT, Path.ACTIVITY, Path.SERVICE_BIND, Path.RECENTS}) {
            host.startup.control.capability(path, StartupControl.Capability.READY);
        }
        Field live = BackgroundHost.class.getDeclaredField("live");
        live.setAccessible(true); previous = live.get(null); live.set(null, host);
        Class<?> snapshot = Class.forName(BackgroundHost.class.getName() + "$Snapshot");
        Constructor<?> state = snapshot.getDeclaredConstructor(Map.class, Map.class);
        state.setAccessible(true);
        field(host, "state", state.newInstance(Map.of(UID, "example.app", OTHER, "example.other"), Map.of()));
        field(host, "uidStateReady", true); field(host, "visibilityReady", true);
        field(host, "playbackReady", true); field(host, "gpsReady", true);
    }

    @After public void cleanup() throws Exception {
        windows.close();
        field(null, "live", previous);
        host.worker.removeCallbacksAndMessages(null);
        host.worker.getLooper().quitSafely();
    }

    private static ApplicationInfo app(int uid, String name) {
        var app = new ApplicationInfo();
        app.uid = uid;
        app.packageName = name;
        return app;
    }

    private void startup(boolean live, StartupControl.Mode mode) {
        var target = new StartupControl.Identity("example.other", OTHER, 42);
        var source = new StartupControl.Identity("example.app", UID, 43);
        host.startup.control.configure(new StartupControl.Settings(true,
                 mode == StartupControl.Mode.ALLOW ? Set.of(target.pkg()) : Set.of()), Map.of(OTHER, target, UID, source), live);
        host.startup.control.arbitration(StartupControl.Arbitration.AVAILABLE);
    }

    private StartupControl.Mode boot(ApplicationInfo target) {
        return host.launch(Path.BOOT, target, null, target.packageName, StartupControl.Origin.SELF_START);
    }

    @Test public void newBackgroundExecutionDoesNotInheritAnEarlierForegroundSession() {
        var target = app(OTHER, "example.other");
        startup(true, StartupControl.Mode.ALLOW);
        assertFalse(host.blocksBackgroundStart(Path.ACTIVITY, UID, target, null, target.packageName));
        startup(true, StartupControl.Mode.DENY);
        assertTrue(host.blocksBackgroundStart(Path.ACTIVITY, UID, target, null, target.packageName));
        assertTrue(host.blocksBackgroundStart(Path.ACTIVITY, OTHER, target, null, target.packageName + ":worker"));
        visibleWindows(UID);
        assertFalse(host.blocksBackgroundStart(Path.ACTIVITY, UID, target, null, target.packageName));
        visibleWindows();
        assertTrue(host.blocksBackgroundStart(Path.ACTIVITY, UID, target, null, target.packageName));
        visibleWindows(OTHER);
        assertTrue(host.blocksBackgroundStart(Path.ACTIVITY, UID, target, null, target.packageName + ":provider"));
        visibleWindows();
        host.playback(Set.of(UID));
        assertTrue(host.blocksBackgroundStart(Path.ACTIVITY, UID, target, null, target.packageName));
        startup(false, StartupControl.Mode.DENY);
        assertFalse(host.blocksBackgroundStart(Path.ACTIVITY, UID, target, null, target.packageName));
    }

    @Test public void startupNeedsLiveConfigAndHonorsThanoxAndExplicitModes() {
        var target = app(OTHER, "example.other");
        assertEquals(StartupControl.Mode.NATIVE, boot(target));
        startup(false, StartupControl.Mode.ALLOW);
        assertEquals(StartupControl.Mode.NATIVE, boot(target));
        assertFalse(host.startupLive());
        assertFalse(host.blocksBackgroundStart(Path.ACTIVITY, UID, target, null, target.packageName));
        startup(true, StartupControl.Mode.DENY);
        assertEquals(StartupControl.Mode.DENY, boot(target));
        assertTrue(host.startupLive());
        assertTrue(host.blocksBackgroundStart(Path.ACTIVITY, UID, target, null, target.packageName));
        assertTrue(host.blocksBackgroundStart(Path.ACTIVITY, OTHER, target, null, target.packageName));
        host.startup.control.restoreStops(Set.of(), true);
        startup(true, StartupControl.Mode.ALLOW);
        assertFalse(host.blocksBackgroundStart(Path.ACTIVITY, UID, target, null, target.packageName));
        assertEquals(StartupControl.Mode.ALLOW, boot(target));
        startup(true, StartupControl.Mode.DENY);
        assertTrue(host.blocksBackgroundStart(Path.ACTIVITY, UID, target, null, target.packageName));
        visibleWindows(UID);
        assertFalse(host.blocksBackgroundStart(Path.ACTIVITY, UID, target, null, target.packageName));
        target.uid = UID;
        assertEquals(StartupControl.Mode.NATIVE, boot(target));
        target.uid = OTHER;
        host.startup.control.arbitration(StartupControl.Arbitration.THANOX);
        assertEquals(StartupControl.Mode.NATIVE, boot(target));
        assertFalse(host.startupLive());
        startup(false, StartupControl.Mode.ALLOW);
        assertEquals(StartupControl.Mode.NATIVE, boot(target));
    }

    @Test public void verifiedStartsAndDismissalStillWorkWithoutKeepAliveOrVisibilityAdapters() throws Exception {
        field(host, "uidStateReady", false);
        field(host, "visibilityReady", false);
        var target = app(OTHER, "example.other");
        startup(true, StartupControl.Mode.DENY);
        assertTrue(host.startupLive());
        assertFalse(host.strictSignalsReady());
        assertFalse(host.startup.control.stopStateKnown());
        assertEquals(StartupControl.Mode.DENY, boot(target));
        assertEquals(StartupControl.Mode.DENY, host.launch(Path.SERVICE_BIND, target, "example.other/.Listener", "example.other:aux",
                StartupControl.Origin.ASSOCIATED_WAKE));
        assertEquals(StartupControl.Mode.NATIVE, host.launch(Path.SERVICE_BIND, target, "example.other/.Companion", "example.other:aux",
                StartupControl.Origin.ACTIVE_SESSION));
        assertFalse(host.blocksBackgroundStart(Path.ACTIVITY, UID, target, null, target.packageName));
        var owner = host.startup.target(target);
        var dismissal = host.startup.control.cardDismissed(owner);
        assertEquals(StartupExecution.StopReceipt.NATIVE_RETURNED,
                StartupExecution.stopAfterRemoval(host.startup.control, dismissal, app -> {
                    assertEquals(owner, app);
                    return StartupExecution.StopReceipt.NATIVE_RETURNED;
                }));
        assertFalse(host.protects(OTHER));
    }

    @Test public void reusedTaskIdCannotBeConsumedByAStaleRemovalOrOwnerChange() {
        var cards = new StartupLifecycleAccess.Cards();
        var first = new Object();
        var replacement = new Object();
        cards.added(21, first, UID);
        cards.added(21, replacement, UID);
        cards.ownerChanged(21, first, OTHER);
        assertEquals(-1, cards.removed(21, first));
        assertEquals(UID, cards.owner(21, replacement));
        cards.ownerChanged(21, replacement, OTHER);
        assertEquals(OTHER, cards.removed(21, replacement));
        assertEquals(-1, cards.removed(21, replacement));
    }

    @Test public void currentInputMethodIsAllowedWithItsSavedSwitchOffOnlyWhileSelected() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        var first = new StartupControl.Identity("example.ime", UID, 42);
        var second = new StartupControl.Identity("example.other.ime", OTHER, 43);
        String firstId = inputMethod(context, first, Manifest.permission.BIND_INPUT_METHOD);
        String secondId = inputMethod(context, second, Manifest.permission.BIND_INPUT_METHOD);
        var identities = Map.of(UID, first, OTHER, second);
        var saved = new StartupControl.Settings(true, Set.of());
        var control = host.startup.control;
        control.restoreStops(Set.of(), true);
        control.arbitration(StartupControl.Arbitration.AVAILABLE);

        Settings.Secure.putString(context.getContentResolver(), Settings.Secure.DEFAULT_INPUT_METHOD, firstId);
        host.startup.readInputMethod(first.user(), context, identities);
        control.configure(saved, identities, false);
        assertEquals(StartupControl.Mode.NATIVE, control.launch(Path.BOOT, first, null, null, StartupControl.Origin.SELF_START));
        control.configure(saved, identities, true);
        assertEquals(StartupControl.Mode.ALLOW, control.launch(Path.BOOT, first, null, null, StartupControl.Origin.SELF_START));
        assertEquals(StartupControl.Mode.DENY, control.launch(Path.BOOT, second, null, null, StartupControl.Origin.SELF_START));
        assertTrue(control.recordStop(new StartupControl.Stop(first, StartupControl.Kind.PACKAGE, "")));
        assertEquals(StartupControl.Mode.DENY, control.launch(Path.BOOT, first, null, null, StartupControl.Origin.SELF_START));

        Settings.Secure.putString(context.getContentResolver(), Settings.Secure.DEFAULT_INPUT_METHOD, secondId);
        host.startup.readInputMethod(first.user(), context, identities);
        assertEquals(StartupControl.Mode.DENY, control.launch(Path.BOOT, first, null, null, StartupControl.Origin.SELF_START));
        assertEquals(StartupControl.Mode.ALLOW, control.launch(Path.BOOT, second, null, null, StartupControl.Origin.SELF_START));
        assertTrue(saved.allowed().isEmpty());

        inputMethod(context, second, null);
        host.startup.readInputMethod(first.user(), context, identities);
        assertEquals(StartupControl.Mode.DENY, control.launch(Path.BOOT, second, null, null, StartupControl.Origin.SELF_START));
    }

    private static String inputMethod(Context context, StartupControl.Identity identity, String permission) {
        var component = new ComponentName(identity.pkg(), identity.pkg() + ".Keyboard");
        var info = new ServiceInfo();
        info.applicationInfo = app(identity.uid(), identity.pkg());
        info.packageName = identity.pkg();
        info.name = component.getClassName();
        info.permission = permission;
        var resolved = new ResolveInfo();
        resolved.serviceInfo = info;
        Shadows.shadowOf(context.getPackageManager()).setResolveInfosForIntent(
                new Intent(InputMethod.SERVICE_INTERFACE).setPackage(identity.pkg()), List.of(resolved));
        return component.flattenToShortString();
    }

    @Test public void bootGateDoesNotConfuseTargetedReplayOrOtherCallersWithOriginalBoot() {
        Intent boot = new Intent(Intent.ACTION_BOOT_COMPLETED);
        assertTrue(BackgroundBootAccess.isUserBoot(boot, 0, 1000, 200, 200, null, null));
        assertTrue(BackgroundBootAccess.isUserBoot(boot, 10, 1000, 200, 200, null, null));
        assertFalse(BackgroundBootAccess.isUserBoot(boot, 0, 1000, 201, 200, null, null));
        assertFalse(BackgroundBootAccess.isUserBoot(boot, 0, UID, 200, 200, null, null));
        assertFalse(BackgroundBootAccess.isUserBoot(boot.setPackage("example.app"), 0, 1000, 200, 200, null, null));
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
