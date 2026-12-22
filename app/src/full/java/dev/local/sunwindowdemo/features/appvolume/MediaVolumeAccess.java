package dev.local.sunwindowdemo.features.appvolume;

import android.app.Dialog;
import android.content.Context;
import android.view.View;
import dev.local.sunwindowdemo.core.ReflectiveAccess;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Collection;

/** Private members of the native vertical dialog, including its Kotlin source and optimized forms. */
record MediaVolumeAccess(Method bind, Class<?> dialog, Field vertical, Field visibility,
                         Method resetTimeout, Field viewModel, Field touchable) {
    static MediaVolumeAccess resolve(ClassLoader loader) throws ReflectiveOperationException {
        final String prefix = "com.android.systemui.volume.dialog.";
        var binder = loader.loadClass(prefix + "ui.binder.VolumeDialogViewBinder");
        var dialog = loader.loadClass(prefix + "VolumeDialog");
        var scope = loader.loadClass("kotlinx.coroutines.CoroutineScope");
        var model = loader.loadClass(prefix + "ui.viewmodel.VolumeDialogViewModel");
        return resolve(binder, dialog, scope, model);
    }

    static MediaVolumeAccess resolve(Class<?> binder, Class<?> dialog, Class<?> scope, Class<?> model)
            throws ReflectiveOperationException {
        Method bind = binding(binder, scope);
        var viewModel = ReflectiveAccess.field(binder, "viewModel");
        var touchable = ReflectiveAccess.field(model, "touchableBoundsViews");
        var visibility = ReflectiveAccess.field(dialog, "visibilityInteractor");
        var reset = ReflectiveAccess.method(visibility.getType(), "resetDismissTimeout");
        var vertical = ReflectiveAccess.field(dialog, "isVolumeDialogVertical");
        if (!Dialog.class.isAssignableFrom(dialog) || viewModel.getType() != model
                || !Collection.class.isAssignableFrom(touchable.getType())
                || vertical.getType() != boolean.class || Modifier.isStatic(reset.getModifiers())
                || reset.getReturnType() != void.class) {
            throw new NoSuchMethodException("native volume dialog members");
        }
        for (Field field : new Field[]{viewModel, touchable, visibility, vertical}) {
            if (Modifier.isStatic(field.getModifiers())) throw new NoSuchFieldException(field.getName());
        }
        return new MediaVolumeAccess(bind, dialog, vertical, visibility, reset, viewModel, touchable);
    }

    static Method binding(Class<?> binder, Class<?> scope) throws NoSuchMethodException {
        Method bind;
        try {
            bind = ReflectiveAccess.method(binder, "bind", scope, Dialog.class, boolean.class, boolean.class);
        } catch (NoSuchMethodException withoutAnimationArgument) {
            bind = ReflectiveAccess.method(binder, "bind", scope, Dialog.class, boolean.class);
        }
        if (bind.getReturnType() != void.class || Modifier.isStatic(bind.getModifiers())) {
            throw new NoSuchMethodException("volume dialog binding");
        }
        return bind;
    }

    static int viewId(Context context, String name) {
        return context.getResources().getIdentifier(name, "id", "com.android.systemui");
    }

    @SuppressWarnings("unchecked")
    Collection<View> bounds(Object binder) throws IllegalAccessException {
        return (Collection<View>) touchable.get(viewModel.get(binder));
    }
}
