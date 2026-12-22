package dev.local.sunwindowdemo.features.diagnostics;

import android.content.Context;
import android.net.Uri;
import android.os.Bundle;
import dev.local.sunwindowdemo.BuildConfig;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/** Safe hook API: no Binder, filesystem or raw exception inspection on the calling thread. */
public final class Diagnostics {
    public static final String APP = "app", SYSTEM = "system", SYSTEM_UI = "systemui", LAUNCHER = "launcher",
            PHONE = "phone";
    public static final Uri URI = Uri.parse("content://" + BuildConfig.APPLICATION_ID + ".diagnostics");
    private static volatile DiagnosticsEvents events;
    private static final java.util.concurrent.ScheduledExecutorService WORKER=Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t=new Thread(r,"module-diagnostics");t.setDaemon(true);return t;
    });
    private Diagnostics() {}
    /** App process only. No IPC, storage lock or diagnostic payload on a widget layout pass. */
    public static boolean localRecording(){return DiagnosticsStore.recording();}
    /** Call once when a scoped module process obtains a usable Context. */
    public static void initialize(Context context, String source) { event(context, source, "process_loaded"); }
    public static void event(Context context, String source, String event) { event(context, source, event, ""); }
    /** exception is a whitelisted simple name, NOT getMessage(), toString(), a stack or class path. */
    public static void event(Context context, String source, String event, String exception) {
        if (context == null || source == null || event == null || exception == null) return;
        var client = events;
        if (client == null) {
            if (!DiagnosticsBuffer.valid(source, event, exception)) return;
            client = connect(context, source);
        }
        client.event(source, event, exception);
    }
    private static synchronized DiagnosticsEvents connect(Context owner, String source) {
        if (events != null) return events;
        Context app = owner.getApplicationContext();
        Context context = app == null ? owner : app;
        events = new DiagnosticsEvents(source, (delay, task) -> WORKER.schedule(task, delay, TimeUnit.MILLISECONDS),
            new DiagnosticsEvents.Destination() {
                @Override public void observe(Runnable changed) {
                    context.getContentResolver().registerContentObserver(URI, true, new android.database.ContentObserver(null) {
                        @Override public void onChange(boolean self) { changed.run(); }
                    });
                }
                @Override public boolean recording() {
                    Bundle state = context.getContentResolver().call(URI, "state", null, null);
                    if (state == null) throw new IllegalStateException("diagnostics unavailable");
                    return state.getBoolean("recording");
                }
                @Override public void send(String batch) {
                    if (context.getContentResolver().call(URI, "events", batch, null) == null)
                        throw new IllegalStateException("diagnostics unavailable");
                }
            }
        );
        return events;
    }
}
