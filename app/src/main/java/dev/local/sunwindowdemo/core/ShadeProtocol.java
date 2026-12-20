package dev.local.sunwindowdemo.core;

import android.net.Uri;

/** Routes shared by the appearance provider and its host-side readers. No storage access. */
public final class ShadeProtocol {
    private ShadeProtocol() {}
    public static final String AUTHORITY = "dev.nativecomplements.module.shade";
    public static final String CHANGED = "dev.nativecomplements.module.SHADE_CHANGED";
    public static final String SYSTEM_UI = "com.android.systemui";
    public static final Uri SETTINGS = Uri.parse("content://" + AUTHORITY);
    public static final Uri CALL_REFRESH_URI = Uri.withAppendedPath(SETTINGS, "floating-call-refresh");
    public static final String CALL_REFRESH_READ = "floatingCallRefresh";
    public static final Uri BLUETOOTH_URI = Uri.withAppendedPath(SETTINGS, "bluetooth");
    public static final String BLUETOOTH_CENTER = "bluetooth_center";
    public static final String BLUETOOTH_POPUP = "bluetooth_headset_popup";
    public static final Uri APP_VOLUME = Uri.withAppendedPath(SETTINGS, "app_volume");
}
