package dev.local.sunwindowdemo.core;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import dev.local.sunwindowdemo.BuildConfig;
import java.util.ArrayList;
import java.util.List;

/** Manager-side projection shared by appearance settings and the icon provider. */
public final class IconAppearance {
    private IconAppearance() {}

    public static final String REFRESH = ModuleIdentity.CURRENT.action("ICON_LAYERS_REFRESH");
    public static final String SHADE_PREFS = "landscape_shade";
    public static final String ICON_PREFS = "icon_layers";
    public static final String COVER_MONET = "cover_monet";

    public static boolean coverMonet(Context context) {
        return context.createDeviceProtectedStorageContext().getSharedPreferences(SHADE_PREFS, 0)
                .getBoolean(COVER_MONET, false);
    }

    public static boolean systemThemed(Context context) {
        String home = LauncherTargets.home(context);
        if (home == null) return false;
        SharedPreferences prefs = context.createDeviceProtectedStorageContext().getSharedPreferences(ICON_PREFS, 0);
        return home.equals(prefs.getString("system_themed_home", "")) && prefs.getBoolean("system_themed", false);
    }

    public static void refresh(Context context, boolean all) {
        var hosts = new ArrayList<>(LauncherTargets.targets(context));
        hosts.addAll(List.of(ShadeProtocol.SYSTEM_UI, "com.android.settings", "android", BuildConfig.APPLICATION_ID));
        for (String host : hosts)
            context.sendBroadcast(new Intent(REFRESH).setPackage(host).putExtra("all", all)
                    .addFlags(Intent.FLAG_RECEIVER_FOREGROUND));
    }
}
