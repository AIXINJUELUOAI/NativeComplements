package dev.local.sunwindowdemo.features.shade;

import dev.local.sunwindowdemo.hook.bridge.Hooks;
import android.content.Context;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.util.Log;
import java.lang.ref.WeakReference;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.util.Arrays;
import java.util.WeakHashMap;
import static dev.local.sunwindowdemo.features.shade.QsGridPreferences.Option.*;

/** Supplies the grid dimensions to the existing SystemUI repositories. */
final class NativeQsGrid {
    private final Hooks module;
    private final QsGridPreferences preferences;
    private final ThreadLocal<Boolean> secondaryLabel = new ThreadLocal<>();

    NativeQsGrid(Hooks module, QsGridPreferences preferences) {
        this.module = module;
        this.preferences = preferences;
    }

    @SuppressWarnings("DiscouragedApi")
    boolean install(Context context, ClassLoader loader, boolean legacy) {
        var resources = context.getResources();
        var systemUi = ShadeStore.SYSTEM_UI;
        int columns = resources.getIdentifier("quick_settings_infinite_grid_num_columns", "integer", systemUi);
        int splitColumns = resources.getIdentifier("quick_settings_split_shade_num_columns", "integer", systemUi);
        int dualColumns = resources.getIdentifier("quick_settings_dual_shade_num_columns", "integer", systemUi);
        int rows = resources.getIdentifier("quick_settings_paginated_grid_num_rows", "integer", systemUi);
        int compactRows = resources.getIdentifier("quick_qs_paginated_grid_num_rows", "integer", systemUi);
        if (columns == 0 || rows == 0 || compactRows == 0 || (!legacy && (splitColumns == 0 || dualColumns == 0))) return false;
        try (var group = module.group()) {
            var getInteger = Resources.class.getMethod("getInteger", int.class);
            if (!legacy || dualColumns != 0) {
                var repository = loader.loadClass(REPOSITORY + "QSColumnsRepository");
                var contract = repositoryInterface(loader, repository);
                if (contract != null) installInterfaceGrid(group, loader, repository, contract);
                else preflightStockGrid(loader);
            }
            if (legacy && dualColumns == 0) installGridRepositories(group, loader, resources);
            group.hook(getInteger).setPriority(100).intercept(chain -> {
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
            group.commit();
            Log.i("PixelOSControlCenter", "Native Quick Settings grid settings registered");
            return true;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            Log.i("PixelOSControlCenter", "Native Quick Settings grid unavailable", error);
            return false;
        }
    }

    private static final String QS = ShadeStore.SYSTEM_UI + ".qs.panels.";
    private static final String REPOSITORY = QS + "data.repository.";

    private static Class<?> repositoryInterface(ClassLoader loader, Class<?> repository) {
        try {
            var contract = loader.loadClass(ShadeStore.SYSTEM_UI + ".common.ui.data.repository.ConfigurationRepository");
            repository.getDeclaredConstructor(Resources.class, contract);
            return contract.isInterface() ? contract : null;
        } catch (ClassNotFoundException | NoSuchMethodException optimized) {
            return null;
        }
    }

    /** The source repositories expose Flow getters; there is no merged DEX lambda to hook. */
    private void installInterfaceGrid(Hooks group, ClassLoader loader, Class<?> columns, Class<?> contract)
            throws ReflectiveOperationException {
        var rows = loader.loadClass(REPOSITORY + "QuickQuickSettingsRowRepository");
        var flow = loader.loadClass("kotlinx.coroutines.flow.Flow");
        var collector = loader.loadClass("kotlinx.coroutines.flow.FlowCollector");
        var continuation = loader.loadClass("kotlin.coroutines.Continuation");
        Method collect = flow.getMethod("collect", collector, continuation);
        Method emit = collector.getMethod("emit", Object.class, continuation);
        if (!module.deoptimize(columns.getDeclaredConstructor(Resources.class, contract))
                || !module.deoptimize(rows.getDeclaredConstructor(Resources.class, contract))
                || !module.deoptimize(tileGrid(loader)))
            throw new IllegalStateException("QS grid resource reader deoptimization");
        for (String name : new String[]{"getColumns", "getSplitShadeColumns", "getDualShadeColumns", "getRows"}) {
            boolean compact = name.equals("getRows");
            var owner = compact ? rows : columns;
            Method getter = owner.getDeclaredMethod(name);
            var resources = owner.getDeclaredField("resources");
            if (getter.getReturnType() != flow || Modifier.isStatic(getter.getModifiers())
                    || resources.getType() != Resources.class)
                throw new NoSuchMethodException(name);
            resources.setAccessible(true);
            var wrappers = new WeakHashMap<Object, WeakReference<Object>>();
            group.hook(getter).intercept(chain -> {
                Object upstream = chain.proceed();
                if (upstream == null) return null;
                Resources hostResources = (Resources) resources.get(chain.getThisObject());
                synchronized (wrappers) {
                    var saved = wrappers.get(upstream);
                    Object wrapper = saved == null ? null : saved.get();
                    if (wrapper != null) return wrapper;
                    wrapper = NativeQsVolumeSlider.proxy(flow, (ignored, method, args) -> {
                        if (!method.equals(collect)) return invoke(method, upstream, args);
                        Object downstream = args[0];
                        Object adjusted = NativeQsVolumeSlider.proxy(collector, (instance, output, values) -> {
                            if (output.equals(emit) && values[0] instanceof Integer) {
                                int count = compact ? value(hostResources, PORTRAIT_COMPACT_ROWS, LANDSCAPE_COMPACT_ROWS)
                                        : value(hostResources, PORTRAIT_COLUMNS, LANDSCAPE_COLUMNS);
                                if (count > 0) values[0] = count;
                            }
                            return invoke(output, downstream, values);
                        });
                        return invoke(method, upstream, new Object[]{adjusted, args[1]});
                    });
                    wrappers.put(upstream, new WeakReference<>(wrapper));
                    return wrapper;
                }
            });
        }
    }

    private static Object invoke(Method method, Object receiver, Object[] args) throws Throwable {
        try { return method.invoke(receiver, args); }
        catch (InvocationTargetException error) { throw error.getCause(); }
    }

    private static Method tileGrid(ClassLoader loader) throws ReflectiveOperationException {
        var paginated = loader.loadClass(QS + "ui.compose.PaginatedGridLayout");
        var tiles = paginated.getDeclaredMethod("TileGrid", loader.loadClass("com.android.compose.animation.scene.ContentScope"),
                java.util.List.class, loader.loadClass("androidx.compose.ui.Modifier"), loader.loadClass("kotlin.jvm.functions.Function0"),
                boolean.class, loader.loadClass("androidx.compose.runtime.Composer"), int.class);
        if (tiles.getReturnType() != void.class || Modifier.isStatic(tiles.getModifiers()))
            throw new NoSuchMethodException("QS paginated tile grid");
        return tiles;
    }

    private void preflightStockGrid(ClassLoader loader) throws ReflectiveOperationException {
        var repository = loader.loadClass(REPOSITORY + "QSColumnsRepository");
        var columns = loader.loadClass(REPOSITORY + "QSColumnsRepository$$ExternalSyntheticLambda0");
        var map = loader.loadClass(REPOSITORY + "QSColumnsRepository$special$$inlined$mapDirect$1$2");
        var compactRows = loader.loadClass(REPOSITORY + "QuickQuickSettingsRowRepository$special$$inlined$map$1$2");
        var continuation = loader.loadClass("kotlin.coroutines.Continuation");
        var configuration = loader.loadClass(ShadeStore.SYSTEM_UI + ".common.ui.data.repository.ConfigurationRepositoryImpl");
        var initial = repository.getDeclaredConstructor(Resources.class, configuration);
        columns.getDeclaredConstructor(byte.class);
        if (columns.getDeclaredField("$r8$classId").getType() != byte.class
                || columns.getDeclaredField("f$0").getType() != repository)
            throw new NoSuchFieldException("QS columns resource reader");
        var readColumns = columns.getDeclaredMethod("invoke", Object.class);
        var emitColumns = map.getDeclaredMethod("emit", Object.class, continuation);
        var emitRows = compactRows.getDeclaredMethod("emit", Object.class, continuation);
        var tileGrid = tileGrid(loader);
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
    private void installGridRepositories(Hooks parent, ClassLoader loader, Resources resources) throws ReflectiveOperationException {
        var prefix = ShadeStore.SYSTEM_UI + ".qs.panels.data.repository.";
        try (var group = parent.group()) {
            var columns = loader.loadClass(prefix + "QSColumnsRepository$$ExternalSyntheticLambda0")
                    .getDeclaredMethod("invoke", Object.class);
            var collector = loader.loadClass("kotlinx.coroutines.flow.FlowCollector");
            var continuation = loader.loadClass("kotlin.coroutines.Continuation");
            var rows = loader.loadClass(prefix + "QuickQuickSettingsRowRepository$special$$inlined$map$1")
                    .getDeclaredMethod("collect", collector, continuation);
            if (!collector.isInterface() || columns.getReturnType() != Object.class || rows.getReturnType() != Object.class
                    || Modifier.isStatic(columns.getModifiers()) || Modifier.isStatic(rows.getModifiers()))
                throw new NoSuchMethodException("QS grid flow readers");
            group.hook(columns).intercept(chain -> {
                Object result = chain.proceed();
                int count = value(resources, PORTRAIT_COLUMNS, LANDSCAPE_COLUMNS);
                return count > 0 && result instanceof Integer ? count : result;
            });
            group.hook(rows).intercept(chain -> {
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
            group.commit();
        }
    }

    boolean installLabels(ClassLoader loader) {
        try (var group = module.group()) {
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
            var copyStyle = labelCopy(loader, style);
            if (fontSize.getType() != long.class || label.getReturnType() != void.class || labels.getReturnType() != void.class
                    || !Modifier.isStatic(label.getModifiers()) || !Modifier.isStatic(labels.getModifiers()))
                throw new NoSuchMethodException("QS tile label ABI");

            group.hook(labels).intercept(chain -> {
                var previous = secondaryLabel.get();
                secondaryLabel.set(false);
                try { return chain.proceed(); }
                finally { if (previous == null) secondaryLabel.remove(); else secondaryLabel.set(previous); }
            });
            group.hook(label).intercept(chain -> {
                var secondary = secondaryLabel.get();
                if (secondary == null) return chain.proceed();
                secondaryLabel.set(true); // LargeTileLabels emits the primary label before the optional secondary.
                int scale = preferences.get(secondary ? SECONDARY_LABEL_SIZE : LABEL_SIZE);
                if (scale == 100) return chain.proceed();
                var original = chain.getArg(2);
                long encoded = fontSize.getLong(span.get(original));
                long resized = QsLayoutPolicy.labelSize(encoded, scale);
                if (resized == encoded) return chain.proceed();
                var args = chain.getArgs().toArray();
                args[2] = copyLabelStyle(copyStyle, original, resized);
                return chain.proceed(args);
            });
            group.commit();
            return true;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            Log.i("PixelOSControlCenter", "Native Quick Settings label sizing unavailable", error);
            return false;
        }
    }

    // The Kotlin default mask keeps every native attribute except fontSize (bit 1).
    static Object copyLabelStyle(Method copy, Object original, long resized) throws ReflectiveOperationException {
        var parameters = copy.getParameterTypes();
        var args = new Object[parameters.length];
        int mask = parameters.length - (parameters[parameters.length - 1] == Object.class ? 2 : 1);
        args[0] = original;
        for (int position = 1; position < mask; position++) {
            if (parameters[position] == long.class) args[position] = 0L;
            else if (parameters[position] == int.class) args[position] = 0;
        }
        args[2] = resized;
        args[mask] = ~2;
        return copy.invoke(null, args);
    }

    private static Method labelCopy(ClassLoader loader, Class<?> style) throws ReflectiveOperationException {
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
            try {
                copy = style.getDeclaredMethod(name, style, long.class, long.class, fontWeight, fontFamily,
                        long.class, int.class, long.class, lineHeightStyle, int.class, int.class);
            } catch (NoSuchMethodException unoptimized) {
                var font = "androidx.compose.ui.text.font.";
                var textStyle = "androidx.compose.ui.text.style.";
                copy = style.getDeclaredMethod(name, style, long.class, long.class, fontWeight,
                        loader.loadClass(font + "FontStyle"), loader.loadClass(font + "FontSynthesis"), fontFamily,
                        String.class, long.class, loader.loadClass(textStyle + "BaselineShift"),
                        loader.loadClass(textStyle + "TextGeometricTransform"),
                        loader.loadClass("androidx.compose.ui.text.intl.LocaleList"), long.class,
                        loader.loadClass(textStyle + "TextDecoration"), loader.loadClass("androidx.compose.ui.graphics.Shadow"),
                        loader.loadClass("androidx.compose.ui.graphics.drawscope.DrawStyle"), int.class, int.class,
                        long.class, loader.loadClass(textStyle + "TextIndent"), loader.loadClass("androidx.compose.ui.text.PlatformTextStyle"),
                        lineHeightStyle, int.class, int.class, loader.loadClass(textStyle + "TextMotion"), int.class, Object.class);
            }
        }
        if (!Modifier.isStatic(copy.getModifiers()) || copy.getReturnType() != style)
            throw new NoSuchMethodException("TextStyle copy ABI");
        copy.setAccessible(true);
        return copy;
    }
}
