package dev.local.sunwindowdemo.features.minusone;

import android.content.ComponentName;
import android.content.Intent;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public class LauncherWidgetPickerTest {
    @Test public void feedPickerUsesOrdinaryWidgetsSurfaceWithoutChangingHandoff() {
        var intent = LauncherWidgetPicker.pickerIntent();
        assertEquals("widgets", intent.getStringExtra("ui_surface"));
        assertEquals(Intent.ACTION_PICK, intent.getAction());
        assertEquals(new ComponentName(WidgetPickerHandoff.LAUNCHER, WidgetPickerHandoff.PICKER),
                intent.getComponent());
        assertEquals("添加到负一屏", intent.getStringExtra("picker_title"));
        assertTrue(intent.getBooleanExtra(WidgetPickerHandoff.FOR_FEED, false));
        assertEquals(0, intent.getFlags());
    }
}
