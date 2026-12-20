package dev.local.sunwindowdemo;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.ResultReceiver;
import dev.local.sunwindowdemo.contracts.WindowLauncher;
import dev.local.sunwindowdemo.foundation.Operation;
import dev.local.sunwindowdemo.window.runtime.WindowCommands;

/** Protocol 16. A native target is bound locally, never serialized into a business contract. */
final class SystemUiLaunchers {
    private SystemUiLaunchers() {}

    static WindowLauncher apps(Context context) {
        return (pkg, completion) -> {
            if (!Wire.allowedPackage(pkg)) {
                completion.accept(new WindowLauncher.Result(WindowLauncher.Status.REJECTED, -1));
                return Operation.NONE;
            }
            Wire.openApp(context, pkg, false);
            completion.accept(new WindowLauncher.Result(WindowLauncher.Status.SUBMITTED, -1));
            return Operation.NONE;
        };
    }

    static WindowLauncher suggestion(Context context, Handler main, Intent target) {
        return (pkg, completion) -> {
            SystemUiHost host = SystemUiHost.live;
            if (host == null || !host.suggestionWindowReady()) {
                completion.accept(new WindowLauncher.Result(WindowLauncher.Status.UNAVAILABLE, -1));
                return Operation.NONE;
            }
            return WindowCommands.observe(
                    reply -> Wire.openIntent(context, pkg, target, receiver(main, reply)),
                    timeout(main), completion);
        };
    }

    static WindowLauncher notification(Context context, Handler main, PendingIntent target, Intent fill) {
        return (pkg, completion) -> WindowCommands.observe(reply -> {
            ResultReceiver result = receiver(main, reply);
            Intent request;
            try { request = Wire.notificationRequest(context, pkg, target, fill, result); }
            catch (RuntimeException unavailable) { result.send(0, null); return; }
            try { Wire.sendPrepared(context, request); }
            catch (RuntimeException | LinkageError uncertain) {
                // Binder may have accepted the broadcast. Leave the receipt live until reply or timeout.
                android.util.Log.w("NativeComplements", "NOTIFICATION_WINDOW_TRANSPORT_UNCERTAIN");
            }
        }, timeout(main), completion);
    }

    private static WindowCommands.Timeout timeout(Handler main) {
        return (delay, task) -> {
            if (!main.postDelayed(task, delay)) throw new IllegalStateException("SystemUI stopped");
            return () -> main.removeCallbacks(task);
        };
    }

    static ResultReceiver receiver(Handler main, WindowCommands.Reply reply) {
        return new ResultReceiver(main) {
            @Override protected void onReceiveResult(int result, Bundle data) {
                // Protocol 16: the conflict responder rejects with (0, null). An unknown verdict
                // must time out without resending a PendingIntent whose dispatch is uncertain.
                if (result != 0 && result != 1) return;
                boolean superseded, dispatched;
                int task;
                try {
                    if (data != null && result == 0 &&
                            (!(data.get("dispatched") instanceof Boolean) || !(data.get("superseded") instanceof Boolean)))
                        return;
                    superseded = data != null && data.getBoolean("superseded");
                    dispatched = data != null && data.getBoolean("dispatched");
                    task = data == null ? -1 : data.getInt("taskId", -1);
                } catch (RuntimeException invalid) { return; }
                reply.complete(result == 1, superseded, dispatched, task);
            }
        };
    }
}
