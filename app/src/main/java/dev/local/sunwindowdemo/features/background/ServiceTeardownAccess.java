package dev.local.sunwindowdemo.features.background;

import android.os.Binder;
import dev.local.sunwindowdemo.hook.bridge.Hooks;
import java.lang.reflect.Method;

import static dev.local.sunwindowdemo.features.background.BackgroundHost.method;

/** Resolves the native service stop/teardown methods and keeps their caller attribution intact. */
final class ServiceTeardownAccess {
    private ServiceTeardownAccess() {}

    static Method resolve(Class<?> active, String name, Class<?> service) throws NoSuchMethodException {
        try {
            return method(active, name, void.class, service, boolean.class, int.class, int.class, int.class);
        } catch (NoSuchMethodException noCallerArguments) {
            return method(active, name, void.class, service, boolean.class, int.class);
        }
    }

    static int callingUid(Hooks.Chain chain) {
        return chain.getArgs().size() == 5 ? (Integer) chain.getArg(3) : Binder.getCallingUid();
    }

    static int callingPid(Hooks.Chain chain) {
        return chain.getArgs().size() == 5 ? (Integer) chain.getArg(4) : Binder.getCallingPid();
    }

    static void bringDown(Method target, Object owner, Object service, int policy, int uid, int pid)
            throws ReflectiveOperationException {
        if (target.getParameterCount() == 5) target.invoke(owner, service, true, policy, uid, pid);
        else target.invoke(owner, service, true, policy);
    }
}
