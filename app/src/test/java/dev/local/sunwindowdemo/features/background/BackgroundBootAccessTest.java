package dev.local.sunwindowdemo.features.background;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import dev.local.sunwindowdemo.features.background.BackgroundStartAccess.Route;

public class BackgroundBootAccessTest {
    @Test public void processGateNeverTreatsActivitiesOrAttributedSystemWorkAsColdSelfStart() {
        assertTrue(Route.of("content provider").restrictable("unknown"));
        assertFalse(Route.of("content provider").restrictable(null));
        assertFalse(Route.of("broadcast").restrictable("unknown"));
        assertFalse(Route.of("top-activity").restrictable("unknown"));
        assertFalse(Route.of("restart").restrictable("unknown"));
    }
    @Test public void systemBroadcastAdmissionIsNarrowerThanItsJournal() {
        assertTrue(BackgroundStartAccess.systemBackgroundBroadcast(android.content.Intent.ACTION_TIME_CHANGED));
        assertTrue(BackgroundStartAccess.systemBackgroundBroadcast(android.content.Intent.ACTION_POWER_CONNECTED));
        String widget = "android.appwidget.action.APPWIDGET_UPDATE";
        assertEquals("BROADCAST_WIDGET", BackgroundStartAccess.broadcastRoute(widget));
        assertFalse(BackgroundStartAccess.systemBackgroundBroadcast(widget));
        assertFalse(BackgroundStartAccess.systemBackgroundBroadcast(android.content.Intent.ACTION_MY_PACKAGE_REPLACED));
        assertFalse(BackgroundStartAccess.systemBackgroundBroadcast(android.content.Intent.ACTION_BOOT_COMPLETED));
        assertFalse(BackgroundStartAccess.systemBackgroundBroadcast(null));
    }
    @Test public void diagnosticBudgetCapsConcurrentSamples() {
        var remaining = new AtomicInteger(BackgroundBootAccess.BOOT_SAMPLE_LIMIT);
        long taken = IntStream.range(0, 128).parallel()
            .filter(unused -> BackgroundBootAccess.takeBootSample(remaining)).count();
        assertEquals(8L, taken);
        assertEquals(0, remaining.get());
        assertFalse(BackgroundBootAccess.takeBootSample(remaining));
    }
}
