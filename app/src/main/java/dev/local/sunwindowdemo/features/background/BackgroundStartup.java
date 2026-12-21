package dev.local.sunwindowdemo.features.background;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.os.Build;
import android.os.Bundle;
import android.os.IBinder;
import android.os.RemoteException;
import dev.local.sunwindowdemo.core.HostSnapshot;
import java.util.Map;

/** Owns the Android-side configuration and journal. Native callbacks use the in-memory control. */
final class BackgroundStartup {
    final StartupControl control;
    private final BackgroundHost host;
    private Context context;
    private StartupStops journal;
    private final Object selectionLock = new Object();
    private long nativeSelection;
    private boolean providerReachable;
    private StartupControl.ArbitrationReport reported;
    private String lastStatus;
    private final Object arbitrationLock = new Object();
    private long publication;
    private IBinder thanoxBinder;
    private IBinder.DeathRecipient thanoxDeath;
    private boolean thanoxExited;
    private final Runnable persist = this::persistStops;
    private boolean stopsDirty;

    BackgroundStartup(BackgroundHost host, StartupControl control) {
        this.host = host;
        this.control = control;
    }

    void thanoxChanged(boolean activation) {
        invalidateThanox(activation);
        host.worker.post(this::checkThanox);
    }

    private void invalidateThanox(boolean activation) {
        boolean changed;
        synchronized (arbitrationLock) {
            publication++;
            changed = control.serviceRegistryChanged(activation);
        }
        if (changed) host.startupProtectionChanged();
    }

    void connect(Context system, boolean observingStops) {
        context = system;
        if (Build.VERSION.SDK_INT == 37) try {
            var store = new StartupStops(HostSnapshot.directory(system));
            control.restoreStops(store.read(), observingStops);
            journal = store;
        } catch (Exception error) { host.unavailable("STARTUP_STOP_STATE", error); }
    }

    void configure(StartupControl.Settings settings, Map<Integer, StartupControl.Identity> identities, boolean live) {
        control.configure(settings, identities, live);
        host.startupProtectionChanged();
    }

    void readInputMethod(Map<Integer, StartupControl.Identity> identities) {
        long before;
        synchronized (selectionLock) { before = nativeSelection; }
        try {
            var selected = StartupInputMethod.selectedIdentity(context, identities);
            synchronized (selectionLock) {
                if (before == nativeSelection) inputMethodChanged(selected);
            }
        }
        catch (RuntimeException failure) { host.unavailable("STARTUP_INPUT_METHOD_READ", failure); }
    }

    void nativeInputMethod(ApplicationInfo info) {
        var app = target(info);
        synchronized (selectionLock) {
            nativeSelection++;
            inputMethodChanged(app);
        }
    }

    private void inputMethodChanged(StartupControl.Identity selected) {
        if (control.selectInputMethod(selected)) {
            host.startupProtectionChanged();
            host.worker.post(this::publishStatus);
        }
    }

    void providerChanged() {
        providerReachable = false;
        reported = null;
    }

    void thanoxPackageChanged() {
        thanoxExited = false;
        invalidateThanox(true);
        checkThanox();
    }

    void configurationLoaded(boolean live) {
        providerReachable = live;
        if (control.configurationLoaded(live)) host.startupProtectionChanged();
        if (stopsDirty) schedulePersist();
        publishStatus();
    }

    StartupControl.Identity target(ApplicationInfo app) {
        return BackgroundStore.eligible(app) ? control.identity(app.uid, app.packageName) : null;
    }

    void stop(StartupControl.Stop stop) {
        if (control.recordStop(stop)) {
            schedulePersist();
            host.startupProtectionChanged(stop.app().uid());
        }
    }

    void opened(int uid, String pkg) {
        // Finishing a task can expose another activity during the same native removal.
        if (StartupLifecycleAccess.removingFromRecents()) return;
        var app = control.identity(uid, pkg);
        if (app != null) control.visible(app);
    }

    void resume(StartupControl.Stop stop) {
        if (control.resume(stop)) {
            schedulePersist();
            host.startupProtectionChanged(stop.app().uid());
        }
    }

    private void schedulePersist() {
        // recordStop can run on an AM thread; the worker owns the file and retries on real events.
        host.worker.post(() -> {
            stopsDirty = true;
            if (!host.worker.hasCallbacks(persist)) host.worker.post(persist);
        });
    }

    private void persistStops() {
        if (journal != null) try {
            journal.write(control.stops());
            stopsDirty = false;
        }
        catch (Exception error) {
            host.unavailable("STARTUP_STOP_SAVE", error);
        }
    }

    private void watchThanox(IBinder binder) throws RemoteException {
        if (binder == thanoxBinder) return;
        if (thanoxBinder != null) {
            try { thanoxBinder.unlinkToDeath(thanoxDeath, 0); }
            catch (java.util.NoSuchElementException ignored) { /* Already dead. */ }
            thanoxBinder = null;
        }
        if (binder != null) {
            IBinder.DeathRecipient death = () -> host.worker.post(() -> {
                if (thanoxBinder == binder) thanoxChanged(false);
            });
            binder.linkToDeath(death, 0);
            thanoxDeath = death;
            thanoxBinder = binder;
        }
    }

    void checkThanox() {
        if (context == null) return;
        long observed;
        synchronized (arbitrationLock) { observed = publication; }
        StartupControl.Arbitration probe;
        boolean exited = thanoxExited;
        try {
            var state = ThanoxAccess.state(context);
            if (state.binder() != null) exited = false;
            else if (thanoxBinder != null && control.arbitrationEvidence() == StartupControl.Arbitration.THANOX) exited = true;
            watchThanox(state.binder());
            probe = StartupControl.thanoxEvidence(state.installed(), state.binder() != null, exited);
        } catch (ReflectiveOperationException | RemoteException | RuntimeException | LinkageError unavailable) {
            probe = control.arbitration() == StartupControl.Arbitration.THANOX
                    ? StartupControl.Arbitration.THANOX : StartupControl.Arbitration.UNKNOWN;
        }
        boolean changed;
        synchronized (arbitrationLock) {
            if (observed != publication) return;
            thanoxExited = exited;
            changed = control.arbitration(probe);
        }
        if (changed) host.startupProtectionChanged();
        publishStatus();
    }

    private void publishStatus() {
        if (context == null) return;
        var report = control.arbitrationReport();
        String status = "status=" + report.status() + " config_live=" + providerReachable
                + " stops_known=" + control.stopStateKnown();
        if (!status.equals(lastStatus)) {
            lastStatus = status;
            host.launchEvent("STARTUP_STATE " + status);
        }
        if (!providerReachable) return;
        if (!report.equals(reported)) try {
            Bundle extras = new Bundle();
            extras.putBoolean(BackgroundStore.RESET_AUTOSTART, report.reset());
            extras.putString(BackgroundStore.STARTUP_INPUT_METHOD, report.inputMethod());
            Bundle ack = context.getContentResolver().call(BackgroundStore.URI, BackgroundStore.REPORT_STARTUP_STATUS,
                    report.status().name(), extras);
            if (ack != null && ack.getBoolean("saved")) {
                reported = report;
                if (control.arbitrationSaved(report)) host.requestReload();
            } else {
                reported = null;
            }
        } catch (RuntimeException ignored) { reported = null; /* Provider may not be available before boot. */ }
    }
}
