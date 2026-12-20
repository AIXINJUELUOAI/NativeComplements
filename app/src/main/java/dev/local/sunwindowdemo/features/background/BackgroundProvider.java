package dev.local.sunwindowdemo.features.background;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Binder;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import java.util.ArrayList;
import java.util.Objects;

public final class BackgroundProvider extends ContentProvider {
    private StartupControl.Arbitration startupStatus = StartupControl.Arbitration.UNKNOWN;
    private final Binder session = new Binder();
    private String inputMethod;
    @Override public boolean onCreate() {
        // A newly published provider is a reconnect event. Defer until after onCreate returns.
        new Handler(Looper.getMainLooper()).post(() ->
                requireContext().getContentResolver().notifyChange(BackgroundStore.URI, null));
        return true;
    }

    @Override public Bundle call(String method, String arg, Bundle extras) {
        Context context = requireContext();
        int uid = Binder.getCallingUid();
        if (BackgroundStore.STARTUP_STATUS.equals(method)) {
            if (uid != context.getApplicationInfo().uid || arg != null || extras != null)
                throw new SecurityException("startup status reader");
            return startupView(context);
        }
        if (BackgroundStore.REPORT_STARTUP_STATUS.equals(method)) {
            if (uid != Process.SYSTEM_UID) throw new SecurityException("startup status reporter");
            return reportStartup(context, StartupControl.Arbitration.valueOf(arg),
                    extras != null && extras.getBoolean(BackgroundStore.RESET_AUTOSTART),
                    extras == null ? null : extras.getString(BackgroundStore.STARTUP_INPUT_METHOD));
        }
        if (BackgroundStore.SET_AUTOSTART.equals(method)) {
            if (uid != context.getApplicationInfo().uid || extras == null || !extras.containsKey("enabled"))
                throw new SecurityException("startup switch writer");
            return setStartup(context, arg, extras.getBoolean("enabled"));
        }
        if ("process".equals(method)) {
            if (uid != Process.SYSTEM_UID) throw new SecurityException("background process reporter");
            if (extras != null) BackgroundStore.recordProcess(context, arg, extras.getString("name"));
            return Bundle.EMPTY;
        }
        if (BackgroundLaunchLog.REPORT.equals(method)) {
            if (uid != Process.SYSTEM_UID) throw new SecurityException("background launch reporter");
            if (extras != null) throw new IllegalArgumentException("launch extras");
            Bundle ack = new Bundle();
            ack.putBoolean("saved", BackgroundLaunchLog.append(context, arg));
            return ack;
        }
        if (BackgroundLaunchLog.READ.equals(method)) {
            if (uid != context.getApplicationInfo().uid) throw new SecurityException("background launch reader");
            if (arg != null || extras != null) throw new IllegalArgumentException("launch read arguments");
            Bundle snapshot = new Bundle();
            snapshot.putString(BackgroundLaunchLog.EVENTS, BackgroundLaunchLog.snapshot(context));
            return snapshot;
        }
        if (uid != Process.SYSTEM_UID && uid != context.getApplicationInfo().uid) {
            throw new SecurityException("background settings reader");
        }
        if (!"read".equals(method)) throw new IllegalArgumentException("method");
        Bundle configuration = BackgroundStore.hostConfig(context);
        configuration.putBinder(BackgroundStore.PROVIDER_SESSION, session);
        return configuration;
    }

    private Bundle startupView(Context context) {
        synchronized (BackgroundStore.class) {
            boolean active = BackgroundStore.thanoxActive(context);
            Bundle result = new Bundle();
            result.putString("status", active ? StartupControl.Arbitration.THANOX.name() : startupStatus.name());
            if (!active) {
                result.putStringArrayList("allowed", new ArrayList<>(BackgroundStore.startupSettings(context).allowed()));
                result.putString(BackgroundStore.STARTUP_INPUT_METHOD, inputMethod);
            }
            return result;
        }
    }

    private Bundle reportStartup(Context context, StartupControl.Arbitration next, boolean reset, String selectedInputMethod) {
        synchronized (BackgroundStore.class) {
            boolean active = next == StartupControl.Arbitration.THANOX;
            String effectiveInputMethod = next == StartupControl.Arbitration.AVAILABLE ? selectedInputMethod : null;
            boolean changed = active != BackgroundStore.thanoxActive(context) || (!active && startupStatus != next)
                    || !Objects.equals(inputMethod, effectiveInputMethod);
            boolean saved = BackgroundStore.saveThanox(context, active, reset);
            startupStatus = active ? StartupControl.Arbitration.UNKNOWN : next;
            inputMethod = effectiveInputMethod;
            if (changed) context.getContentResolver().notifyChange(BackgroundStore.STARTUP_STATUS_URI, null);
            Bundle result = new Bundle();
            result.putBoolean("saved", saved);
            return result;
        }
    }

    private Bundle setStartup(Context context, String pkg, boolean enabled) {
        synchronized (BackgroundStore.class) {
            if (!BackgroundStore.startupWriteBlocked(context) && BackgroundStore.startupEligible(context, pkg)) {
                BackgroundStore.autostart(context, pkg, enabled);
            }
            return Bundle.EMPTY;
        }
    }

    @Override public Cursor query(Uri uri, String[] p, String s, String[] a, String o) { throw new UnsupportedOperationException(); }
    @Override public String getType(Uri uri) { return null; }
    @Override public Uri insert(Uri uri, ContentValues values) { throw new UnsupportedOperationException(); }
    @Override public int delete(Uri uri, String s, String[] a) { throw new UnsupportedOperationException(); }
    @Override public int update(Uri uri, ContentValues values, String s, String[] a) { throw new UnsupportedOperationException(); }
}
