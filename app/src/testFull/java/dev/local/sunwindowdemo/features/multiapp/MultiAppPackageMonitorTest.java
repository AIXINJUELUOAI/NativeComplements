package dev.local.sunwindowdemo.features.multiapp;

import android.content.Intent;
import android.net.Uri;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import static dev.local.sunwindowdemo.features.multiapp.MultiAppControl.PackageRemoval;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35, manifest = Config.NONE)
public class MultiAppPackageMonitorTest {
    private static final String USER_ID = "android.intent.extra.user_handle";

    @Test public void permanentPerUserUninstallPinsTheTargetSerial() {
        var event = MultiAppPackageMonitor.decode(removal(), user -> {
            assertEquals(11, user);
            return 21;
        });
        assertEquals(new PackageRemoval("example.cloned", 11, 21, 1112000), event);
    }

    @Test public void nonDestructiveEventsDoNotAuthorizeCleanup() {
        assertIgnored(removal().putExtra(Intent.EXTRA_DATA_REMOVED, false));
        assertIgnored(removal().putExtra(Intent.EXTRA_USER_INITIATED, false));
        assertIgnored(removal().putExtra(Intent.EXTRA_REPLACING, true));
        assertIgnored(removal().putExtra(Intent.EXTRA_ARCHIVAL, true));
        assertIgnored(removal().putExtra("android.intent.extra.SYSTEM_UPDATE_UNINSTALL", true));
        assertIgnored(removal().putExtra("android.intent.extra.REMOVED_FOR_ALL_USERS", true));
        assertIgnored(removal().setAction(Intent.ACTION_PACKAGE_FULLY_REMOVED));
    }

    @Test public void ambiguousOrMissingUserEvidenceDoesNotAuthorizeCleanup() {
        assertIgnored(removal().putExtra(USER_ID, 12));
        assertIgnored(removal().putExtra(Intent.EXTRA_UID, 1000));
        assertIgnored(removal().putExtra(USER_ID, 0).putExtra(Intent.EXTRA_UID, 12000));
        assertIgnored(removal().setData(Uri.parse("content://example.cloned")));
        var noUser = removal();
        noUser.removeExtra(USER_ID);
        assertIgnored(noUser);
        assertNull(MultiAppPackageMonitor.decode(removal(), user -> -1));
    }

    private static void assertIgnored(Intent intent) {
        assertNull(MultiAppPackageMonitor.decode(intent, user -> {
            throw new AssertionError("unexpected serial lookup");
        }));
    }

    private static Intent removal() {
        return new Intent(Intent.ACTION_PACKAGE_REMOVED, Uri.fromParts("package", "example.cloned", null))
                .putExtra(USER_ID, 11)
                .putExtra(Intent.EXTRA_UID, 1112000)
                .putExtra(Intent.EXTRA_DATA_REMOVED, true)
                .putExtra(Intent.EXTRA_USER_INITIATED, true);
    }
}
