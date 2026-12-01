package dev.local.sunwindowdemo.features.shade;

import android.os.Bundle;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=35)
public class QsSliderPreferencesTest {
    @Test public void bottomPlacementDefaultsOffIsPublishedAndRejectsInvalidValues() {
        var context=RuntimeEnvironment.getApplication();
        ShadeStore.preferences(context).edit().clear().commit();
        var values=new QsSliderPreferences();values.load(null);
        var option=QsSliderPreferences.Option.BRIGHTNESS_BOTTOM;
        assertEquals(0,values.get(option));
        QsSliderPreferences.set(context,option,1);
        var snapshot=new Bundle();QsSliderPreferences.writeTo(context,snapshot);values.load(snapshot);
        assertEquals(1,values.get(option));assertEquals(1,snapshot.getInt("qs_brightness_bottom"));
        snapshot.putInt("qs_brightness_bottom",2);values.load(snapshot);assertEquals(0,values.get(option));
    }
}
