package dev.local.sunwindowdemo.features.navbar;

import android.content.res.Resources;
import android.graphics.Insets;
import android.util.SparseArray;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.view.inspector.WindowInspector;
import dev.local.sunwindowdemo.core.ReflectiveAccess;
import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;

// Adapted from mozixun (LFRon), PR #23, commit 08f6e6e.
/** Lets the keyguard window apply its own visibility request to a navigation bar with no inset. */
final class NavbarShadeVisibility {
    private final int shadeWindowType, navigationModeResource;
    private final Field consumers;
    private final Method getControl, getType, getHint, applyVisibility, getAnimationType;
    private final int none, show, hide;

    NavbarShadeVisibility(Class<?> controller, Class<?> consumer)
            throws ReflectiveOperationException {
        shadeWindowType = WindowManager.LayoutParams.class.getField("TYPE_NOTIFICATION_SHADE").getInt(null);
        navigationModeResource = Resources.getSystem().getIdentifier("config_navBarInteractionMode", "integer", "android");
        if (navigationModeResource == 0) throw new Resources.NotFoundException("config_navBarInteractionMode");
        consumers = ReflectiveAccess.field(controller, "mSourceConsumers");
        getControl = ReflectiveAccess.method(consumer, "getControl");
        Class<?> control = getControl.getReturnType();
        getType = ReflectiveAccess.method(control, "getType");
        getHint = ReflectiveAccess.method(control, "getInsetsHint");
        applyVisibility = ReflectiveAccess.method(consumer, "applyRequestedVisibilityAndPositionToControl");
        getAnimationType = ReflectiveAccess.method(controller, "getAnimationType", int.class);
        none = controller.getField("ANIMATION_TYPE_NONE").getInt(null);
        show = controller.getField("ANIMATION_TYPE_SHOW").getInt(null);
        hide = controller.getField("ANIMATION_TYPE_HIDE").getInt(null);
        if (consumers.getType() != SparseArray.class || getType.getReturnType() != int.class
                || getHint.getReturnType() != Insets.class || getAnimationType.getReturnType() != int.class
                || applyVisibility.getReturnType() != void.class)
            throw new NoSuchMethodException("Shade navigation visibility ABI");
    }

    static NavbarShadeVisibility install(XposedModule module, ClassLoader loader, NavbarHost host,
            List<XposedInterface.HookHandle> hooks) {
        try {
            Class<?> controller = Class.forName("android.view.InsetsController", false, loader);
            Class<?> token = Class.forName("android.view.inputmethod.ImeTracker$Token", false, loader);
            NavbarShadeVisibility access = new NavbarShadeVisibility(controller,
                    Class.forName("android.view.InsetsSourceConsumer", false, loader));
            Method caller = controller.getDeclaredMethod("applyAnimation", int.class, boolean.class,
                    boolean.class, token);
            Method target = controller.getDeclaredMethod("applyAnimation", int.class, boolean.class,
                    boolean.class, boolean.class, token);
            if (!WindowInsetsController.class.isAssignableFrom(controller) || caller.getReturnType() != void.class
                    || target.getReturnType() != void.class || !module.deoptimize(caller))
                throw new IllegalStateException("InsetsController default animation unavailable");
            hooks.add(module.hook(target).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                Object result = chain.proceed();
                if (((int) chain.getArg(0) & WindowInsets.Type.navigationBars()) != 0)
                    host.syncShadeVisibility((WindowInsetsController) chain.getThisObject());
                return result;
            }));
            NavbarHost.log(module, "IMMERSIVE_SHADE_READY", null);
            return access;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            NavbarHost.log(module, "IMMERSIVE_SHADE_INSTALL_UNAVAILABLE", error);
            return null;
        }
    }

    boolean sync(WindowInsetsController requestingController) throws ReflectiveOperationException {
        boolean matched = false;
        for (View root : WindowInspector.getGlobalWindowViews()) {
            WindowInsetsController controller = shadeController(root, requestingController);
            if (controller == null) continue;
            syncNavigationControl(controller);
            matched = true;
        }
        return matched;
    }

    private WindowInsetsController shadeController(View root, WindowInsetsController requestingController) {
        if (!(root.getLayoutParams() instanceof WindowManager.LayoutParams params)
                || params.type != shadeWindowType || !root.isAttachedToWindow()) return null;
        WindowInsetsController controller = root.getWindowInsetsController();
        if (controller == null || (requestingController != null && controller != requestingController)) return null;
        int mode = root.getResources().getInteger(navigationModeResource);
        return NavbarHost.eligible(true, root.getDisplay(), mode) ? controller : null;
    }

    private void syncNavigationControl(WindowInsetsController controller) throws ReflectiveOperationException {
        int navigation = WindowInsets.Type.navigationBars();
        int animation = (int) getAnimationType.invoke(controller, navigation);
        if (animation != none && animation != show && animation != hide) return;
        SparseArray<?> sources = (SparseArray<?>) consumers.get(controller);
        for (int i = 0; i < sources.size(); i++) {
            Object consumer = sources.valueAt(i);
            Object control = getControl.invoke(consumer);
            if (control == null || (int) getType.invoke(control) != navigation
                    || !Insets.NONE.equals(getHint.invoke(control))) continue;
            // The default runner never visits SIDE_NONE. Use the consumer's current request,
            // leash, position and transaction applier for either direction, including reacquisition.
            applyVisibility.invoke(consumer);
        }
    }
}
