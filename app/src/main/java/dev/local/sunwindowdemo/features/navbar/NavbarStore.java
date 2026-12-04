package dev.local.sunwindowdemo.features.navbar;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Bundle;

/** Immersive navigation preferences; historical per-app rules are ignored. */
public final class NavbarStore {
    public static final String AUTHORITY = "dev.nativecomplements.module.navbar";
    public static final String BOTTOM_STYLE = "bottom_style";
    public static final String HANDLE_WIDTH = "handle_width_percent", HANDLE_HEIGHT = "handle_height_dp";
    public static final int MIN_WIDTH = 10, MAX_WIDTH = 75, MAX_HEIGHT = 6;
    static final HandleSize DEFAULT_SIZE = new HandleSize(0, MAX_HEIGHT);
    public static final String IDLE_OPACITY = "landscape_idle_opacity", ACTIVE_OPACITY = "landscape_active_opacity";
    public static final HandleOpacity DEFAULT_OPACITY = new HandleOpacity(30, 65);

    public record HandleOpacity(int idle, int active) {
        public HandleOpacity {
            idle = Math.max(0, Math.min(100, idle));
            active = Math.max(idle, Math.min(100, active));
        }

        public float value(boolean landscape, boolean highlighted) {
            return (landscape && !highlighted ? idle : active) / 100f;
        }
    }

    public record HandleSize(int width, int heightDp) {
        public HandleSize {
            width = width == 0 ? 0 : Math.max(MIN_WIDTH, Math.min(MAX_WIDTH, width));
            heightDp = Math.max(0, Math.min(MAX_HEIGHT, heightDp));
        }

        public int widthPercent(boolean landscape) {
            return width == 0 ? (landscape ? 38 : 35) : width;
        }
    }

    private NavbarStore() {}

    public static SharedPreferences preferences(Context context) {
        return context.createDeviceProtectedStorageContext().getSharedPreferences("navbar_immersive", Context.MODE_PRIVATE);
    }

    public static Bundle systemSnapshot(Context context) {
        Bundle result = new Bundle();
        SharedPreferences prefs = preferences(context);
        result.putBoolean("enabled", prefs.getBoolean("enabled", false));
        result.putBoolean(BOTTOM_STYLE, prefs.getBoolean(BOTTOM_STYLE, false));
        HandleSize size = handleSize(prefs);
        result.putInt(HANDLE_WIDTH, size.width());
        result.putInt(HANDLE_HEIGHT, size.heightDp());
        HandleOpacity opacity = handleOpacity(prefs);
        result.putInt(IDLE_OPACITY, opacity.idle());
        result.putInt(ACTIVE_OPACITY, opacity.active());
        return result;
    }

    public static void setEnabled(Context context, boolean enabled) {
        set(context, "enabled", enabled);
    }

    public static void setBottomStyle(Context context, boolean enabled) {
        set(context, BOTTOM_STYLE, enabled);
    }

    public static HandleSize handleSize(SharedPreferences prefs) {
        return new HandleSize(prefs.getInt(HANDLE_WIDTH, 0), prefs.getInt(HANDLE_HEIGHT, MAX_HEIGHT));
    }

    static HandleSize handleSize(Bundle settings) {
        return new HandleSize(settings.getInt(HANDLE_WIDTH, 0), settings.getInt(HANDLE_HEIGHT, MAX_HEIGHT));
    }

    public static void setHandleWidth(Context context, int percent) {
        setDimension(context, HANDLE_WIDTH, Math.max(MIN_WIDTH, Math.min(MAX_WIDTH, percent)));
    }

    public static void setHandleHeight(Context context, int dp) {
        setDimension(context, HANDLE_HEIGHT, Math.max(0, Math.min(MAX_HEIGHT, dp)));
    }

    public static HandleOpacity handleOpacity(SharedPreferences prefs) {
        return new HandleOpacity(prefs.getInt(IDLE_OPACITY, DEFAULT_OPACITY.idle()),
                prefs.getInt(ACTIVE_OPACITY, DEFAULT_OPACITY.active()));
    }

    static HandleOpacity handleOpacity(Bundle settings) {
        return new HandleOpacity(settings.getInt(IDLE_OPACITY, DEFAULT_OPACITY.idle()),
                settings.getInt(ACTIVE_OPACITY, DEFAULT_OPACITY.active()));
    }

    public static void setHandleOpacity(Context context, int idle, int active) {
        HandleOpacity opacity = new HandleOpacity(idle, active);
        preferences(context).edit().putInt(IDLE_OPACITY, opacity.idle())
                .putInt(ACTIVE_OPACITY, opacity.active()).apply();
        context.getContentResolver().notifyChange(NavbarProvider.URI, null);
    }

    private static void setDimension(Context context, String key, int value) {
        preferences(context).edit().putInt(key, value).apply();
        context.getContentResolver().notifyChange(NavbarProvider.URI, null);
    }

    public static void setIdleOpacity(Context context, int value) {
        HandleOpacity current = handleOpacity(preferences(context));
        setDimension(context, IDLE_OPACITY, Math.max(0, Math.min(current.active(), value)));
    }

    public static void setActiveOpacity(Context context, int value) {
        HandleOpacity current = handleOpacity(preferences(context));
        setDimension(context, ACTIVE_OPACITY, Math.max(current.idle(), Math.min(100, value)));
    }

    private static void set(Context context, String key, boolean enabled) {
        preferences(context).edit().putBoolean(key, enabled).apply();
        context.getContentResolver().notifyChange(NavbarProvider.URI, null);
    }
}
