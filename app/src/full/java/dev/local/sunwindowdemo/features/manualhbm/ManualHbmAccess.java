package dev.local.sunwindowdemo.features.manualhbm;

import android.app.ActivityManager;
import android.content.Context;
import android.os.Handler;
import dev.local.sunwindowdemo.core.ReflectiveAccess;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;

/** Reads the active controller and its native limits on both display-service layouts. */
record ManualHbmAccess(Field displayId, Field context, Field handler, Field panel, Field range, Field controller,
                       Method allowed, Method updateHbm, Method updatePower, Method stop, Method mode,
                       int sunlight, Method currentUser, Limits limits, List<Method> callers) {
    record Limits(Method supports, Field enabled, Field state, Flag automatic, Flag time, Flag lowPower, Flag hdr) {
        boolean supported(Object controller) throws ReflectiveOperationException {
            return enabled.getBoolean(controller) && Boolean.TRUE.equals(supports.invoke(controller));
        }

        boolean eligible(Object controller) throws ReflectiveOperationException {
            if (!supported(controller)) return false;
            Object owner = state == null ? controller : state.get(controller);
            return owner != null && !automatic.read(owner) && time.read(owner)
                    && !lowPower.read(owner) && !hdr.read(owner);
        }
    }

    @FunctionalInterface
    interface Flag { boolean read(Object owner) throws ReflectiveOperationException; }

    static ManualHbmAccess resolve(Class<?> dpc) throws ReflectiveOperationException {
        Field range = null;
        Field controller;
        try {
            controller = instanceField(dpc, "mHbmController");
        } catch (NoSuchFieldException nested) {
            range = instanceField(dpc, "mBrightnessRangeController");
            controller = instanceField(range.getType(), "mHbmController");
        }
        Class<?> hbm = controller.getType();
        var id = instanceField(dpc, "mDisplayId");
        var context = instanceField(dpc, "mContext");
        var handler = instanceField(dpc, "mHandler");
        var panel = instanceField(dpc, "mDisplayDevice");
        if (id.getType() != int.class || context.getType() != Context.class
                || !Handler.class.isAssignableFrom(handler.getType())
                || !panel.getType().getName().equals("com.android.server.display.DisplayDevice"))
            throw new NoSuchFieldException("display owner");

        var callers = new ArrayList<>(List.of(method(hbm, "getCurrentBrightnessMax", float.class),
                method(hbm, "calculateHighBrightnessMode", int.class), method(dpc, "updatePowerState", void.class)));
        if (range != null) {
            callers.add(method(range.getType(), "getCurrentBrightnessMax", float.class));
            callers.add(method(range.getType(), "isHbmCurrentlyAllowed", boolean.class));
        }
        var currentUser = ActivityManager.class.getMethod("getCurrentUser");
        var brightnessInfo = Class.forName("android.hardware.display.BrightnessInfo");
        var sunlight = brightnessInfo.getField("HIGH_BRIGHTNESS_MODE_SUNLIGHT");
        return new ManualHbmAccess(id, context, handler, panel, range, controller,
                method(hbm, "isHbmCurrentlyAllowed", boolean.class), method(hbm, "updateHbmMode", void.class),
                method(dpc, "sendUpdatePowerState", void.class), method(dpc, "stop", void.class),
                method(hbm, "getHighBrightnessMode", int.class), sunlight.getInt(null), currentUser,
                limits(hbm), List.copyOf(callers));
    }

    Object controller(Object dpc) throws IllegalAccessException {
        Object owner = range == null ? dpc : range.get(dpc);
        return owner == null ? null : controller.get(owner);
    }

    static Limits limits(Class<?> hbm) throws ReflectiveOperationException {
        var supports = method(hbm, "deviceSupportsHbm", boolean.class);
        var enabled = booleanField(hbm, "mHbmControllerIsEnabled");
        Field state;
        try {
            state = instanceField(hbm, "mState");
        } catch (NoSuchFieldException direct) {
            return new Limits(supports, enabled, null, booleanField(hbm, "mIsAutoBrightnessEnabled")::getBoolean,
                    booleanField(hbm, "mIsTimeAvailable")::getBoolean, booleanField(hbm, "mIsBlockedByLowPowerMode")::getBoolean,
                    booleanField(hbm, "mIsHdrLayerPresent")::getBoolean);
        }
        var type = state.getType();
        return new Limits(supports, enabled, state, getter(type, "isAutoBrightnessEnabled"), getter(type, "isTimeAvailable"),
                getter(type, "isBlockedByLowPowerMode"), getter(type, "isHdrLayerPresent"));
    }

    private static Flag getter(Class<?> type, String name) throws NoSuchMethodException {
        var member = method(type, name, boolean.class);
        return owner -> (Boolean) member.invoke(owner);
    }

    private static Field booleanField(Class<?> type, String name) throws NoSuchFieldException {
        var field = instanceField(type, name);
        if (field.getType() != boolean.class) throw new NoSuchFieldException(name);
        return field;
    }

    private static Field instanceField(Class<?> type, String name) throws NoSuchFieldException {
        var field = ReflectiveAccess.field(type, name);
        if (Modifier.isStatic(field.getModifiers())) throw new NoSuchFieldException(name);
        return field;
    }

    private static Method method(Class<?> type, String name, Class<?> returns) throws NoSuchMethodException {
        var method = ReflectiveAccess.method(type, name);
        if (Modifier.isStatic(method.getModifiers()) || method.getReturnType() != returns) throw new NoSuchMethodException(name);
        return method;
    }
}
