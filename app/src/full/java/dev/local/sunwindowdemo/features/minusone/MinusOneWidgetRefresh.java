package dev.local.sunwindowdemo.features.minusone;

import android.os.Binder;
import android.os.Bundle;
import android.os.SystemClock;
import android.appwidget.AppWidgetManager;
import dev.local.sunwindowdemo.core.ModuleIdentity;
import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.WeakHashMap;
import java.util.function.Consumer;

/** Request content through AppWidgetService after the feed publishes measured sizes. */
public final class MinusOneWidgetRefresh {
    private static final long RETRY_MS = 30_000;

    private MinusOneWidgetRefresh() {}

    public static void install(XposedModule module, ClassLoader loader, Consumer<String> note) {
        XposedInterface.HookHandle optionsHook = null;
        try {
            String name = "com.android.server.appwidget.AppWidgetServiceImpl";
            Class<?> service = Class.forName(name, false, loader);
            Class<?> widget = Class.forName(name + "$Widget", false, loader);
            Class<?> host = Class.forName(name + "$Host", false, loader);
            Class<?> hostId = Class.forName(name + "$HostId", false, loader);
            Class<?> provider = Class.forName(name + "$Provider", false, loader);
            Class<?> callbackType = Class.forName("com.android.internal.appwidget.IAppWidgetHost", false, loader);
            Method options = method(service, "updateAppWidgetOptions", String.class, int.class, Bundle.class);
            Method listen = method(service, "startListening", callbackType, String.class, int.class, int[].class);
            Method lookup = method(service, "lookupWidgetLocked", int.class, int.class, String.class);
            Method views = method(widget, "getEffectiveViewsLocked");
            Method user = method(provider, "getUserId"), ownerUser = method(host, "getUserId");
            Method update = method(service, "sendUpdateIntentLocked", provider, int[].class, boolean.class);
            Field lock = field(service, "mLock"), widgetHost = field(widget, "host"), widgetProvider = field(widget, "provider");
            Field savedOptions = field(widget, "options");
            Field hostKey = field(host, "id");
            var callbacks = hostCallbacks(host, callbackType);
            Field keyUid = field(hostId, "uid"), keyPackage = field(hostId, "packageName"), keyId = field(hostId, "hostId");
            if (options.getReturnType() != void.class || lookup.getReturnType() != widget
                    || !listen.getReturnType().getName().equals("android.content.pm.ParceledListSlice")
                    || views.getReturnType() != android.widget.RemoteViews.class || user.getReturnType() != int.class
                    || ownerUser.getReturnType() != int.class || update.getReturnType() != void.class)
                throw new NoSuchMethodException("app widget refresh ABI");
            var lastRequest = new WeakHashMap<Object, Long>();
            String pkg = ModuleIdentity.FULL_PACKAGE;
            interface Request { void missing(Object instance, int uid, int id); }
            Request refresh = (instance, uid, id) -> {
                try {
                    synchronized (lock.get(instance)) {
                        Object bound = lookup.invoke(instance, id, uid, pkg);
                        if (bound == null || views.invoke(bound) != null
                                || !(savedOptions.get(bound) instanceof Bundle sizes)
                                || !sizes.containsKey(AppWidgetManager.OPTION_APPWIDGET_SIZES)) return;
                        Object owner = widgetHost.get(bound), target = widgetProvider.get(bound);
                        if (owner == null || target == null || callbacks.get(owner) == null) return;
                        Object key = hostKey.get(owner);
                        if (key == null || keyUid.getInt(key) != uid || !pkg.equals(keyPackage.get(key))
                                || keyId.getInt(key) != MinusOneActivity.HOST_ID
                                || !user.invoke(target).equals(ownerUser.invoke(owner))) return;
                        long now = SystemClock.elapsedRealtime();
                        Long last = lastRequest.get(bound);
                        if (last != null && now - last < RETRY_MS) return;
                        lastRequest.put(bound, now);
                        long identity = Binder.clearCallingIdentity();
                        try { update.invoke(instance, target, new int[]{id}, true); }
                        finally { Binder.restoreCallingIdentity(identity); }
                        note.accept("MINUS_ONE_WIDGET_REFRESH_REQUESTED id=" + id);
                    }
                } catch (ReflectiveOperationException | RuntimeException unavailable) {
                    note.accept("MINUS_ONE_WIDGET_REFRESH_FAILED " + unavailable.getClass().getSimpleName());
                }
            };
            optionsHook = module.hook(options).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                int uid = Binder.getCallingUid();
                Object result = chain.proceed();
                if (pkg.equals(chain.getArg(0))) refresh.missing(chain.getThisObject(), uid, (Integer) chain.getArg(1));
                return result;
            });
            module.hook(listen).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                int uid = Binder.getCallingUid();
                Object result = chain.proceed();
                if (pkg.equals(chain.getArg(1)) && (Integer) chain.getArg(2) == MinusOneActivity.HOST_ID
                        && chain.getArg(3) instanceof int[] ids && ids.length <= 128)
                    for (int id : ids) refresh.missing(chain.getThisObject(), uid, id);
                return result;
            });
            note.accept("MINUS_ONE_WIDGET_REFRESH_READY");
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            if (optionsHook != null) optionsHook.unhook();
            note.accept("MINUS_ONE_WIDGET_REFRESH_UNAVAILABLE " + unavailable.getClass().getSimpleName());
        }
    }

    @FunctionalInterface
    interface HostCallbacks { Object get(Object host) throws ReflectiveOperationException; }

    static HostCallbacks hostCallbacks(Class<?> host, Class<?> callbackType) throws ReflectiveOperationException {
        Method getter;
        try { getter = method(host, "getCallbacks"); }
        catch (NoSuchMethodException absent) {
            var legacy = field(host, "callbacks");
            if (legacy.getType() != callbackType) throw new NoSuchFieldException("app widget host callbacks ABI");
            return legacy::get;
        }
        if (getter.getReturnType() != callbackType) throw new NoSuchMethodException("app widget host callbacks ABI");
        return getter::invoke;
    }

    private static Method method(Class<?> type, String name, Class<?>... parameters) throws NoSuchMethodException {
        var method = type.getDeclaredMethod(name, parameters);
        method.setAccessible(true);
        return method;
    }

    private static Field field(Class<?> type, String name) throws NoSuchFieldException {
        var field = type.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }
}
