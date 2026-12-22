package dev.local.sunwindowdemo.features.background;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.ProviderInfo;
import android.os.Bundle;
import android.os.Process;
import android.os.UserManager;
import android.provider.Settings;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowBinder;
import java.util.ArrayList;
import java.util.List;
import static dev.local.sunwindowdemo.features.background.StartupControl.Arbitration.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public class StartupProviderTest {
    private static final String APP = "example.startup";
    private Context context;
    private BackgroundProvider provider;

    @Before public void setup() {
        context = RuntimeEnvironment.getApplication();
        BackgroundStore.prefs(context).edit().clear().commit();
        Settings.Global.putInt(context.getContentResolver(), Settings.Global.BOOT_COUNT, 82);
        provider = newProvider();
        install(APP, 11001, 0);
    }

    @After public void cleanup() { ShadowBinder.setCallingUid(Process.myUid()); }

    private BackgroundProvider newProvider() {
        BackgroundProvider result = new BackgroundProvider();
        ProviderInfo info = new ProviderInfo();
        info.authority = BackgroundStore.URI.getAuthority();
        result.attachInfo(context, info);
        return result;
    }

    private void install(String pkg, int uid, int flags) {
        PackageInfo info = new PackageInfo();
        info.packageName = pkg;
        info.firstInstallTime = 10;
        info.applicationInfo = new ApplicationInfo();
        info.applicationInfo.packageName = pkg;
        info.applicationInfo.uid = uid;
        info.applicationInfo.flags = flags;
        Shadows.shadowOf(context.getPackageManager()).installPackage(info);
    }

    private boolean report(StartupControl.Arbitration status) {
        ShadowBinder.setCallingUid(Process.SYSTEM_UID);
        return provider.call(BackgroundStore.REPORT_STARTUP_STATUS, status.name(), null).getBoolean("saved");
    }

    private void enable(String pkg) {
        ShadowBinder.setCallingUid(context.getApplicationInfo().uid);
        Bundle extras = new Bundle();
        extras.putBoolean("enabled", true);
        provider.call(BackgroundStore.SET_AUTOSTART, pkg, extras);
    }

    private Bundle view() {
        ShadowBinder.setCallingUid(context.getApplicationInfo().uid);
        return provider.call(BackgroundStore.STARTUP_STATUS, null, null);
    }

    @Test public void bothInstallationAndRunningEvidenceAreRequired() {
        assertEquals(AVAILABLE, StartupControl.thanoxEvidence(false, false, false));
        assertEquals(UNKNOWN, StartupControl.thanoxEvidence(false, true, false));
        assertEquals(UNKNOWN, StartupControl.thanoxEvidence(true, false, false));
        assertEquals(AVAILABLE, StartupControl.thanoxEvidence(true, false, true));
        assertEquals(THANOX, StartupControl.thanoxEvidence(true, true, false));
    }

    @Test public void activationWinsBeforeOrAfterAnEnableAndSurvivesProviderRecreation() throws Exception {
        var prefs = BackgroundStore.prefs(context);
        prefs.edit().putBoolean("enabled", true).putBoolean("autostart_enabled", true)
                .putString("rules", "{\"example.startup\":{\"mode\":\"DENY\",\"autostart\":true}}").commit();
        assertTrue(report(UNKNOWN));
        assertTrue(view().getStringArrayList("allowed").contains(APP));
        var config = provider.call("read", null, null);
        assertFalse(config.getBoolean("enabled"));
        assertFalse(config.getBoolean("autostart_enabled"));
        assertTrue(prefs.getBoolean("enabled", false));
        assertTrue(report(THANOX));
        assertEquals(THANOX.name(), view().getString("status"));
        assertNull(view().getStringArrayList("allowed"));
        var rule = new JSONObject(prefs.getString("rules", "{}")).getJSONObject(APP);
        assertFalse(rule.getBoolean("autostart"));
        assertEquals("DENY", rule.getString("mode"));

        provider = newProvider();
        enable(APP);
        assertEquals(THANOX.name(), view().getString("status"));
        assertFalse(BackgroundStore.startupSettings(context).allowed().contains(APP));
        assertTrue(report(UNKNOWN)); // e.g. the package is now absent but the old Binder still exists.
        assertFalse(view().getStringArrayList("allowed").contains(APP));
        enable(APP);
        assertTrue(view().getStringArrayList("allowed").contains(APP));
    }

    @Test public void confirmedStateDoesNotCarryToAnotherBoot() {
        enable(APP);
        assertTrue(report(THANOX));
        Settings.Global.putInt(context.getContentResolver(), Settings.Global.BOOT_COUNT, 83);
        provider = newProvider();
        assertEquals(UNKNOWN.name(), view().getString("status"));
        assertFalse(view().getStringArrayList("allowed").contains(APP));
        enable(APP);
        assertTrue(view().getStringArrayList("allowed").contains(APP));
    }

    @Test public void providerRejectsForeignWritersAndIneligibleTargets() {
        install("example.system", 11002, ApplicationInfo.FLAG_SYSTEM);
        install("example.shared", 11003, 0);
        install("example.other", 11003, 0);
        enable("example.system");
        enable("example.shared");
        assertTrue(view().getStringArrayList("allowed").isEmpty());
        assertThrows(SecurityException.class, () -> provider.call(BackgroundStore.REPORT_STARTUP_STATUS, THANOX.name(), null));
        ShadowBinder.setCallingUid(99999);
        assertThrows(SecurityException.class, () -> provider.call(BackgroundStore.SET_AUTOSTART, APP, new Bundle()));
    }

    @Test public void clonePreferenceRequiresThePublishedProfileAndDoesNotChangeTheLocalSwitch() {
        var clone = StartupUserAccess.handle(11);
        var users = Shadows.shadowOf(context.getSystemService(UserManager.class));
        long serial = users.addUserProfile(clone);
        var profile = new BackgroundStore.Profile(11, serial, "测试资料", List.of(APP), AVAILABLE, null);
        var scopes = new ArrayList<>(List.of(profile.encode()));
        var publication = new Bundle();
        publication.putParcelableArrayList(BackgroundStore.STARTUP_PROFILES, scopes);
        publication.putString(BackgroundStore.STARTUP_USER_NAME, "测试用户");
        ShadowBinder.setCallingUid(Process.SYSTEM_UID);
        assertTrue(provider.call(BackgroundStore.REPORT_STARTUP_STATUS, AVAILABLE.name(), publication).getBoolean("saved"));
        var request = new Bundle();
        request.putInt("user", 11);
        request.putLong("serial", serial);
        request.putBoolean("enabled", true);
        ShadowBinder.setCallingUid(11001);
        assertThrows(SecurityException.class, () -> provider.call(BackgroundStore.SET_PROFILE_AUTOSTART, APP, request));
        ShadowBinder.setCallingUid(context.getApplicationInfo().uid);
        assertEquals("测试用户", view().getString(BackgroundStore.STARTUP_USER_NAME));
        assertEquals("测试资料", view().getParcelableArrayList(BackgroundStore.STARTUP_PROFILES, Bundle.class)
                .get(0).getString(BackgroundStore.STARTUP_USER_NAME));
        assertFalse(provider.call(BackgroundStore.SET_PROFILE_AUTOSTART, "example.unknown", request).getBoolean("saved"));
        assertTrue(provider.call(BackgroundStore.SET_PROFILE_AUTOSTART, APP, request).getBoolean("saved"));
        assertFalse(BackgroundStore.startupSettings(context).allowed().contains(APP));
        assertTrue(BackgroundStore.profileSettings(BackgroundStore.startupConfig(context), serial).allowed().contains(APP));
        users.setSerialNumberForUser(clone, serial + 1);
        assertFalse(provider.call(BackgroundStore.SET_PROFILE_AUTOSTART, APP, request).getBoolean("saved"));
        assertTrue(view().getParcelableArrayList(BackgroundStore.STARTUP_PROFILES, Bundle.class).isEmpty());
        assertTrue(BackgroundStore.profileSettings(BackgroundStore.startupConfig(context), serial + 1).allowed().isEmpty());
    }
}
