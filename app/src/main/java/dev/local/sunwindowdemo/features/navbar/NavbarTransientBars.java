package dev.local.sunwindowdemo.features.navbar;

import android.app.BroadcastOptions;
import android.app.KeyguardManager;
import android.content.Context;
import android.content.Intent;
import android.os.Looper;
import android.view.Display;
import android.view.WindowInsets;
import dev.local.sunwindowdemo.core.LauncherTargets;
import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.function.Supplier;

/** Reports the default display's native transient navigation bar state to its Launcher. */
final class NavbarTransientBars {
    static final String ACTION = NavbarStore.AUTHORITY + ".TRANSIENT_BARS";
    static final String SHOWING = "showing";

    private NavbarTransientBars() {}

    static void install(XposedModule module, ClassLoader loader, Supplier<Context> systemUi) {
        var hooks = new ArrayList<XposedInterface.HookHandle>();
        try {
            Class<?> delegate = Class.forName("com.android.systemui.navigationbar.TaskbarDelegate", false, loader);
            var transientShowing = delegate.getDeclaredField("mTaskbarTransientShowing");
            var display = delegate.getDeclaredField("mDefaultDisplayId");
            if (transientShowing.getType() != boolean.class || display.getType() != int.class)
                throw new NoSuchFieldException("Taskbar transient state");
            transientShowing.setAccessible(true);
            display.setAccessible(true);
            Method show = delegate.getDeclaredMethod("showTransient", int.class, int.class, boolean.class);
            Method hide = delegate.getDeclaredMethod("abortTransient", int.class, int.class);
            for (Method event : new Method[]{show, hide}) {
                if (event.getReturnType() != void.class) throw new NoSuchMethodException(event.getName());
                hooks.add(module.hook(event).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                    Object result = chain.proceed();
                    if (Looper.myLooper() != Looper.getMainLooper() || (int) chain.getArg(0) != Display.DEFAULT_DISPLAY
                            || ((int) chain.getArg(1) & WindowInsets.Type.navigationBars()) == 0)
                        return result;
                    Object owner = chain.getThisObject();
                    if (display.getInt(owner) != Display.DEFAULT_DISPLAY) return result;
                    Context app = systemUi.get();
                    // A zero-sized navigation inset can make the system pass false even for a bottom swipe.
                    if (app != null) {
                        try {
                            publish(app, transientShowing.getBoolean(owner));
                        } catch (RuntimeException failure) {
                            NavbarHost.log(module, "IMMERSIVE_TRANSIENT_PUBLISH_UNAVAILABLE", failure);
                        }
                    }
                    return result;
                }));
            }
            NavbarHost.log(module, "IMMERSIVE_TRANSIENT_BARS_READY", null);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
            for (var hook : hooks) try { hook.unhook(); } catch (RuntimeException ignored) {}
            NavbarHost.log(module, "IMMERSIVE_TRANSIENT_BARS_UNAVAILABLE", failure);
        }
    }

    private static void publish(Context app, boolean showing) {
        String target = LauncherTargets.home(app);
        if (target == null) return;
        KeyguardManager keyguard = app.getSystemService(KeyguardManager.class);
        boolean visible = showing && keyguard != null && !keyguard.isKeyguardLocked();
        Intent state = new Intent(ACTION).setPackage(target).addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
                .putExtra(SHOWING, visible);
        app.sendBroadcast(state, null, BroadcastOptions.makeBasic().setShareIdentityEnabled(true).toBundle());
    }
}
