package dev.local.sunwindowdemo.features.shade;

import android.app.BroadcastOptions;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.os.Handler;
import android.util.Log;
import dev.local.sunwindowdemo.core.ModuleIdentity;
import java.util.function.BooleanSupplier;
import java.util.function.IntConsumer;
import java.util.function.IntSupplier;

/** Read-only qualification for the settings shown on ShadeScreen. */
public final class ShadeHostStatus {
    private static final String SYSTEM_UI = ShadeStore.SYSTEM_UI;
    private static final String MODULE = ModuleIdentity.CURRENT.packageName();
    private static final String UI_STATUS = ModuleIdentity.CURRENT.action("SHADE_STATUS");
    private static final String DISPLAY_STATUS = ModuleIdentity.CURRENT.action("OUTDOOR_STATUS");

    static final int MIXER = 1;
    static final int SIGNAL = 1 << 1;
    static final int GRID = 1 << 2;
    static final int ROUND = 1 << 3;
    static final int LABELS = 1 << 4;
    static final int SLIDERS = 1 << 5;
    static final int COMPACT_BRIGHTNESS = 1 << 6;
    static final int ADAPTIVE_BRIGHTNESS = 1 << 7;
    static final int FINGERPRINT = 1 << 8;
    static final int FINGERPRINT_SIZE = 1 << 9;

    static final int FIXED_REFRESH = 1;
    static final int AMBIENT_LIGHT = 1 << 1;

    private ShadeHostStatus() {}

    public static void connect(Context context, BooleanSupplier mixer) {
        register(context, new Handler(context.getMainLooper()), UI_STATUS, () -> {
            int result = NativeQsGridHost.support() | NativeQsSliders.support();
            if (mixer.getAsBoolean()) result |= MIXER;
            if (WifiSignalVisibility.supports(context)) result |= SIGNAL;
            return result | LockscreenFingerprintLayers.support(context);
        });
    }

    static BroadcastReceiver observeDisplay(Context context, Handler handler, IntSupplier support) {
        return register(context, handler, DISPLAY_STATUS, support);
    }

    private static BroadcastReceiver register(Context context, Handler handler, String action, IntSupplier support) {
        var receiver = new BroadcastReceiver() {
            @Override public void onReceive(Context ignored, Intent request) {
                if (!isOrderedBroadcast() || !action.equals(request.getAction())) return;
                try {
                    int module = context.getPackageManager().getPackageUid(MODULE, 0);
                    if (getSentFromUid() == module) setResultCode(support.getAsInt());
                } catch (PackageManager.NameNotFoundException | RuntimeException unavailable) {
                    Log.i("NcShade", "Host qualification unavailable");
                }
            }
        };
        context.registerReceiver(receiver, new IntentFilter(action), ModuleIdentity.CURRENT.controlPermission(),
                handler, Context.RECEIVER_EXPORTED);
        return receiver;
    }

    static void read(Context context, boolean display, IntConsumer result) {
        var request = new Intent(display ? DISPLAY_STATUS : UI_STATUS).setPackage(display ? "android" : SYSTEM_UI);
        try {
            var host = context.getPackageManager().getApplicationInfo(request.getPackage(), 0);
            if ((host.flags & (ApplicationInfo.FLAG_SYSTEM | ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) == 0) {
                result.accept(0);
                return;
            }
            context.sendOrderedBroadcast(request, null, BroadcastOptions.makeBasic().setShareIdentityEnabled(true).toBundle(),
                    new BroadcastReceiver() {
                        @Override public void onReceive(Context ignored, Intent response) {
                            result.accept(getResultCode());
                        }
                    }, new Handler(context.getMainLooper()), 0, null, null);
        } catch (PackageManager.NameNotFoundException | RuntimeException unavailable) {
            result.accept(0);
        }
    }
}
