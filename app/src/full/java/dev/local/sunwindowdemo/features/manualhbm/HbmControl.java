package dev.local.sunwindowdemo.features.manualhbm;

import android.app.BroadcastOptions;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import java.util.function.Consumer;

final class HbmControl {
    static final String ACTION = "dev.nativecomplements.module.action.HBM";
    static final String PERMISSION = "dev.nativecomplements.module.permission.HBM_CONTROL";
    static final String TOGGLE = "toggle";
    static final String STOP = "stop";
    static final int UNAVAILABLE = 0;
    static final int OFF = 1;
    static final int ON = 2;
    static final int AUTO = 3;
    static final int PROTECTED = 4;
    static final String LISTED = "listed";
    record Status(int state, Boolean listed) {}

    private HbmControl() {}

    static void request(Context context, Handler handler, boolean toggle, Consumer<Status> result) {
        send(context, new Intent(ACTION).putExtra(TOGGLE, toggle), handler, new BroadcastReceiver() {
            @Override public void onReceive(Context ignored, Intent response) {
                var extras = getResultExtras(false);
                result.accept(new Status(getResultCode(), extras != null && extras.containsKey(LISTED)
                        ? extras.getBoolean(LISTED) : null));
            }
        });
    }

    static void stop(Context context) {
        send(context, new Intent(ACTION).putExtra(STOP, true), null, null);
    }

    private static void send(Context context, Intent request, Handler handler, BroadcastReceiver reply) {
        context.sendOrderedBroadcast(request.setPackage("android"), null,
                BroadcastOptions.makeBasic().setShareIdentityEnabled(true).toBundle(),
                reply, handler, UNAVAILABLE, null, null);
    }

    static boolean listed(String tiles, ComponentName target) {
        if (tiles == null) return false;
        for (String value : tiles.trim().split(",")) {
            if (value.startsWith("custom(") && value.endsWith(")")
                    && target.equals(ComponentName.unflattenFromString(value.substring(7, value.length() - 1)))) return true;
        }
        return false;
    }
}
