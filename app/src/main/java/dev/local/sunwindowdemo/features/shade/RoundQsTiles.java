package dev.local.sunwindowdemo.features.shade;

import dev.local.sunwindowdemo.hook.bridge.Hooks;
import android.content.Context;
import android.util.Log;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;

/** Keeps stock tile layout and animation while centering single-cell circular tiles. */
final class RoundQsTiles {
    private static final String TAG = "PixelOSControlCenter";
    private static final String SYSTEM_UI = ShadeStore.SYSTEM_UI;
    private final Hooks module;

    RoundQsTiles(Hooks module) { this.module = module; }
    void setEnabled(boolean value) { enabled = ready && value; }
    boolean ready() { return ready; }
    private static final String TILE_PACKAGE = SYSTEM_UI + ".qs.panels.ui.compose.infinitegrid.";
    private static final int TILE_ICON_ONLY = 2;
    private static final int TILE_MODIFIER = 5;
    private final ThreadLocal<Boolean> roundShape = new ThreadLocal<>();
    private final Map<Object, Object> originalModifiers = Collections.synchronizedMap(new WeakHashMap<>());
    private boolean ready;
    private volatile boolean enabled;

    @SuppressWarnings("DiscouragedApi")
    void install(Context context, ClassLoader loader, boolean legacy) {
        try (var group = module.group()) {
            var resources = context.getResources();
            int id = resources.getIdentifier("common_tile_default_tile_height", "dimen", SYSTEM_UI);
            if (id == 0 && !legacy) return;
            float diameterDp = id == 0 ? 72f : resources.getDimension(id) / resources.getDisplayMetrics().density;
            if (!Float.isFinite(diameterDp) || diameterDp <= 0) return;
            var tiles = loader.loadClass(TILE_PACKAGE + "TileKt");
            var defaults = loader.loadClass(TILE_PACKAGE + "TileDefaults");
            var composer = loader.loadClass("androidx.compose.runtime.Composer");
            var modifier = loader.loadClass("androidx.compose.ui.Modifier");
            var emptyModifier = modifier.getField("Companion").get(null);
            var size = loader.loadClass("androidx.compose.foundation.layout.SizeKt");
            var center = center(size, modifier, emptyModifier);
            var then = modifier.getMethod("then", modifier);
            var heightIn = findMangled(size, "heightIn-", modifier, float.class, float.class);
            var ratio = loader.loadClass("androidx.compose.foundation.layout.AspectRatioKt")
                    .getMethod("aspectRatio", modifier, float.class, boolean.class);
            var animateShape = findMangled(defaults, "animateShapeAsState-", float.class, String.class, composer, int.class);
            var viewModelPackage = SYSTEM_UI + ".qs.panels.ui.viewmodel.";
            var viewModel = loader.loadClass(viewModelPackage + "TileViewModel");
            var function = loader.loadClass("kotlin.jvm.functions.Function0");
            var tile = QsTargets.unique(tiles, method -> {
                var parameters = method.getParameterTypes();
                if (!method.getName().equals("Tile") || method.getReturnType() != void.class
                        || !java.lang.reflect.Modifier.isStatic(method.getModifiers())
                        || (parameters.length != 16 && parameters.length != 15)) return false;
                int composerIndex = parameters.length - 4;
                return parameters[1] == viewModel && parameters[TILE_ICON_ONLY] == boolean.class
                        && parameters[3] == function && parameters[7] == modifier
                        && parameters[10].getName().equals(viewModelPackage + "DetailsViewModel")
                        && (composerIndex == 11 || parameters[11] == boolean.class)
                        && parameters[composerIndex] == composer && parameters[composerIndex + 1] == int.class
                        && parameters[composerIndex + 2] == int.class && parameters[composerIndex + 3] == int.class;
            });
            var tileExpandable = QsTargets.unique(tiles, method -> {
                var parameters = method.getParameterTypes();
                return method.getName().equals("TileExpandable") && method.getReturnType() == void.class
                        && java.lang.reflect.Modifier.isStatic(method.getModifiers()) && parameters.length == 9
                        && (parameters[0].getName().equals(SYSTEM_UI + ".animation.ExpandableImpl")
                             || parameters[0].getName().equals(SYSTEM_UI + ".animation.Expandable"))
                        && parameters[1] == function && parameters[2].getName().equals("androidx.compose.ui.graphics.Shape")
                        && parameters[3] == function && parameters[TILE_MODIFIER] == modifier
                        && parameters[7] == composer && parameters[8] == int.class;
            });
            if (!modifier.isInstance(emptyModifier) || !modifier.isInstance(center) || then.getReturnType() != modifier
                    || heightIn.getReturnType() != modifier || ratio.getReturnType() != modifier
                    || !loader.loadClass("androidx.compose.runtime.State").isAssignableFrom(animateShape.getReturnType()))
                throw new NoSuchMethodException("QS tile shape helpers");

            group.hook(animateShape).intercept(chain -> {
                if (!Boolean.TRUE.equals(roundShape.get()) || !"QSTileCornerRadius".equals(chain.getArg(1))) {
                    return chain.proceed();
                }
                return chain.proceed(new Object[] {diameterDp / 2f, chain.getArg(1), chain.getArg(2), chain.getArg(3)});
            });
            group.hook(tile).intercept(chain -> {
                if (!enabled) return chain.proceed();
                var previous = roundShape.get();
                roundShape.set(Boolean.TRUE.equals(chain.getArg(TILE_ICON_ONLY)));
                try { return chain.proceed(); }
                finally { if (previous == null) roundShape.remove(); else roundShape.set(previous); }
            });
            group.hook(tileExpandable).intercept(chain -> {
                var supplied = chain.getArg(TILE_MODIFIER);
                var original = supplied == null ? emptyModifier : originalModifiers.getOrDefault(supplied, supplied);
                if (!enabled && (supplied == null || original == supplied)) return chain.proceed();
                if (enabled && !Boolean.TRUE.equals(roundShape.get())) return chain.proceed();
                var args = chain.getArgs().toArray();
                args[TILE_MODIFIER] = original;
                if (!enabled) return chain.proceed(args);

                // Reserve the native row height before centering the square constrained by the column width.
                var cell = heightIn.invoke(null, original, diameterDp, diameterDp);
                var square = ratio.invoke(null, then.invoke(cell, center), 1f, false);
                originalModifiers.put(square, original);
                args[TILE_MODIFIER] = square;
                return chain.proceed(args);
            });
            group.commit();
            ready = true;
            Log.i(TAG, "Native circular quick settings tiles registered");
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            Log.i(TAG, "Native tile shape unavailable", error);
        }
    }

    private static Object center(Class<?> size, Class<?> modifier, Object empty) throws ReflectiveOperationException {
        try {
            return size.getField("WrapContentSizeCenter").get(null);
        } catch (NoSuchFieldException unoptimized) {
            var alignment = size.getClassLoader().loadClass("androidx.compose.ui.Alignment");
            var centered = QsTargets.alignment(alignment, "Center");
            return size.getMethod("wrapContentSize", modifier, alignment, boolean.class)
                    .invoke(null, empty, centered, false);
        }
    }

    private Method findMangled(Class<?> owner, String prefix, Class<?>... parameters) throws NoSuchMethodException {
        return QsTargets.unique(owner, method -> method.getName().startsWith(prefix)
                && Arrays.equals(method.getParameterTypes(), parameters));
    }
}
