package dev.local.sunwindowdemo.features.multiapp;

import android.content.ComponentName;
import android.content.Context;
import android.graphics.drawable.Drawable;
import android.os.UserHandle;
import android.view.View;
import dev.local.sunwindowdemo.core.ReflectiveAccess;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.function.Predicate;

/** Member shapes of the native drawer, icon and model paths. */
final class MultiAppLauncherAccess {
    private MultiAppLauncherAccess() {}

    record Item(Field user, Method component) {
        static Item resolve(Class<?> type) throws ReflectiveOperationException {
            var user = ReflectiveAccess.field(type, "user");
            var component = ReflectiveAccess.method(type, "getTargetComponent");
            if (user.getType() != UserHandle.class || component.getReturnType() != ComponentName.class
                    || Modifier.isStatic(user.getModifiers()) || Modifier.isStatic(component.getModifiers())) {
                throw new NoSuchMethodException("Launcher item identity");
            }
            return new Item(user, component);
        }
    }

    record Drawer(Method setup, Method rebind, Field page) {
        static Drawer resolve(Class<?> container, Class<?> holder) throws ReflectiveOperationException {
            var setup = ReflectiveAccess.method(holder, "setup", View.class, Predicate.class);
            var rebind = ReflectiveAccess.method(container, "rebindAdapters", boolean.class);
            var page = ReflectiveAccess.field(holder, "mType");
            if (setup.getReturnType() != void.class || rebind.getReturnType() != void.class
                    || Modifier.isStatic(page.getModifiers())
                    || (page.getType() != int.class && page.getType() != byte.class)) {
                throw new NoSuchMethodException("Launcher personal drawer");
            }
            return new Drawer(setup, rebind, page);
        }

        boolean personal(Object holder) throws IllegalAccessException {
            // Both implementations set the personal holder to 0. Reflection widens byte to int.
            return page.getInt(holder) == 0;
        }
    }

    record Badge(Field bitmap, Field custom, Method newIcon, Method standardIcon, Method iconFactory,
                 Method drawable, Method type, int contextArgument) {
        static Badge resolve(Class<?> row, Class<?> bubble, Class<?> info, Class<?> shape)
                throws ReflectiveOperationException {
            var bitmap = ReflectiveAccess.field(row, "bitmap");
            var custom = ReflectiveAccess.field(info, "badgeInfo");
            var newIcon = iconMethod(row, "newIcon");
            var standard = ReflectiveAccess.method(bubble, "setStandardIcon", row);
            var factory = ReflectiveAccess.method(info, "newIcon", Context.class, int.class, shape);
            var drawable = iconMethod(info, "getBadgeDrawable");
            var type = ReflectiveAccess.method(info, "getBadgeType");
            if (bitmap.getType() != info || custom.getType() != info || drawable.getReturnType() != Drawable.class
                    || !type.getReturnType().isEnum() || standard.getReturnType() != void.class
                    || !Drawable.class.isAssignableFrom(factory.getReturnType())
                    || factory.getReturnType() != newIcon.getReturnType()) {
                throw new NoSuchMethodException("Launcher clone badge");
            }
            return new Badge(bitmap, custom, newIcon, standard, factory, drawable, type,
                    drawable.getParameterTypes()[0] == Context.class ? 0 : 1);
        }

        boolean nativeClone(Object info) throws ReflectiveOperationException {
            return custom.get(info) == null && type.invoke(info) instanceof Enum<?> badge && "CLONE".equals(badge.name());
        }

        private static Method iconMethod(Class<?> type, String name) throws NoSuchMethodException {
            try {
                return ReflectiveAccess.method(type, name, Context.class, int.class);
            } catch (NoSuchMethodException legacyAbsent) {
                return ReflectiveAccess.method(type, name, int.class, Context.class);
            }
        }
    }

    record Model(Method launcherState, Method modelGetter, Field modelField, Method callbacks, Method packageChanged) {
        static Model resolve(Class<?> state, Class<?> model) throws ReflectiveOperationException {
            Method launcherState, getter = null;
            Field field = null;
            try {
                launcherState = ReflectiveAccess.method(state, "getInstance", Context.class);
                getter = ReflectiveAccess.method(state, "getModel");
            } catch (NoSuchMethodException legacyAbsent) {
                // The QPR2 Pixel Launcher keeps the singleton accessor on Companion and exposes model as a field.
                var companion = Class.forName(state.getName() + "$Companion", false, state.getClassLoader());
                launcherState = ReflectiveAccess.method(companion, "getInstance", Context.class);
                field = ReflectiveAccess.field(state, "model");
            }
            var callbacks = ReflectiveAccess.method(model, "newModelCallbacks");
            var changed = ReflectiveAccess.method(callbacks.getReturnType(), "onPackageChanged", String.class, UserHandle.class);
            if (launcherState.getReturnType() != state || !Modifier.isStatic(launcherState.getModifiers())
                    || (field == null ? getter.getReturnType() : field.getType()) != model
                    || changed.getReturnType() != void.class || Modifier.isStatic(changed.getModifiers())) {
                throw new NoSuchMethodException("Launcher model refresh");
            }
            return new Model(launcherState, getter, field, callbacks, changed);
        }

        Object commands(Context context) throws ReflectiveOperationException {
            Object state = launcherState.invoke(null, context);
            return callbacks.invoke(modelField == null ? modelGetter.invoke(state) : modelField.get(state));
        }
    }

    static Class<?> type(ClassLoader loader, String name) throws ClassNotFoundException {
        return Class.forName("com.android.launcher3." + name, false, loader);
    }
}
