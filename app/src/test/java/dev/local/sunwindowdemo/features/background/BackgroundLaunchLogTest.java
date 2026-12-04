package dev.local.sunwindowdemo.features.background;

import android.content.Context;
import android.content.pm.ProviderInfo;
import android.net.Uri;
import android.os.Bundle;
import android.os.Process;
import dev.local.sunwindowdemo.features.diagnostics.DiagnosticsStore;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.zip.ZipInputStream;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowBinder;
import org.robolectric.shadows.ShadowContentResolver;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public class BackgroundLaunchLogTest {
    private Context context;
    private BackgroundProvider provider;

    @Before public void setup() {
        context = RuntimeEnvironment.getApplication();
        provider = provider();
    }

    @After public void restoreUid() { ShadowBinder.setCallingUid(Process.myUid()); }

    private BackgroundProvider provider() {
        BackgroundProvider attached = new BackgroundProvider();
        ProviderInfo info = new ProviderInfo();
        info.authority = BackgroundStore.URI.getAuthority();
        attached.attachInfo(context, info);
        ShadowContentResolver.registerProviderInternal(info.authority, attached);
        return attached;
    }

    private String row(long time) { return time + "\tBOUND_SERVICE\tBLOCKED_OFF\t1000\tsample.app\t10002\tsample.app/.Service\tsample.app:worker\t-1"; }

    private String read() {
        ShadowBinder.setCallingUid(context.getApplicationInfo().uid);
        return provider.call(BackgroundLaunchLog.READ, null, null).getString(BackgroundLaunchLog.EVENTS);
    }

    @Test public void reportsAndReadsRequireSeparateExactUidsWithoutChangingConfig() {
        for (int uid : new int[]{0, 54321, context.getApplicationInfo().uid + 100000}) {
            ShadowBinder.setCallingUid(uid);
            assertThrows(SecurityException.class, () -> provider.call(BackgroundLaunchLog.REPORT, row(1), null));
            assertThrows(SecurityException.class, () -> provider.call(BackgroundLaunchLog.READ, null, null));
        }
        ShadowBinder.setCallingUid(Process.SYSTEM_UID);
        assertNotNull(provider.call("read", null, null));
        assertThrows(SecurityException.class, () -> provider.call(BackgroundLaunchLog.READ, null, null));
        provider.call(BackgroundLaunchLog.REPORT, row(1), null);
        assertEquals(row(1), read());
        assertNotNull(provider.call("read", null, null));
        assertThrows(SecurityException.class, () -> provider.call(BackgroundLaunchLog.REPORT, row(2), null));
    }

    @Test public void validatesWholeBatchAndPersistsNewestRowsAcrossProviderRestart() {
        ShadowBinder.setCallingUid(Process.SYSTEM_UID);
        assertThrows(IllegalArgumentException.class, () -> provider.call(BackgroundLaunchLog.REPORT,
                row(1) + "\n" + row(2).replace("sample.app/.Service", "content://inert/private"), null));
        assertThrows(IllegalArgumentException.class, () -> provider.call(BackgroundLaunchLog.REPORT,
                row(1).replace("BLOCKED_OFF", "unstructured"), null));
        assertThrows(IllegalArgumentException.class, () -> provider.call(BackgroundLaunchLog.REPORT,
                String.join("\n", Collections.nCopies(BackgroundLaunchLog.MAX_BATCH_EVENTS + 1, row(1))), null));
        assertThrows(IllegalArgumentException.class, () -> provider.call(BackgroundLaunchLog.REPORT, row(1), new Bundle()));
        assertEquals("", read());
        ShadowBinder.setCallingUid(Process.SYSTEM_UID);
        for (int first = 1; first <= BackgroundLaunchLog.MAX_EVENTS + BackgroundLaunchLog.MAX_BATCH_EVENTS;
                first += BackgroundLaunchLog.MAX_BATCH_EVENTS) {
            ArrayList<String> batch = new ArrayList<>();
            for (int i = 0; i < BackgroundLaunchLog.MAX_BATCH_EVENTS; i++) batch.add(row(first + i));
            provider.call(BackgroundLaunchLog.REPORT, String.join("\n", batch), null);
        }
        provider = provider();
        String[] stored = read().split("\n");
        assertEquals(BackgroundLaunchLog.MAX_EVENTS, stored.length);
        assertEquals(row(BackgroundLaunchLog.MAX_BATCH_EVENTS + 1), stored[0]);
        assertEquals(row(BackgroundLaunchLog.MAX_EVENTS + BackgroundLaunchLog.MAX_BATCH_EVENTS), stored[stored.length - 1]);
    }

    @Test public void accountOriginRowsRoundTripWithNoSchemaChange() {
        var known = row(1).replace("BOUND_SERVICE\tBLOCKED_OFF\t1000", "ACCOUNT_FEATURES\tALLOWED_ACCOUNT_NOT_VISIBLE\t10123");
        var unknown = row(2).replace("BOUND_SERVICE\tBLOCKED_OFF\t1000", "ACCOUNT_UNKNOWN\tALLOWED_UNKNOWN\t-1");
        var warm = row(3).replace("BOUND_SERVICE\tBLOCKED_OFF\t1000", "ACCOUNT_WARM\tALLOWED_ACCOUNT_UI\t10123");
        var addition = row(4).replace("BOUND_SERVICE\tBLOCKED_OFF\t1000", "ACCOUNT_ADD\tBLOCKED_OFF\t10123");
        var login = row(5).replace("BOUND_SERVICE\tBLOCKED_OFF\t1000", "ACCOUNT_ADD\tALLOWED_ACCOUNT_UI\t10123");
        var batch = String.join("\n", known, unknown, warm, addition, login);
        ShadowBinder.setCallingUid(Process.SYSTEM_UID);
        assertTrue(provider.call(BackgroundLaunchLog.REPORT, batch, null).getBoolean("saved"));
        assertEquals(batch, read());
    }

    @Test public void workerReportExportsOnlyStructuredMetadataWithoutRootRecording() throws Exception {
        ShadowBinder.setCallingUid(Process.SYSTEM_UID);
        ArrayList<Bundle> events = new ArrayList<>();
        Bundle event = BackgroundLaunchLog.event("BOUND_SERVICE", "BLOCKED_OFF", 1000, "sample.app", 10002,
                "content://inert/private", "sample.app:worker", -1, 123);
        event.putString("intent", "inert-extra");
        events.add(event);
        assertTrue(BackgroundLaunchLog.report(context, events));
        String sanitized = row(123).replace("sample.app/.Service", "");
        assertEquals(sanitized, read());
        assertTrue(BackgroundLaunchLog.hasEvents(context));
        Uri destination = Uri.parse("content://test/automatic-launches");
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        Shadows.shadowOf(context.getContentResolver()).registerOutputStream(destination, output);
        DiagnosticsStore.exportLaunches(context, destination);
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(output.toByteArray()))) {
            assertEquals("background-launches.tsv", zip.getNextEntry().getName());
            assertEquals(BackgroundLaunchLog.HEADER + sanitized + "\n", new String(zip.readAllBytes(), StandardCharsets.UTF_8));
            assertNull(zip.getNextEntry());
        }
    }
}
