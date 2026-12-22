package dev.local.sunwindowdemo;

import android.content.Context;
import android.view.View;
import android.view.WindowMetrics;
import java.util.List;
import java.util.function.Consumer;

/** The system panels share dimensions, artwork and the app grid. No task or launch access. */
final class PanelViews {
    private PanelViews() {}
    record Size(float width, float height, float top) {}
    static Size size(Context context, WindowMetrics metrics) {
        var placement = AppList.placement(context, metrics);
        return new Size(placement.width() * placement.scale(), placement.height() * placement.scale(),
                placement.y() - metrics.getBounds().top);
    }
    static int handleColor(boolean dark) { return WindowPresentation.handleColor(dark); }
    static boolean blurred(Context context) { return new Config(context).menuBlur(); }
    static View library(Context context, List<AppCatalog.App> catalog, Consumer<String> launch) {
        return AppList.gameLibrary(context, catalog, launch);
    }
}
