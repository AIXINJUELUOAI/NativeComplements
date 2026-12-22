package dev.local.sunwindowdemo;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Handler;
import java.util.ArrayList;
import java.util.List;

/** All receivers for one WMS attachment. Gate delivery until the worker is initialized. */
final class WindowReceivers implements AutoCloseable {
    @FunctionalInterface interface Input { void accept(int senderUid, Intent intent); }
    private final Context context;
    private final Handler worker;
    private final List<BroadcastReceiver> registered = new ArrayList<>(4);
    private volatile boolean active;
    private boolean closed;

    WindowReceivers(Context context, Handler worker) {
        this.context = context;
        this.worker = worker;
    }

    void listen(IntentFilter filter, int flags, Input input) {
        if (active || closed) throw new IllegalStateException("Window receiver registration finished");
        BroadcastReceiver receiver = new BroadcastReceiver() {
            @Override public void onReceive(Context ignored, Intent event) {
                if (active && event != null && filter.hasAction(event.getAction())) input.accept(getSentFromUid(), event);
            }
        };
        try {
            context.registerReceiver(receiver, filter, null, worker, flags);
            registered.add(receiver);
        } catch (RuntimeException | LinkageError failure) {
            close();
            throw failure;
        }
    }

    void activate() {
        if (closed) throw new IllegalStateException("Window receiver group closed");
        active = true;
    }

    @Override public void close() {
        active = false;
        closed = true;
        for (int i = registered.size() - 1; i >= 0; --i) {
            try { context.unregisterReceiver(registered.get(i)); }
            catch (RuntimeException | LinkageError ignored) {}
        }
        registered.clear();
    }
}
