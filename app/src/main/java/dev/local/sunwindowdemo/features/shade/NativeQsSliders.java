package dev.local.sunwindowdemo.features.shade;

import dev.local.sunwindowdemo.hook.bridge.Hooks;
import android.app.Application;
import android.os.Build;
import android.os.Bundle;

public final class NativeQsSliders {
    private static final QsSliderPreferences PREFERENCES = new QsSliderPreferences();
    private static NativeQsVolumeSlider sliders;

    private NativeQsSliders() {}

    public static void install(Hooks module, ClassLoader loader) {
        if (sliders != null || Build.VERSION.SDK_INT != 37) return;
        PREFERENCES.load(null);
        sliders = new NativeQsVolumeSlider(module, PREFERENCES);
        sliders.install(loader);
    }

    public static void connect(Application app) {
        if (sliders != null && ShadeStore.SYSTEM_UI.equals(app.getPackageName())) sliders.initialize(app, false);
    }

    static void update(Bundle settings) {
        if (sliders == null || !sliders.available() || !PREFERENCES.load(settings)) return;
        sliders.setEnabled(PREFERENCES.get(QsSliderPreferences.Option.MEDIA_SLIDER) != 0);
        sliders.configurationChanged();
    }

    static int support() {
        if (sliders == null || !sliders.available()) return 0;
        return ShadeHostStatus.SLIDERS
                | (sliders.supportsBrightnessPlacement() ? ShadeHostStatus.COMPACT_BRIGHTNESS : 0)
                | (sliders.supportsAdaptiveBrightness() ? ShadeHostStatus.ADAPTIVE_BRIGHTNESS : 0);
    }
}
