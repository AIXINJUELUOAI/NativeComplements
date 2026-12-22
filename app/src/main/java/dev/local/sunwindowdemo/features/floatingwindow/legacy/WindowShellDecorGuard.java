package dev.local.sunwindowdemo;

import android.app.ActivityManager;
import android.view.SurfaceControl;
import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.IntPredicate;

/** Suppresses native WMShell window captions/handles on module-owned tasks across rotation transitions. */
final class WindowShellDecorGuard {
    private WindowShellDecorGuard() {}

    static boolean shouldSuppress(ActivityManager.RunningTaskInfo taskInfo) {
        return shouldSuppress(taskInfo, SystemUiHost::ownsTask);
    }

    static boolean shouldSuppress(ActivityManager.RunningTaskInfo taskInfo, IntPredicate owns) {
        return taskInfo != null && taskInfo.taskId > 0 && owns.test(taskInfo.taskId);
    }

    static void install(XposedModule module, ClassLoader cl, Consumer<String> note) {
        String[] targets = {
            "com.android.wm.shell.windowdecor.DesktopModeWindowDecorViewModel",
            "com.android.wm.shell.windowdecor.CaptionWindowDecorViewModel",
        };
        int ready = 0;
        for (String name : targets) {
            List<XposedInterface.HookHandle> handles = new ArrayList<>();
            try {
                Class<?> model = Class.forName(name, false, cl);
                Method opening = exact(model, "onTaskOpening", boolean.class,
                    ActivityManager.RunningTaskInfo.class, SurfaceControl.class,
                    SurfaceControl.Transaction.class, SurfaceControl.Transaction.class);
                Method changing = exact(model, "onTaskChanging", void.class,
                    ActivityManager.RunningTaskInfo.class, SurfaceControl.class,
                    SurfaceControl.Transaction.class, SurfaceControl.Transaction.class);
                Method infoChanged = exact(model, "onTaskInfoChanged", void.class,
                    ActivityManager.RunningTaskInfo.class);
                Method destroy = exact(model, "destroyWindowDecoration", void.class,
                    ActivityManager.RunningTaskInfo.class);
                handles.add(module.hook(opening).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                    ActivityManager.RunningTaskInfo info = (ActivityManager.RunningTaskInfo) chain.getArg(0);
                    if (shouldSuppress(info)) {
                        destroy.invoke(chain.getThisObject(), info);
                        return false;
                    }
                    return chain.proceed();
                }));
                handles.add(module.hook(changing).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                    ActivityManager.RunningTaskInfo info = (ActivityManager.RunningTaskInfo) chain.getArg(0);
                    if (shouldSuppress(info)) {
                        destroy.invoke(chain.getThisObject(), info);
                        return null;
                    }
                    return chain.proceed();
                }));
                handles.add(module.hook(infoChanged).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                    ActivityManager.RunningTaskInfo info = (ActivityManager.RunningTaskInfo) chain.getArg(0);
                    if (shouldSuppress(info)) {
                        destroy.invoke(chain.getThisObject(), info);
                        return null;
                    }
                    return chain.proceed();
                }));
                ready++;
                note.accept("WINDOW_SHELL_DECOR_READY " + model.getSimpleName());
            } catch (Throwable unavailable) {
                for (XposedInterface.HookHandle h : handles) try { h.unhook(); } catch (Throwable ignored) {}
                note.accept("WINDOW_SHELL_DECOR_UNAVAILABLE " + name + " " + unavailable.getClass().getSimpleName());
            }
        }
        if (ready == 0) note.accept("WINDOW_SHELL_DECOR_UNAVAILABLE none");
    }

    private static Method exact(Class<?> owner, String name, Class<?> returns, Class<?>... params)
            throws NoSuchMethodException {
        Method method = owner.getDeclaredMethod(name, params);
        if (method.getReturnType() != returns || Modifier.isStatic(method.getModifiers())) {
            throw new NoSuchMethodException(owner.getName() + "." + name);
        }
        method.setAccessible(true);
        return method;
    }
}
