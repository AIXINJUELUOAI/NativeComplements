package dev.local.sunwindowdemo.features.multiapp;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.LauncherApps;
import android.os.Handler;
import android.os.Looper;
import android.os.UserHandle;
import dev.local.sunwindowdemo.foundation.Operation;
import java.util.function.Consumer;

final class MultiAppWatch {
    private MultiAppWatch() {}

    static Operation connect(Context context, Runnable changed, Consumer<UserHandle> nativeChanged) {
        var receiver = MultiAppChannel.observe(context, changed);
        var profiles = new BroadcastReceiver() {
            @Override public void onReceive(Context context, Intent intent) {
                nativeChanged.accept(intent.getParcelableExtra(Intent.EXTRA_USER, UserHandle.class));
            }
        };
        var filter = new IntentFilter(Intent.ACTION_PROFILE_ADDED);
        filter.addAction(Intent.ACTION_PROFILE_REMOVED);
        filter.addAction(Intent.ACTION_PROFILE_AVAILABLE);
        filter.addAction(Intent.ACTION_PROFILE_UNAVAILABLE);
        filter.addAction(Intent.ACTION_PROFILE_ACCESSIBLE);
        filter.addAction(Intent.ACTION_PROFILE_INACCESSIBLE);
        filter.addAction(Intent.ACTION_USER_UNLOCKED);
        filter.addAction("android.intent.action.ACTION_PREFERRED_ACTIVITY_CHANGED");
        var launcher = context.getSystemService(LauncherApps.class);
        var callback = new LauncherApps.Callback() {
            @Override public void onPackageAdded(String pkg, UserHandle user) { nativeChanged.accept(user); }
            @Override public void onPackageRemoved(String pkg, UserHandle user) { nativeChanged.accept(user); }
            @Override public void onPackageChanged(String pkg, UserHandle user) { nativeChanged.accept(user); }
            @Override public void onPackagesAvailable(String[] pkgs, UserHandle user, boolean replacing) { nativeChanged.accept(user); }
            @Override public void onPackagesUnavailable(String[] pkgs, UserHandle user, boolean replacing) { nativeChanged.accept(user); }
        };
        boolean observing = false;
        try {
            context.registerReceiver(profiles, filter, Context.RECEIVER_NOT_EXPORTED);
            observing = true;
            if (launcher != null) launcher.registerCallback(callback, new Handler(Looper.getMainLooper()));
        } catch (RuntimeException failure) {
            if (observing) context.unregisterReceiver(profiles);
            context.unregisterReceiver(receiver);
            throw failure;
        }
        return () -> {
            try {
                if (launcher != null) launcher.unregisterCallback(callback);
            } finally {
                context.unregisterReceiver(profiles);
                context.unregisterReceiver(receiver);
            }
        };
    }
}
