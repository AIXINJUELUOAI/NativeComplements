package dev.local.sunwindowdemo.features.navbar;

import android.graphics.Rect;
import android.view.View;
import io.github.libxposed.api.XposedModule;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.concurrent.Executor;
import java.util.function.Consumer;

/** Adapts Launcher's compositor-luminance sampler to the module's own navigation panel. */
final class NavbarTaskbarSampling {
    private final Class<?> callback;
    private final Constructor<?> constructor;
    private final Field sampledArea, visible, enabled, first, lastLuma;
    private final Method update;

    private NavbarTaskbarSampling(ClassLoader loader) throws ReflectiveOperationException {
        Class<?> helper = Class.forName("com.android.wm.shell.shared.handles.RegionSamplingHelper", false, loader);
        callback = Class.forName(helper.getName() + "$SamplingCallback", false, loader);
        constructor = helper.getDeclaredConstructor(View.class, callback, Executor.class, Executor.class);
        sampledArea = field(helper, "mSamplingRequestBounds", Rect.class);
        visible = field(helper, "mWindowVisible", boolean.class);
        enabled = field(helper, "mSamplingEnabled", boolean.class);
        first = field(helper, "mFirstSamplingAfterStart", boolean.class);
        lastLuma = field(helper, "mLastMedianLuma", float.class);
        update = helper.getDeclaredMethod("updateSamplingListener");
        if (!callback.isInterface() || callback.getMethod("getSampledRegion").getReturnType() != Rect.class
                || callback.getMethod("onRegionDarknessChanged", boolean.class).getReturnType() != void.class
                || update.getReturnType() != void.class)
            throw new NoSuchMethodException("Taskbar luma sampling");
    }

    static NavbarTaskbarSampling resolve(XposedModule module, ClassLoader loader) {
        try {
            return new NavbarTaskbarSampling(loader);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
            NavbarHost.log(module, "IMMERSIVE_TASKBAR_LUMA_UNAVAILABLE", failure);
            return null;
        }
    }

    Object create(View view, Executor background, Rect region, Consumer<Boolean> darkness) throws ReflectiveOperationException {
        Object callbackProxy = Proxy.newProxyInstance(callback.getClassLoader(), new Class<?>[]{callback},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getSampledRegion" -> new Rect(region);
                    case "onRegionDarknessChanged" -> { darkness.accept((Boolean) args[0]); yield null; }
                    case "isSamplingEnabled" -> true;
                    case "equals" -> proxy == args[0];
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "toString" -> "Taskbar handle luminance callback";
                    default -> throw new UnsupportedOperationException(method.getName());
                });
        return constructor.newInstance(view, callbackProxy, view.getContext().getMainExecutor(), background);
    }

    void setRegion(Object sampler, Rect region) throws ReflectiveOperationException {
        Rect nativeRegion = (Rect) sampledArea.get(sampler);
        if (enabled.getBoolean(sampler) && nativeRegion.equals(region)) return;
        nativeRegion.set(region);
        if (!enabled.getBoolean(sampler)) {
            visible.setBoolean(sampler, true);
            enabled.setBoolean(sampler, true);
            first.setBoolean(sampler, true);
            lastLuma.setFloat(sampler, -1f);
        }
        update.invoke(sampler);
    }

    private static Field field(Class<?> type, String name, Class<?> expected) throws ReflectiveOperationException {
        Field field = type.getDeclaredField(name);
        if (field.getType() != expected) throw new NoSuchFieldException(name);
        field.setAccessible(true);
        return field;
    }
}
