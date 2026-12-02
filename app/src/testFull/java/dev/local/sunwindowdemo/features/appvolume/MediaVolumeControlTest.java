package dev.local.sunwindowdemo.features.appvolume;

import android.view.View;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=35)
public class MediaVolumeControlTest {
    @Test public void clickTogglesMixerAndLongClickUsesNativeSettings() {
        View button = new View(RuntimeEnvironment.getApplication());
        var enabled = new AtomicBoolean(true);
        var toggles = new AtomicInteger();
        var settings = new AtomicInteger();
        MediaVolumeModule.bindVolumeControl(button, view -> {
            assertSame(button, view);
            settings.incrementAndGet();
        }, () -> {
            if (!enabled.get()) return false;
            toggles.incrementAndGet();
            return true;
        });

        assertTrue(button.performClick());
        assertEquals(1, toggles.get());
        assertEquals(0, settings.get());
        assertTrue(button.performLongClick());
        assertEquals(1, toggles.get());
        assertEquals(1, settings.get());
        enabled.set(false);
        assertTrue(button.performClick());
        assertEquals(1, toggles.get());
        assertEquals(2, settings.get());
    }

    @Test public void preservesNativeLongClickAndDoesNotInventMissingSettingsAction() {
        View button = new View(RuntimeEnvironment.getApplication());
        button.setOnLongClickListener(view -> true);
        MediaVolumeModule.bindVolumeControl(button, view -> fail("native click"), () -> true);
        assertTrue(button.performLongClick());

        View noNativeClick = new View(button.getContext());
        MediaVolumeModule.bindVolumeControl(noNativeClick, null, () -> true);
        assertFalse(noNativeClick.hasOnLongClickListeners());
    }
}
