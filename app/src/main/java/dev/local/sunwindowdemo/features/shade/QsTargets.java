package dev.local.sunwindowdemo.features.shade;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.function.Predicate;

/** Inspect the Compose classes loaded by this SystemUI, including R8's reduced signatures. */
final class QsTargets {
    private QsTargets() {}
    static final int TRACK_MODIFIER = 9;
    static final int COMPOSER = 14;

    static Method unique(Class<?> owner, Predicate<Method> matches) throws NoSuchMethodException {
        Method result = null;
        for (Method method : owner.getDeclaredMethods()) {
            if (!matches.test(method)) continue;
            if (result != null) throw new NoSuchMethodException("Ambiguous " + owner.getName());
            result = method;
        }
        if (result == null) throw new NoSuchMethodException(owner.getName());
        return result;
    }

    static Method stateFactory(ClassLoader loader) throws ReflectiveOperationException {
        Class<?> state = loader.loadClass("androidx.compose.runtime.MutableState");
        return unique(loader.loadClass("androidx.compose.runtime.SnapshotStateKt"), method -> {
            if (!method.getName().equals("mutableStateOf$default") || !Modifier.isStatic(method.getModifiers())
                    || !Modifier.isPublic(method.getModifiers()) || !state.isAssignableFrom(method.getReturnType())) return false;
            Class<?>[] types = method.getParameterTypes();
            return Arrays.equals(types, new Class<?>[]{Object.class}) ||
                    (types.length == 4 && types[0] == Object.class && types[1].getName().equals("androidx.compose.runtime.SnapshotMutationPolicy")
                            && types[2] == int.class && types[3] == Object.class);
        });
    }

    static boolean reducedCompose(ClassLoader loader) throws ReflectiveOperationException {
        return stateFactory(loader).getParameterCount() == 1;
    }

    static boolean staticUi(Method method) {
        return Modifier.isStatic(method.getModifiers()) && method.getReturnType() == void.class;
    }

    static Object alignment(Class<?> type, String name) throws ReflectiveOperationException {
        var companion = type.getField("Companion").get(null);
        try {
            return companion.getClass().getMethod("get" + name).invoke(companion);
        } catch (NoSuchMethodException optimized) {
            return companion.getClass().getField(name).get(null);
        }
    }

    static Method brightnessSlider(Class<?> type, Class<?> modifier, Class<?> composer) throws NoSuchMethodException {
        return unique(type, method -> {
            var args = method.getParameterTypes();
            if (!staticUi(method) || !method.getName().equals("BrightnessSlider")) return false;
            if (args.length == 20) {
                return args[11] == modifier && args[16] == composer
                        && args[2] == boolean.class && args[9].getName().equals("kotlin.jvm.functions.Function1");
            }
            return args.length == 18 && args[COMPOSER] == composer && args[TRACK_MODIFIER] == modifier;
        });
    }
}
