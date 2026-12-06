package dev.local.sunwindowdemo.features.overviewactions;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.net.Uri;
import android.os.Binder;
import android.os.Bundle;
import dev.local.sunwindowdemo.core.LauncherTargets;

/** Read-only access to the fade preference for the verified Pixel Launcher. */
public final class OverviewActionsSettings extends ContentProvider {
    private static final Uri URI = Uri.parse("content://dev.nativecomplements.module.overview_actions");
    private static final String READ = "read";
    private static final String ACTIONS_FADE = "actions_fade";

    private static SharedPreferences preferences(Context context) {
        return context.createDeviceProtectedStorageContext().getSharedPreferences("overview", Context.MODE_PRIVATE);
    }

    public static boolean enabled(Context context) {
        return preferences(context).getBoolean(ACTIONS_FADE, false);
    }

    public static void setEnabled(Context context, boolean enabled) {
        preferences(context).edit().putBoolean(ACTIONS_FADE, enabled).apply();
    }

    static boolean enabledForLauncher(Context launcher) {
        try {
            Bundle result = launcher.getContentResolver().call(URI, READ, null, null);
            return result != null && result.getBoolean(ACTIONS_FADE);
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    @Override public boolean onCreate() { return true; }

    @Override public Bundle call(String method, String argument, Bundle extras) {
        if (!LauncherTargets.PIXEL.equals(getCallingPackage())
                || !LauncherTargets.isLauncherUid(getContext(), Binder.getCallingUid())) {
            throw new SecurityException("Verified Pixel Launcher only");
        }
        if (!READ.equals(method)) throw new UnsupportedOperationException(method);
        Bundle result = new Bundle();
        result.putBoolean(ACTIONS_FADE, enabled(getContext()));
        return result;
    }

    @Override public Cursor query(Uri uri, String[] projection, String selection, String[] args, String order) {
        throw new UnsupportedOperationException();
    }

    @Override public String getType(Uri uri) { return null; }

    @Override public Uri insert(Uri uri, ContentValues values) { throw new UnsupportedOperationException(); }

    @Override public int delete(Uri uri, String selection, String[] args) {
        throw new UnsupportedOperationException();
    }

    @Override public int update(Uri uri, ContentValues values, String selection, String[] args) {
        throw new UnsupportedOperationException();
    }
}
