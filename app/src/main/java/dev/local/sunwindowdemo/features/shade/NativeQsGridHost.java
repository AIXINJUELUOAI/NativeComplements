package dev.local.sunwindowdemo.features.shade;

import dev.local.sunwindowdemo.hook.bridge.Hooks;
import android.app.Application;
import android.app.Instrumentation;
import android.content.Context;
import android.os.Build;
import android.os.Bundle;
import android.util.Log;
import dev.local.sunwindowdemo.core.HostSnapshot;
import java.util.function.Consumer;

public final class NativeQsGridHost {
    private static final QsGridPreferences PREFERENCES = new QsGridPreferences();
    private static RoundQsTiles round;
    private static boolean gridReady, labelsReady;

    private NativeQsGridHost() {}

    public static void install(Hooks module, ClassLoader loader, Consumer<String> note) {
        if (Build.VERSION.SDK_INT != 37) return;
        try {
            var create = Instrumentation.class.getMethod("callApplicationOnCreate", Application.class);
            module.hook(create).setPriority(100).intercept(chain -> {
                var app = (Application) chain.getArg(0);
                if (round == null && ShadeStore.SYSTEM_UI.equals(app.getPackageName())) {
                    boolean legacy;
                    try { legacy = QsTargets.reducedCompose(loader); }
                    catch (ReflectiveOperationException | RuntimeException | LinkageError unknown) {
                        note.accept("NATIVE_QS_GRID_UNAVAILABLE " + unknown.getClass().getSimpleName());
                        return chain.proceed();
                    }
                    PREFERENCES.load(HostSnapshot.open(app, "shade").cached());
                    var grid = new NativeQsGrid(module, PREFERENCES);
                    gridReady = grid.install(app, loader, legacy);
                    labelsReady = grid.installLabels(loader);
                    round = new RoundQsTiles(module);
                    round.install(app, loader, legacy);
                    round.setEnabled(PREFERENCES.get(QsGridPreferences.Option.ROUND_TILES) != 0);
                }
                return chain.proceed();
            });
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            note.accept("NATIVE_QS_GRID_UNAVAILABLE " + error.getClass().getSimpleName());
        }
    }

    static void update(Context context, Bundle config) {
        if (round == null || !PREFERENCES.load(config)) return;
        round.setEnabled(PREFERENCES.get(QsGridPreferences.Option.ROUND_TILES) != 0);
        if (support() == 0) return;
        try {
            ComposeShadeLayout.refresh(context.getResources().getConfiguration());
        } catch (Exception | LinkageError unavailable) {
            Log.w("NcShade", "Could not refresh native Quick Settings configuration", unavailable);
        }
    }

    static int support() {
        return (gridReady ? ShadeHostStatus.GRID : 0) | (labelsReady ? ShadeHostStatus.LABELS : 0)
                | (round != null && round.ready() ? ShadeHostStatus.ROUND : 0);
    }
}
