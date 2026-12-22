package dev.local.sunwindowdemo;

import android.view.WindowManager;
import java.lang.reflect.Method;

/** SystemUI process only. Never fall back to an untrusted overlay when this ABI is missing. */
public final class SystemUiOverlay {
    private SystemUiOverlay() {}
    static final int TYPE = 2017;
    private static volatile Method trustedOverlay;

    @android.annotation.SuppressLint("BlockedPrivateApi")
    public static void trust(WindowManager.LayoutParams params) {
        try {
            Method method = trustedOverlay;
            if (method == null) {
                method = WindowManager.LayoutParams.class.getDeclaredMethod("setTrustedOverlay");
                if (java.lang.reflect.Modifier.isStatic(method.getModifiers()) || method.getReturnType() != void.class)
                    throw new NoSuchMethodException("setTrustedOverlay");
                trustedOverlay = method;
            }
            method.invoke(params);
        } catch (ReflectiveOperationException | RuntimeException failure) {
            throw new IllegalStateException("trusted overlay preflight", failure);
        }
    }
}
