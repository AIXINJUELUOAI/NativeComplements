package dev.local.sunwindowdemo.features.overview;

import android.app.Application;
import android.os.Build;
import dev.local.sunwindowdemo.core.LauncherTargets;
import dev.local.sunwindowdemo.features.minusone.LauncherMinusOne;
import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;
import java.util.function.Consumer;

/** Pixel Launcher 907 overview taskbar, overview button fade and dock search; each part stays native if unavailable. */
public final class OverviewLauncher {
    private static boolean installed;

    private OverviewLauncher() {}

    public static void install(XposedModule module, ClassLoader loader, Consumer<String> note) {
        if (Build.VERSION.SDK_INT != 37) return;
        try {
            var application = Class.forName("com.android.launcher3.LauncherApplication", false, loader);
            module.hook(application.getDeclaredMethod("onCreate"))
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                        var app = (Application) chain.getThisObject();
                        if (LauncherTargets.PIXEL.equals(app.getPackageName()) && LauncherMinusOne.supported(app)) {
                            connect(module, loader, app, note);
                        }
                        return chain.proceed();
                    });
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            note.accept("OVERVIEW_UNAVAILABLE " + unavailable.getClass().getSimpleName());
        }
    }

    private static synchronized void connect(XposedModule module, ClassLoader loader, Application app,
                                             Consumer<String> note) {
        if (installed) return;
        installed = true;
        LauncherHooks.initialize(module);
        try {
            DockSearch.install(module, loader, app);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            note.accept("DOCK_SEARCH_UNAVAILABLE " + unavailable.getClass().getSimpleName());
        }
        try {
            RecentsDock.install(module, loader, app);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            note.accept("OVERVIEW_TASKBAR_UNAVAILABLE " + unavailable.getClass().getSimpleName());
        }
        try {
            if (OverviewSettings.actionsFade(app)) PhoneOverviewActions.install(module, loader);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            note.accept("OVERVIEW_ACTIONS_UNAVAILABLE " + unavailable.getClass().getSimpleName());
        }
    }
}
