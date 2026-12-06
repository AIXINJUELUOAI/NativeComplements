package dev.local.sunwindowdemo.features.overview;

import android.os.Looper;
import java.lang.reflect.Field;
import java.lang.reflect.Method;

/** Declared-member lookups that fail fast so a changed launcher leaves the feature off. */
final class Reflect {
    private Reflect() {}

    static boolean onUiThread() { return Looper.myLooper() == Looper.getMainLooper(); }

    static Class<?> load(String name, ClassLoader loader) throws ClassNotFoundException {
        return Class.forName(name, false, loader);
    }

    static Method method(Class<?> type, String name, Class<?>... args) throws NoSuchMethodException {
        return type.getDeclaredMethod(name, args);
    }

    static Field field(Class<?> type, String name) throws NoSuchFieldException {
        Field result = type.getDeclaredField(name);
        result.setAccessible(true);
        return result;
    }
}
