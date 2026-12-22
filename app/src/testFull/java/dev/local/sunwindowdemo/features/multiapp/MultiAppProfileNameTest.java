package dev.local.sunwindowdemo.features.multiapp;

import android.content.res.Configuration;
import android.provider.Settings;
import java.util.List;
import java.util.Locale;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import static org.junit.Assert.assertEquals;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35, manifest = Config.NONE)
public class MultiAppProfileNameTest {
    @Test public void parentLanguageOverridesTheProcessConfigurationWhenNaming() {
        var context = RuntimeEnvironment.getApplication();
        var config = new Configuration(context.getResources().getConfiguration());
        config.setLocale(Locale.ENGLISH);
        var owner = context.createConfigurationContext(config);
        Settings.System.putString(owner.getContentResolver(), "system_locales", "zh-CN,en-US");
        assertEquals("多开应用用户1", MultiAppPlatform.nextProfileName(owner, List.of()));
        assertEquals("多开应用用户2", MultiAppPlatform.nextProfileName(owner, List.of("应用分身 1")));
        Settings.System.putString(owner.getContentResolver(), "system_locales", "zh-TW");
        assertEquals("多開應用使用者1", MultiAppPlatform.nextProfileName(owner, List.of()));
    }

    @Test public void changingLanguageDoesNotResetTheSlotAndExistingNamesAreNotReused() {
        var context = RuntimeEnvironment.getApplication();
        Settings.System.putString(context.getContentResolver(), "system_locales", "en-US-u-fw-mon-mu-celsius,zh-CN");
        assertEquals("App Clone 1", MultiAppPlatform.nextProfileName(context, List.of()));
        assertEquals("App Clone 2", MultiAppPlatform.nextProfileName(context, List.of("多开应用用户1")));
        assertEquals("App Clone 3", MultiAppPlatform.nextProfileName(context, List.of("App Clone 2")));
    }
}
