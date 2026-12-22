package dev.local.sunwindowdemo.features.multiapp;

import android.content.Context;
import android.content.res.XmlResourceParser;
import android.os.Build;
import android.util.ArrayMap;
import android.util.SparseArray;
import dev.local.sunwindowdemo.core.ReflectiveAccess;
import dev.local.sunwindowdemo.hook.bridge.Hooks;
import java.io.File;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.Map;
import java.util.function.Consumer;

/** Adjusts the native clone quota before UserManagerService publishes its user types. */
public final class MultiAppQuotaAccess {
    private static final int CLONE_PROFILE_LIMIT = 15;

    private MultiAppQuotaAccess() {}

    public static void install(Hooks hooks, ClassLoader loader, Consumer<String> note) {
        if (Build.VERSION.SDK_INT != 37) return;
        try {
            String pm = "com.android.server.pm.";
            var factory = Class.forName(pm + "UserTypeFactory", false, loader);
            var customize = ReflectiveAccess.method(factory, "customizeBuilders", ArrayMap.class, XmlResourceParser.class);
            var userTypes = ReflectiveAccess.method(factory, "getUserTypes");
            var serviceConstructor = Class.forName(pm + "UserManagerService", false, loader).getDeclaredConstructor(
                    Context.class, Class.forName(pm + "PackageManagerService", false, loader),
                    Class.forName(pm + "UserDataPreparer", false, loader),
                    Class.forName(pm + "UserJourneyLogger", false, loader), Object.class, File.class, SparseArray.class);
            var limits = new BuilderLimits(Class.forName(pm + "UserTypeDetails$Builder", false, loader));
            if (customize.getReturnType() != void.class || !Modifier.isStatic(customize.getModifiers())
                    || userTypes.getReturnType() != ArrayMap.class || !Modifier.isStatic(userTypes.getModifiers())) {
                throw new NoSuchMethodException("UserTypeFactory");
            }
            if (!hooks.deoptimize(userTypes) || !hooks.deoptimize(serviceConstructor)) {
                throw new IllegalStateException("UserTypeFactory callers");
            }
            hooks.hook(customize).intercept(chain -> {
                var result = chain.proceed();
                // Let the ROM finish applying its overlay before adjusting this factory-local builder.
                try {
                    if (chain.getArg(0) instanceof Map<?, ?> builders) limits.apply(builders, note);
                } catch (IllegalAccessException | RuntimeException | LinkageError failure) {
                    note.accept("MULTIAPP_QUOTA_APPLY_FAILED " + failure.getClass().getSimpleName());
                }
                return result;
            });
            note.accept("MULTIAPP_QUOTA_HOOK_READY");
        } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
            note.accept("MULTIAPP_QUOTA_HOOK_UNAVAILABLE " + failure.getClass().getSimpleName());
        }
    }

    record BuilderLimits(Field enabled, Field device, Field parent) {
        BuilderLimits(Class<?> builder) throws NoSuchFieldException {
            this(builderInt(builder, "mEnabled"), builderInt(builder, "mMaxAllowed"),
                    builderInt(builder, "mMaxAllowedPerParent"));
        }

        void apply(Map<?, ?> builders, Consumer<String> note) throws IllegalAccessException {
            Object clone = builders.get(MultiAppPlatform.CLONE);
            if (!enabled.getDeclaringClass().isInstance(clone)) return;
            int oldDevice = device.getInt(clone);
            int oldParent = parent.getInt(clone);
            if (enabled.getInt(clone) == 0 || oldDevice <= 0 || oldParent <= 0) return;
            if (oldDevice >= CLONE_PROFILE_LIMIT && oldParent >= CLONE_PROFILE_LIMIT) return;

            int nextDevice = Math.max(oldDevice, CLONE_PROFILE_LIMIT);
            int nextParent = Math.max(oldParent, CLONE_PROFILE_LIMIT);
            device.setInt(clone, nextDevice);
            boolean complete = false;
            try {
                parent.setInt(clone, nextParent);
                complete = true;
            } finally {
                if (!complete) device.setInt(clone, oldDevice);
            }
            note.accept("MULTIAPP_QUOTA_APPLIED device=" + nextDevice + " perParent=" + nextParent);
        }

        private static Field builderInt(Class<?> builder, String name) throws NoSuchFieldException {
            var field = ReflectiveAccess.field(builder, name);
            if (field.getDeclaringClass() != builder || field.getType() != int.class
                    || (field.getModifiers() & (Modifier.STATIC | Modifier.FINAL)) != 0) {
                throw new NoSuchFieldException(name);
            }
            return field;
        }
    }
}
