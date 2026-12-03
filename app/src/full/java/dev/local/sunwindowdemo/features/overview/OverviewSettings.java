package dev.local.sunwindowdemo.features.overview;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Binder;
import android.os.Bundle;
import dev.local.sunwindowdemo.core.LauncherTargets;

/** Overview taskbar, overview button fade and dock search choices for the verified Pixel Launcher. */
public final class OverviewSettings extends ContentProvider {
    public enum SearchMode { DEFAULT, ABOVE, HIDDEN }

    private static final Uri URI = Uri.parse("content://dev.nativecomplements.module.overview");
    private static final String READ = "read";
    private static final String TASKBAR = "taskbar";
    private static final String ACTIONS_FADE = "actions_fade";
    private static final String DOCK_SEARCH = "dock_search";

    private static android.content.SharedPreferences preferences(Context context) {
        return context.createDeviceProtectedStorageContext().getSharedPreferences("overview", Context.MODE_PRIVATE);
    }

    public static boolean taskbarEnabled(Context context) { return preferences(context).getBoolean(TASKBAR, false); }

    public static void setTaskbarEnabled(Context context, boolean enabled) {
        preferences(context).edit().putBoolean(TASKBAR, enabled).apply();
    }

    public static boolean actionsFadeEnabled(Context context) {
        return preferences(context).getBoolean(ACTIONS_FADE, false);
    }

    public static void setActionsFadeEnabled(Context context, boolean enabled) {
        preferences(context).edit().putBoolean(ACTIONS_FADE, enabled).apply();
    }

    public static SearchMode dockSearchMode(Context context) {
        return decode(preferences(context).getString(DOCK_SEARCH, null));
    }

    public static void setDockSearchMode(Context context, SearchMode mode) {
        preferences(context).edit().putString(DOCK_SEARCH, mode.name()).apply();
    }

    private static SearchMode decode(String value) {
        for (SearchMode mode : SearchMode.values()) if (mode.name().equals(value)) return mode;
        return SearchMode.DEFAULT;
    }

    private static Bundle read(Context launcher) {
        try {
            return launcher.getContentResolver().call(URI, READ, null, null);
        } catch (RuntimeException unavailable) {
            return null;
        }
    }

    static boolean taskbar(Context launcher) {
        var answer = read(launcher);
        return answer != null && answer.getBoolean(TASKBAR);
    }

    static boolean actionsFade(Context launcher) {
        var answer = read(launcher);
        return answer != null && answer.getBoolean(ACTIONS_FADE);
    }

    static SearchMode dockSearch(Context launcher) {
        var answer = read(launcher);
        return answer == null ? SearchMode.DEFAULT : decode(answer.getString(DOCK_SEARCH));
    }

    @Override public boolean onCreate() { return true; }

    @Override public Bundle call(String method, String argument, Bundle extras) {
        if (!LauncherTargets.PIXEL.equals(getCallingPackage())
                || !LauncherTargets.isLauncherUid(getContext(), Binder.getCallingUid())) {
            throw new SecurityException("Verified Pixel Launcher only");
        }
        if (!READ.equals(method)) throw new UnsupportedOperationException(method);
        var result = new Bundle();
        result.putBoolean(TASKBAR, taskbarEnabled(getContext()));
        result.putBoolean(ACTIONS_FADE, actionsFadeEnabled(getContext()));
        result.putString(DOCK_SEARCH, dockSearchMode(getContext()).name());
        return result;
    }

    @Override public Cursor query(Uri uri, String[] p, String s, String[] a, String o) { throw new UnsupportedOperationException(); }
    @Override public String getType(Uri uri) { return null; }
    @Override public Uri insert(Uri uri, ContentValues values) { throw new UnsupportedOperationException(); }
    @Override public int delete(Uri uri, String s, String[] a) { throw new UnsupportedOperationException(); }
    @Override public int update(Uri uri, ContentValues v, String s, String[] a) { throw new UnsupportedOperationException(); }
}
