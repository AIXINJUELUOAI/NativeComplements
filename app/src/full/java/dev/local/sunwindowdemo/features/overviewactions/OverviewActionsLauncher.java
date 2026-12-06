package dev.local.sunwindowdemo.features.overviewactions;

import android.app.Application;
import android.os.Build;
import dev.local.sunwindowdemo.core.LauncherTargets;
import dev.local.sunwindowdemo.features.minusone.LauncherMinusOne;
import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;
import java.util.function.Consumer;

public final class OverviewActionsLauncher {
    private OverviewActionsLauncher() {}

    public static void install(XposedModule module, ClassLoader loader, Consumer<String> note) {
        if (Build.VERSION.SDK_INT != 37) return;
        try {
            var application = Class.forName("com.android.launcher3.LauncherApplication", false, loader);
            module.hook(application.getDeclaredMethod("onCreate"))
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                        var app = (Application) chain.getThisObject();
                        if (LauncherTargets.PIXEL.equals(app.getPackageName())
                                && LauncherMinusOne.supported(app)
                                && OverviewActionsSettings.enabledForLauncher(app)) {
                            try {
                                PhoneOverviewActions.install(module, loader);
                            } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
                                note.accept("OVERVIEW_ACTIONS_UNAVAILABLE " + unavailable.getClass().getSimpleName());
                            }
                        }
                        return chain.proceed();
                    });
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            note.accept("OVERVIEW_ACTIONS_UNAVAILABLE " + unavailable.getClass().getSimpleName());
        }
    }
}
