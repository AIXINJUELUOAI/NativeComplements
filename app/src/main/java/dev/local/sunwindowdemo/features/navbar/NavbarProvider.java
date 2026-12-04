package dev.local.sunwindowdemo.features.navbar;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.net.Uri;
import android.os.Binder;
import android.os.Bundle;

/** Read-only navigation settings for the manager, system IME policy and verified navigation owners. */
public final class NavbarProvider extends ContentProvider {
    public static final Uri URI = Uri.parse("content://" + NavbarStore.AUTHORITY);
    @Override public boolean onCreate() { return true; }

    @Override public Bundle call(String method, String arg, Bundle extras) {
        if (!"system".equals(method)) throw new IllegalArgumentException("system read only");
        int uid = Binder.getCallingUid();
        boolean allowed = uid == getContext().getApplicationInfo().uid || uid == android.os.Process.SYSTEM_UID;
        if (!allowed) {
            try {
                allowed = uid == getContext().getPackageManager().getApplicationInfo("com.android.systemui", 0).uid;
            } catch (android.content.pm.PackageManager.NameNotFoundException ignored) {}
            if (!allowed && !dev.local.sunwindowdemo.core.LauncherTargets.isLauncherUid(getContext(), uid))
                throw new SecurityException("immersive navbar reader");
        }
        return NavbarStore.systemSnapshot(getContext());
    }

    @Override public Cursor query(Uri u, String[] p, String s, String[] a, String o) { throw new UnsupportedOperationException(); }
    @Override public String getType(Uri u) { return null; }
    @Override public Uri insert(Uri u, ContentValues v) { throw new UnsupportedOperationException(); }
    @Override public int delete(Uri u, String s, String[] a) { throw new UnsupportedOperationException(); }
    @Override public int update(Uri u, ContentValues v, String s, String[] a) { throw new UnsupportedOperationException(); }
}
