package dev.local.sunwindowdemo.features.background;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.os.Process;
import android.os.Bundle;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import static dev.local.sunwindowdemo.features.background.BackgroundPolicy.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public final class BackgroundPolicyTest {
    private static final String QQ = "com.tencent.mobileqq";
    private static final String PUSH = QQ + ":MSF";
    private static final String DOUYIN = "com.ss.android.ugc.aweme";

    @Test public void wakeLockRulesDefaultOnAndPublishExceptions() {
        Context context = RuntimeEnvironment.getApplication();
        assertTrue(BackgroundStore.wakeLockSettings(context).enabled());
        assertEquals(BackgroundStore.DEFAULT_WAKE_LOCK_RULE, BackgroundStore.wakeLockSettings(new Bundle()).rule(QQ));
        assertFalse(BackgroundStore.wakeLockSettings((Bundle) null).enabled());
        var douyin = new BackgroundStore.WakeLockRule(0, 5, 30);
        BackgroundStore.wakeLockRule(context, DOUYIN, douyin);
        BackgroundStore.wakeLockRule(context, QQ, null);
        var snapshot = BackgroundStore.wakeLockSettings(BackgroundStore.read(context));
        assertEquals(douyin, snapshot.rule(DOUYIN));
        assertNull(snapshot.rule(QQ));
        assertFalse(BackgroundStore.settings(context).enabled());
        BackgroundStore.wakeLocksEnabled(context, false);
        assertFalse(BackgroundStore.wakeLockSettings(context).enabled());
        BackgroundStore.wakeLocksEnabled(context, true);
        assertNull(BackgroundStore.wakeLockSettings(context).rule(QQ));
        BackgroundStore.wakeLockRule(context, QQ, BackgroundStore.DEFAULT_WAKE_LOCK_RULE);
        assertEquals(BackgroundStore.DEFAULT_WAKE_LOCK_RULE, BackgroundStore.wakeLockSettings(context).rule(QQ));
    }



    @Test public void permanentDeviceIdleExemptionOnlyChangesInheritedSmartBehavior() {
        Bundle saved = new Bundle();
        saved.putString("rules", """
            {"example.smart":{"processes":{"example.smart:worker":"FREEZE"}},
             "example.batch":{"batch":"FREEZE"}, "example.restricted":{"mode":"DENY"},
             "example.system":{"mode":"ALLOW"}}
            """);
        var settings = BackgroundStore.settings(saved);
        String smart = "example.smart";
        assertTrue(inheritsSmart(settings.rule(smart), smart));
        assertEquals(Action.ALLOW, action(settings.rule(smart), smart, smart, smart, true));
        assertEquals(Action.FREEZE, action(settings.rule(smart), smart, smart, smart, false));
        assertFalse(inheritsSmart(settings.rule(smart), smart + ":worker"));
        assertEquals(Action.FREEZE, action(settings.rule(smart), smart, smart + ":worker", smart, true));
        for (String pkg : List.of("example.batch", "example.restricted")) {
            assertFalse(inheritsSmart(settings.rule(pkg), pkg));
            assertEquals(Action.FREEZE, action(settings.rule(pkg), pkg, pkg, pkg, true));
        }
        String allow = "example.system";
        assertFalse(inheritsSmart(settings.rule(allow), allow));
        assertNull(action(settings.rule(allow), allow, allow, allow, true));
    }

    @Test public void oldKillingRulesMigrateWithoutAddingAKillOrChangingExplicitAllow() {
        Bundle saved = new Bundle();
        saved.putString("rules", """
            {"example.app":{"mode":"SYSTEM","processes":{
              "example.app:formerReclaim":"RECLAIM", "example.app:formerTrim":"TRIM",
              "example.app:push":"ALLOW", "example.app":"RECLAIM"}}}
            """);
        var rule = BackgroundStore.settings(saved).rule("example.app");
        assertEquals(Mode.ALLOW, rule.mode());
        assertEquals(Map.of("example.app:formerReclaim", Action.FREEZE, "example.app:push", Action.ALLOW), rule.actions());
    }

    @Test public void autostartRequiresExplicitBooleanOptIn() {
        Context context = RuntimeEnvironment.getApplication();
        BackgroundStore.prefs(context).edit().putString("rules", """
            {"com.tencent.mobileqq":{"restrict_boot":false},"example.malformed":{"autostart":"true"}}
            """).commit();
        assertFalse(BackgroundStore.settings(context).rule(QQ).autostart());
        assertFalse(BackgroundStore.settings(context).rule(DOUYIN).autostart());
        assertFalse(BackgroundStore.settings(context).rule("example.malformed").autostart());
        BackgroundStore.enabled(context, true);
        assertFalse(BackgroundStore.settings(context).autostartEnabled());
        assertFalse(BackgroundStore.settings(context).managesAutostart());
        BackgroundStore.autostart(context, QQ, true);
        BackgroundStore.autostartEnabled(context, true);
        var settings = BackgroundStore.settings(BackgroundStore.read(context));
        assertTrue(settings.managesAutostart());
        assertTrue(settings.rule(QQ).autostart());
        assertFalse(settings.rule(DOUYIN).autostart());
        BackgroundStore.autostartEnabled(context, false);
        assertFalse(BackgroundStore.settings(context).managesAutostart());
        assertTrue(BackgroundStore.settings(context).rule(QQ).autostart());
        BackgroundStore.autostart(context, QQ, false);
        assertFalse(BackgroundStore.settings(context).rule(QQ).autostart());
    }

    @Test public void retiredBindingSettingDoesNotChangeAutostart() {
        Bundle config = new Bundle();
        config.putString("rules", """
            {"example.restricted":{"autostart":true,"restrict_background_bind":true},
             "example.legacy":{"restrict_background_bind":true}}
            """);
        var settings = BackgroundStore.settings(config);
        assertTrue(settings.rule("example.restricted").autostart());
        assertFalse(settings.rule("example.legacy").autostart());
    }

    @Test public void onlyUnambiguousRecurringSyncEntersSystemColdGate() {
        Bundle extras = new Bundle();
        assertTrue(BackgroundBindAccess.periodicSync(true, -4, 4, -1, 0, 0, false, extras));
        assertTrue(BackgroundBindAccess.systemColdBind("SYNC_PERIODIC", "android.permission.BIND_SYNC_ADAPTER", true, 0x15, 0));
        assertFalse(BackgroundBindAccess.systemColdBind("SYNC_PROBE", null, true, 0x15, 0));
        assertFalse(BackgroundBindAccess.periodicSync(false, -8, 0, -1, 0, 0, false, extras));
        assertFalse(BackgroundBindAccess.periodicSync(true, -4, 4, -1, 1, 0, false, extras));
        assertFalse(BackgroundBindAccess.periodicSync(true, -4, 4, -1, 0, 0, true, extras));
        extras.putBoolean("force", true);
        assertFalse(BackgroundBindAccess.periodicSync(true, -4, 4, -1, 0, 0, false, extras));
    }

    @Test public void verifiedSystemBindingsExcludeUserInitiatedAndSystemRoleServices() {
        long ordinary = android.content.Context.BIND_AUTO_CREATE;
        long job = ordinary | android.content.Context.BIND_NOT_FOREGROUND
            | android.content.Context.BIND_NOT_PERCEPTIBLE | 0x8000;
        int background = Intent.FLAG_FROM_BACKGROUND;
        String permission = "android.permission.BIND_JOB_SERVICE";
        assertEquals("JOB", BackgroundBindAccess.serviceRoute(false, permission, null));
        assertTrue(BackgroundBindAccess.systemColdBind("JOB", permission, true, job, background));
        assertFalse(BackgroundBindAccess.systemColdBind("JOB", permission, true, job | 0x10000, background));
        assertFalse(BackgroundBindAccess.systemColdBind("JOB", permission, false, job, background));
        assertFalse(BackgroundBindAccess.systemColdBind("JOB", permission, true, job, 0));
        assertTrue(BackgroundBindAccess.systemColdBind("BOUND_SERVICE", null, true, ordinary, background));
        assertFalse(BackgroundBindAccess.systemColdBind("BOUND_SERVICE", "example.permission", true, ordinary, background));
        assertEquals("ACCOUNT", BackgroundBindAccess.serviceRoute(false, null, "android.accounts.AccountAuthenticator"));
        assertFalse(BackgroundBindAccess.systemColdBind("ACCOUNT", null, true, ordinary, background));
        assertFalse(BackgroundBindAccess.systemColdBind("SYNC", null, true, ordinary, background));
    }

    @Test public void accountDiagnosticsUseExactComponentsAndDoNotEnableColdDenial() {
        String action = "android.accounts.AccountAuthenticator";
        var idlefish = ComponentName.unflattenFromString("com.taobao.idlefish/.alive.PushAliveAccountService");
        var taobao = ComponentName.unflattenFromString("com.taobao.taobao/com.taobao.alv.account.AuthService");
        assertTrue(BackgroundBindAccess.accountProbeTarget(action, idlefish));
        assertTrue(BackgroundBindAccess.accountProbeTarget(action, taobao));
        assertFalse(BackgroundBindAccess.accountProbeTarget(action, new ComponentName("me.ele", taobao.getClassName())));
        assertFalse(BackgroundBindAccess.accountProbeTarget("other.action", taobao));
        assertFalse(BackgroundBindAccess.accountProbeTarget(action, null));
        assertEquals("ACCOUNT_FEATURES", BackgroundBindAccess.accountRoute("getAccountByTypeAndFeatures"));
        assertEquals("ACCOUNT_LOGIN", BackgroundBindAccess.accountRoute("addAccountAsUser"));
        assertEquals("ACCOUNT_UNKNOWN", BackgroundBindAccess.accountRoute(null));
        assertFalse(BackgroundBindAccess.systemColdBind("ACCOUNT", "android.permission.BIND_ACCOUNT_AUTHENTICATOR",
            true, Context.BIND_AUTO_CREATE, Intent.FLAG_FROM_BACKGROUND));
    }

    @Test public void bootWhitelistOnlyInterceptsOwnerSystemServerBootDelivery() {
        Intent boot = new Intent(Intent.ACTION_BOOT_COMPLETED);
        int system = Process.SYSTEM_UID;
        assertTrue(BackgroundBootAccess.isOwnerBoot(boot, 0, system, 123, 123, null, null));
        assertTrue(BackgroundBootAccess.isOwnerBoot(new Intent(Intent.ACTION_LOCKED_BOOT_COMPLETED), 0, system, 123, 123, null, null));
        assertFalse(BackgroundBootAccess.isOwnerBoot(new Intent(boot).setPackage("example.app"), 0, system, 123, 123, null, null));
        assertFalse(BackgroundBootAccess.isOwnerBoot(boot, 10, system, 123, 123, null, null));
        assertFalse(BackgroundBootAccess.isOwnerBoot(boot, 0, system, -1, 123, null, null));
        assertFalse(BackgroundBootAccess.isOwnerBoot(boot, 0, 10123, 123, 123, null, null));
        assertFalse(BackgroundBootAccess.isOwnerBoot(boot, 0, system, 123, 123, "some.app", null));
        assertFalse(BackgroundBootAccess.isOwnerBoot(boot, 0, system, 123, 123, null, new Object()));
        assertFalse(BackgroundBootAccess.isOwnerBoot(new Intent(Intent.ACTION_MY_PACKAGE_REPLACED), 0, system, 123, 123, null, null));
    }

    @Test public void bulkAppliesToFutureProcessesAndSingleOverridesStayEditable() {
        Context context = RuntimeEnvironment.getApplication();
        assertFalse(BackgroundStore.settings(context).enabled());
        AppRule initial = BackgroundStore.settings(context).rule(QQ);
        assertEquals(Mode.SMART, initial.mode());
        assertEquals(Action.ALLOW, action(initial, QQ, PUSH, QQ));
        BackgroundStore.mode(context, QQ, Mode.SMART);

        BackgroundStore.batch(context, QQ, Action.FREEZE);
        AppRule frozen = BackgroundStore.settings(context).rule(QQ);
        assertEquals(Action.FREEZE, action(frozen, QQ, QQ, QQ));
        assertEquals(Action.FREEZE, action(frozen, QQ, PUSH, QQ));
        assertEquals(Action.FREEZE, action(frozen, QQ, QQ + ":future", QQ));

        BackgroundStore.process(context, QQ, PUSH, Action.ALLOW);
        AppRule override = BackgroundStore.settings(context).rule(QQ);
        assertEquals(Action.ALLOW, action(override, QQ, PUSH, QQ));
        assertEquals(Action.FREEZE, action(override, QQ, QQ, QQ));

        BackgroundStore.batch(context, QQ, null);
        assertEquals(Action.ALLOW, action(BackgroundStore.settings(context).rule(QQ), QQ, PUSH, QQ));
        BackgroundStore.mode(context, QQ, Mode.DENY);
        assertEquals(Action.FREEZE, action(BackgroundStore.settings(context).rule(QQ), QQ, PUSH, QQ));
    }

    @Test public void oldPreferencesKeepSavedModesAndProcessRules() {
        Bundle old = new Bundle();
        old.putBoolean("enabled", true);
        old.putBoolean("playback", false);
        old.putBoolean("gps", false);
        old.putBoolean("chain", true);
        old.putInt("freeze_delay", 60);
        old.putString("freezer", "KILL19");
        old.putString("rules", "{\"legacy.app\":{\"mode\":\"SYSTEM\",\"priority\":\"NORMAL\",\"processes\":{\"legacy.app:one\":\"FREEZE\"}},"
            + "\"override.only\":{\"processes\":{\"override.only:push\":\"ALLOW\"}}}");
        Settings upgraded = BackgroundStore.settings(old);
        assertTrue(upgraded.enabled());
        assertEquals(Action.FREEZE, action(upgraded.rule("legacy.app"), "legacy.app", "legacy.app:one", "legacy.app"));
        assertNull(action(upgraded.rule("legacy.app"), "legacy.app", "legacy.app:two", "legacy.app"));
        assertEquals(Mode.SMART, upgraded.rule("override.only").mode());
        assertEquals(Action.ALLOW, action(upgraded.rule("override.only"), "override.only", "override.only:push", "override.only"));
        assertEquals(Mode.SMART, upgraded.rule("new.app").mode());
        assertEquals(5000, BackgroundProcessAccess.FREEZE_DELAY_MS);

        Context context = RuntimeEnvironment.getApplication();
        BackgroundStore.recordProcess(context, "legacy.app", "legacy.app:live");
        assertTrue(BackgroundStore.observedProcesses(context, "legacy.app").contains("legacy.app:live"));
    }

    @Test public void processScopeRespectsExplicitActions() {
        ApplicationInfo app = new ApplicationInfo();
        app.uid = 10234;
        app.packageName = QQ;
        assertTrue(BackgroundStore.eligible(app));
        app.flags = ApplicationInfo.FLAG_SYSTEM;
        assertFalse(BackgroundStore.eligible(app));
        app.flags = ApplicationInfo.FLAG_UPDATED_SYSTEM_APP;
        assertFalse(BackgroundStore.eligible(app));
        app.flags = 0;
        app.uid += 100000;
        assertFalse(BackgroundStore.eligible(app));

    }

    @Test public void keepActiveAllowsMainByDefaultAndPreservesExplicitProcessActions() {
        Context context = RuntimeEnvironment.getApplication();
        String pkg = "user.example.app", push = pkg + ":push";
        assertFalse(BackgroundStore.settings(context).rule(pkg).keepActive());
        BackgroundStore.keepActive(context, pkg, true);
        AppRule selected = BackgroundStore.settings(context).rule(pkg);
        assertTrue(selected.keepActive());
        assertEquals(Action.ALLOW, action(selected, pkg, pkg, pkg));
        assertEquals(Action.FREEZE, action(selected, pkg, push, pkg));
        BackgroundStore.batch(context, pkg, Action.FREEZE);
        selected = BackgroundStore.settings(context).rule(pkg);
        assertEquals(Action.FREEZE, action(selected, pkg, pkg, pkg));
        BackgroundStore.process(context, pkg, push, Action.ALLOW);
        selected = BackgroundStore.settings(context).rule(pkg);
        assertEquals(Action.ALLOW, action(selected, pkg, push, pkg));
    }

    @Test public void keepActiveOverridesOldFreezeRulesUntilAnExplicitNewFreezeSelection() {
        Context context = RuntimeEnvironment.getApplication();
        BackgroundStore.batch(context, QQ, Action.FREEZE);
        BackgroundStore.process(context, QQ, PUSH, Action.FREEZE);
        BackgroundStore.keepActive(context, QQ, true);
        AppRule retained = BackgroundStore.settings(context).rule(QQ);
        assertEquals(Action.ALLOW, action(retained, QQ, QQ, QQ));
        assertEquals(Action.ALLOW, action(retained, QQ, PUSH, QQ));
        assertEquals(Action.FREEZE, action(retained, QQ, QQ + ":other", QQ));
        BackgroundStore.process(context, QQ, PUSH, Action.FREEZE);
        retained = BackgroundStore.settings(context).rule(QQ);
        assertFalse(retained.keepActive());
        assertEquals(Action.FREEZE, action(retained, QQ, PUSH, QQ));
    }

    @Test public void perProcessRetentionPreservesLegacyDefaultProcessAndDoesNotChangeFreezing() {
        Context context = RuntimeEnvironment.getApplication();
        String pkg = "user.protected.app", main = pkg + ":ui", worker = pkg + ":worker";
        assertFalse(BackgroundStore.settings(context).rule(pkg).protectsProcess(main, main));
        BackgroundStore.prefs(context).edit().putString("rules", "{\"user.protected.app\":{\"protect_background\":true}}").commit();
        AppRule legacy = BackgroundStore.settings(BackgroundStore.read(context)).rule(pkg);
        assertEquals(900, backgroundAdj(legacy, main, main, 999));
        assertEquals(999, backgroundAdj(legacy, worker, main, 999));
        assertEquals(999, backgroundAdj(legacy, pkg, main, 999));
        BackgroundStore.protectProcess(context, pkg, worker, main, true);
        AppRule rule = BackgroundStore.settings(BackgroundStore.read(context)).rule(pkg);
        assertEquals(Set.of(main, worker), rule.retainedProcesses());
        assertFalse(rule.keepActive());
        assertEquals(Action.FREEZE, action(rule, pkg, worker, main));
        assertEquals(900, backgroundAdj(rule, worker, main, 999));
        assertEquals(900, backgroundAdj(rule, main, main, 900));
        for (int adj : new int[]{-1000, 0, 200, 500, 850, 899, 1000, 1001})
            assertEquals(adj, backgroundAdj(rule, worker, main, adj));
        BackgroundStore.mode(context, pkg, Mode.ALLOW);
        BackgroundStore.batch(context, pkg, null);
        rule = BackgroundStore.settings(context).rule(pkg);
        assertNull(action(rule, pkg, worker, main));
        assertEquals(900, backgroundAdj(rule, worker, main, 950));
        BackgroundStore.protectProcess(context, pkg, main, main, false);
        BackgroundStore.protectProcess(context, pkg, worker, main, false);
        rule = BackgroundStore.settings(BackgroundStore.read(context)).rule(pkg);
        assertEquals(950, backgroundAdj(rule, main, main, 950)); // never resurrect the old main flag
        assertEquals(950, backgroundAdj(rule, worker, main, 950));
    }

    @Test public void observerKeepsResidentSwapAndMissingValuesSeparate() {
        var memory = BackgroundObserver.parseStatus(List.of("Uid:\t10225\t10225\t10225\t10225",
            "VmRSS:\t272192 kB", "VmSwap:\t851908 kB"));
        assertEquals(10225, memory.uid());
        assertEquals(272192, memory.ramKiB());
        assertEquals(851908, memory.swapKiB());
        assertEquals(-1, BackgroundObserver.parseStatus(List.of("VmRSS:\t0 kB")).swapKiB());
    }

    @Test public void douyinPlaybackOverrideOnlyAppliesInDenyAndKeepsProcessOverrides() {
        Context context = RuntimeEnvironment.getApplication();
        assertTrue(BackgroundStore.settings(context).rule(DOUYIN).playbackProtected());
        BackgroundStore.mode(context, DOUYIN, Mode.DENY);
        assertTrue(BackgroundStore.settings(context).rule(QQ).playbackProtected());
        BackgroundStore.batch(context, DOUYIN, Action.FREEZE);
        assertFalse(BackgroundStore.settings(context).rule(DOUYIN).playbackProtected());
        BackgroundStore.process(context, DOUYIN, DOUYIN + ":push", Action.ALLOW);
        BackgroundStore.protectPlayback(context, DOUYIN, true);
        AppRule rule = BackgroundStore.settings(context).rule(DOUYIN);
        assertTrue(rule.playbackProtected());
        assertEquals(Action.ALLOW, action(rule, DOUYIN, DOUYIN + ":push", DOUYIN));
        assertEquals(Action.FREEZE, action(rule, DOUYIN, DOUYIN, DOUYIN));
        BackgroundStore.protectPlayback(context, DOUYIN, false);
        BackgroundStore.mode(context, DOUYIN, Mode.SMART);
        assertTrue(BackgroundStore.settings(context).rule(DOUYIN).playbackProtected());
        BackgroundStore.mode(context, DOUYIN, Mode.ALLOW);
        assertTrue(BackgroundStore.settings(context).rule(DOUYIN).playbackProtected());
        BackgroundStore.mode(context, DOUYIN, Mode.DENY);
        assertFalse(BackgroundStore.settings(context).rule(DOUYIN).playbackProtected());
    }

    @Test public void signalJournalDistinguishesPidReuseAndExistingStops() throws Exception {
        String tail = " " + String.join(" ", Collections.nCopies(18, "0")) + " 123456 0";
        var paused = BackgroundFreezerAccess.parseStat("42 (name with a ) parenthesis) T" + tail);
        assertEquals(123456L, paused.start());
        assertTrue(paused.stopped());
        assertFalse(BackgroundFreezerAccess.parseStat("42 (name) S" + tail).stopped());
    }

    @Test public void staleMixerTracksRequireKnownOwnersAndIgnoreHistoricalEvents() {
        String live = """
             ## BEGIN thread dump
            Output thread 0x123, name AudioOut, tid 7, type 0 (MIXER):
              1 Tracks of which 0 are active
                Type     Id Active Client(pid/uid) Session Port Id S   PortMuted   Server FrmCnt  FrmRdy
                         68     no   10757/  10225     177      49 A         false 00000000   2658       0 f

             ## BEGIN setParameters dump
                Type     Id Active Client(pid/uid) Session Port Id S   PortMuted   Server FrmCnt  FrmRdy
                         68    yes   10757/  10225     177      49 A         false 00000017   2658       0 f
            """;
        var player = new BackgroundPlaybackAccess.Owner(10225, 10757, 177);
        var tracks = BackgroundPlaybackAccess.parseTracks(live);
        var frames = BackgroundPlaybackAccess.inactiveFrames(Set.of(player), tracks);
        assertEquals(1, frames.size());
        assertTrue(frames.containsValue("00000000"));
        assertTrue(BackgroundPlaybackAccess.inactiveFrames(Set.of(new BackgroundPlaybackAccess.Owner(10225, 10757, 57)), tracks).isEmpty());
        assertTrue(BackgroundPlaybackAccess.inactiveFrames(Set.of(player),
            BackgroundPlaybackAccess.parseTracks(live.replace("68     no", "68    yes"))).isEmpty());
        assertTrue(BackgroundPlaybackAccess.inactiveFrames(Set.of(player),
            BackgroundPlaybackAccess.parseTracks(live.replace("(MIXER)", "(OFFLOAD)"))).isEmpty());
    }
}
