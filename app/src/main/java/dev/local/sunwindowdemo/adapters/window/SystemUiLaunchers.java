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
import java.util.function.Consumer;
import java.util.function.Function;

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
            return openPrepared(context, main, reply -> Wire.intentRequest(context, pkg, target, reply), completion);
        };
    }

    static WindowLauncher notification(Context context, Handler main, PendingIntent target, Intent fill) {
        return (pkg, completion) -> openPrepared(context, main,
                reply -> Wire.notificationRequest(context, pkg, target, fill, reply), completion);
    }

    private static Operation openPrepared(Context context, Handler main, Function<ResultReceiver, Intent> prepare,
            Consumer<WindowLauncher.Result> completion) {
        return WindowCommands.observe(reply -> {
            Intent request;
            try { request = prepare.apply(receiver(main, reply)); }
            catch (RuntimeException | LinkageError unavailable) {
                reply.complete(false, false, false, -1);
                return;
            }
            try { Wire.sendPrepared(context, request); }
            catch (RuntimeException | LinkageError uncertain) {
                // Binder may have accepted the broadcast. Leave the receipt live until reply or timeout.
                android.util.Log.w("NativeComplements", "WINDOW_TRANSPORT_UNCERTAIN");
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
                if (data == null) {
                    if (result == 0) reply.complete(false, false, false, -1);
                    return;
                }
                boolean dispatched, superseded;
                int task;
                try {
                    if (!(data.get("dispatched") instanceof Boolean sent)
                            || !(data.get("superseded") instanceof Boolean stale)
                            || !(data.get("taskId") instanceof Integer id)) return;
                    dispatched = sent;
                    superseded = stale;
                    task = id;
                } catch (RuntimeException invalid) { return; }
                reply.complete(result == 1, superseded, dispatched, task);
            }
        };
    }
}
