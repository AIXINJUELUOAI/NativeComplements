package dev.local.sunwindowdemo.features.shade;

import android.content.Context;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.util.Log;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.util.Arrays;
import java.util.Objects;
import io.github.libxposed.api.XposedInterface;
import static dev.local.sunwindowdemo.features.shade.QsGridPreferences.Option.*;

/** Supplies the grid dimensions to the existing SystemUI repositories. */
final class NativeQsGrid {
    private final XposedInterface module;
    private final QsGridPreferences preferences;
    private final ThreadLocal<String> secondaryLabel = new ThreadLocal<>();

    NativeQsGrid(XposedInterface module, QsGridPreferences preferences) {
        this.module = module;
        this.preferences = preferences;
    }

    @SuppressWarnings("DiscouragedApi")
    void install(Context context, ClassLoader loader, boolean legacy) {
        var resources = context.getResources();
        var systemUi = ShadeStore.SYSTEM_UI;
        int columns = resources.getIdentifier("quick_settings_infinite_grid_num_columns", "integer", systemUi);
        int splitColumns = resources.getIdentifier("quick_settings_split_shade_num_columns", "integer", systemUi);
        int dualColumns = legacy ? 0 : resources.getIdentifier("quick_settings_dual_shade_num_columns", "integer", systemUi);
        int rows = resources.getIdentifier("quick_settings_paginated_grid_num_rows", "integer", systemUi);
        int compactRows = resources.getIdentifier("quick_qs_paginated_grid_num_rows", "integer", systemUi);
        if (columns == 0 || rows == 0 || compactRows == 0 || (!legacy && (splitColumns == 0 || dualColumns == 0))) return;
        try {
            var getInteger = Resources.class.getMethod("getInteger", int.class);
            if (!legacy) preflightStockGrid(loader);
            module.hook(getInteger).setPriority(100).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                int id = (Integer) chain.getArg(0);
                if (id == 0 || (id != columns && id != rows && id != compactRows && id != splitColumns && id != dualColumns)) {
                    return chain.proceed();
                }
                var caller = (Resources) chain.getThisObject();
                if (!systemUi.equals(caller.getResourcePackageName(id))) return chain.proceed();
                int value = id == rows ? value(caller, PORTRAIT_ROWS, LANDSCAPE_ROWS)
                        : id == compactRows ? value(caller, PORTRAIT_COMPACT_ROWS, LANDSCAPE_COMPACT_ROWS)
                        : value(caller, PORTRAIT_COLUMNS, LANDSCAPE_COLUMNS);
                return value > 0 ? value : chain.proceed();
            });
            Log.i("PixelOSControlCenter", "Native Quick Settings grid settings registered");
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            Log.i("PixelOSControlCenter", "Native Quick Settings grid unavailable", error);
        }
        if (legacy) installGridRepositories(loader, resources);
    }

    private static final String QS = ShadeStore.SYSTEM_UI + ".qs.panels.";
    private static final String REPOSITORY = QS + "data.repository.";

    private void preflightStockGrid(ClassLoader loader) throws ReflectiveOperationException {
        var repository = loader.loadClass(REPOSITORY + "QSColumnsRepository");
        var columns = loader.loadClass(REPOSITORY + "QSColumnsRepository$$ExternalSyntheticLambda0");
        var map = loader.loadClass(REPOSITORY + "QSColumnsRepository$special$$inlined$mapDirect$1$2");
        var compactRows = loader.loadClass(REPOSITORY + "QuickQuickSettingsRowRepository$special$$inlined$map$1$2");
        var continuation = loader.loadClass("kotlin.coroutines.Continuation");
        var configuration = loader.loadClass(ShadeStore.SYSTEM_UI + ".common.ui.data.repository.ConfigurationRepositoryImpl");
        var paginated = loader.loadClass(QS + "ui.compose.PaginatedGridLayout");
        var initial = repository.getDeclaredConstructor(Resources.class, configuration);
        columns.getDeclaredConstructor(byte.class);
        if (columns.getDeclaredField("$r8$classId").getType() != byte.class
                || columns.getDeclaredField("f$0").getType() != repository)
            throw new NoSuchFieldException("QS columns resource reader");
        var readColumns = columns.getDeclaredMethod("invoke", Object.class);
        var emitColumns = map.getDeclaredMethod("emit", Object.class, continuation);
        var emitRows = compactRows.getDeclaredMethod("emit", Object.class, continuation);
        var tileGrid = paginated.getDeclaredMethod("TileGrid", loader.loadClass("com.android.compose.animation.scene.ContentScope"),
                java.util.List.class, loader.loadClass("androidx.compose.ui.Modifier"), loader.loadClass("kotlin.jvm.functions.Function0"),
                boolean.class, loader.loadClass("androidx.compose.runtime.Composer"), int.class);
        if (readColumns.getReturnType() != Object.class || emitColumns.getReturnType() != Object.class
                || emitRows.getReturnType() != Object.class || tileGrid.getReturnType() != void.class)
            throw new NoSuchMethodException("QS grid resource readers");
        // CP4A reads normal/split/dual columns from different IDs, including the constructor default.
        // Keep those call sites on Resources rather than replacing a merged lambda's result.
        if (!module.deoptimize(initial) || !module.deoptimize(readColumns) || !module.deoptimize(emitColumns)
                || !module.deoptimize(emitRows) || !module.deoptimize(tileGrid))
            throw new IllegalStateException("QS grid resource reader deoptimization");
    }

    private int value(Resources resources, QsGridPreferences.Option portrait, QsGridPreferences.Option landscape) {
        return preferences.get(resources.getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE
                ? landscape : portrait);
    }

    /** Also handles builds where ART inlines resource reads into the grid configuration flows. */
    private void installGridRepositories(ClassLoader loader, Resources resources) {
        var prefix = ShadeStore.SYSTEM_UI + ".qs.panels.data.repository.";
        try {
            var columns = loader.loadClass(prefix + "QSColumnsRepository$$ExternalSyntheticLambda0")
                    .getDeclaredMethod("invoke", Object.class);
            module.hook(columns).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                Object result = chain.proceed();
                int count = value(resources, PORTRAIT_COLUMNS, LANDSCAPE_COLUMNS);
                return count > 0 && result instanceof Integer ? count : result;
            });
            var collector = loader.loadClass("kotlinx.coroutines.flow.FlowCollector");
            var continuation = loader.loadClass("kotlin.coroutines.Continuation");
            var rows = loader.loadClass(prefix + "QuickQuickSettingsRowRepository$special$$inlined$map$1")
                    .getDeclaredMethod("collect", collector, continuation);
            module.hook(rows).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                var downstream = chain.getArg(0);
                var adjusted = Proxy.newProxyInstance(loader, new Class<?>[] {collector}, (instance, method, args) -> {
                    if (method.getName().equals("emit")) {
                        int count = value(resources, PORTRAIT_COMPACT_ROWS, LANDSCAPE_COMPACT_ROWS);
                        if (count > 0 && args[0] instanceof Integer) args[0] = count;
                    }
                    try { return method.invoke(downstream, args); }
                    catch (InvocationTargetException error) { throw error.getCause(); }
                });
                return chain.proceed(new Object[] {adjusted, chain.getArg(1)});
            });
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            Log.d("PixelOSControlCenter", "Additional Quick Settings grid hooks unavailable", error);
        }
    }

    void installLabels(ClassLoader loader, boolean legacy) {
        try {
            var tilePackage = QS + "ui.compose.infinitegrid.";
            var tiles = loader.loadClass(tilePackage + "CommonTileKt");
            var composer = loader.loadClass("androidx.compose.runtime.Composer");
            var modifier = loader.loadClass("androidx.compose.ui.Modifier");
            var function = loader.loadClass("kotlin.jvm.functions.Function0");
            var labels = tiles.getDeclaredMethod("LargeTileLabels", String.class, String.class, loader.loadClass(tilePackage + "TileColors"),
                    modifier, function, loader.loadClass(QS + "ui.viewmodel.AccessibilityUiState"), composer, int.class, int.class);
            var style = loader.loadClass("androidx.compose.ui.text.TextStyle");
            var label = tiles.getDeclaredMethod("TileLabel", String.class, loader.loadClass("androidx.compose.ui.graphics.ColorProducer"),
                    style, modifier, function, composer, int.class, int.class);
            var span = style.getDeclaredField("spanStyle");
            span.setAccessible(true);
            var fontSize = span.getType().getDeclaredField("fontSize");
            fontSize.setAccessible(true);
            var copyStyle = labelCopy(loader, style, legacy);
            if (fontSize.getType() != long.class || label.getReturnType() != void.class || labels.getReturnType() != void.class
                    || !Modifier.isStatic(label.getModifiers()) || !Modifier.isStatic(labels.getModifiers()))
                throw new NoSuchMethodException("QS tile label ABI");

            module.hook(labels).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                var previous = secondaryLabel.get();
                secondaryLabel.set((String) chain.getArg(1));
                try { return chain.proceed(); }
                finally { if (previous == null) secondaryLabel.remove(); else secondaryLabel.set(previous); }
            });
            module.hook(label).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                int scale = preferences.get(Objects.equals(secondaryLabel.get(), chain.getArg(0))
                        ? SECONDARY_LABEL_SIZE : LABEL_SIZE);
                if (scale == 100) return chain.proceed();
                var original = chain.getArg(2);
                long encoded = fontSize.getLong(span.get(original));
                float size = Float.intBitsToFloat((int) encoded);
                long unit = encoded >>> 32;
                if ((unit != 1 && unit != 2) || !Float.isFinite(size) || size <= 0) return chain.proceed();
                long resized = (unit << 32) | Integer.toUnsignedLong(Float.floatToRawIntBits(size * scale / 100f));
                // Both copies default all native attributes except fontSize (Kotlin bit 1).
                var copyArgs = copyStyle.getParameterCount() == 15
                        ? new Object[] {original, 0L, resized, null, null, null, 0L, null, 0, 0, 0L, null, null, 0, ~2}
                        : new Object[] {original, 0L, resized, null, null, 0L, 0, 0L, null, 0, ~2};
                var args = chain.getArgs().toArray();
                args[2] = copyStyle.invoke(null, copyArgs);
                return chain.proceed(args);
            });
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            Log.i("PixelOSControlCenter", "Native Quick Settings label sizing unavailable", error);
        }
    }

    private static Method labelCopy(ClassLoader loader, Class<?> style, boolean legacy) throws ReflectiveOperationException {
        String name = "copy-p1EtxEg$default";
        var fontWeight = loader.loadClass("androidx.compose.ui.text.font.FontWeight");
        var fontFamily = loader.loadClass("androidx.compose.ui.text.font.FontFamily");
        var lineHeightStyle = loader.loadClass("androidx.compose.ui.text.style.LineHeightStyle");
        Method copy;
        try {
            copy = style.getDeclaredMethod(name, style, long.class, long.class, fontWeight,
                    loader.loadClass("androidx.compose.ui.text.font.FontStyle"), fontFamily, long.class,
                    loader.loadClass("androidx.compose.ui.graphics.Shadow"), int.class, int.class, long.class,
                    loader.loadClass("androidx.compose.ui.text.PlatformTextStyle"), lineHeightStyle, int.class, int.class);
        } catch (ClassNotFoundException | NoSuchMethodException missing) {
            if (!legacy) throw missing;
            copy = style.getDeclaredMethod(name, style, long.class, long.class, fontWeight, fontFamily,
                    long.class, int.class, long.class, lineHeightStyle, int.class, int.class);
        }
        if (!Modifier.isStatic(copy.getModifiers()) || copy.getReturnType() != style)
            throw new NoSuchMethodException("TextStyle copy ABI");
        copy.setAccessible(true);
        return copy;
    }
}
