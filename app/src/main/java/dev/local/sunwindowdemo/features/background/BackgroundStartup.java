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
    private boolean resetPending;
    private boolean waitingForLiveConfig;
    private boolean releaseConfirmed;
    private final Object selectionLock = new Object();
    private long nativeSelection;
    private boolean providerReachable;
    private StartupControl.Arbitration evidence = StartupControl.Arbitration.UNKNOWN;
    private record Report(StartupControl.Arbitration status, String inputMethod) {}
    private Report reported;
    private String lastStatus;
    private final Object arbitrationLock = new Object();
    private long publication;
    private long verifiedPublication;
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
        synchronized (arbitrationLock) {
            publication++;
            // Yield immediately. The worker still verifies installation before clearing preferences.
            if (activation && control.arbitration() == StartupControl.Arbitration.AVAILABLE) {
                control.arbitration(StartupControl.Arbitration.UNKNOWN);
            }
        }
        if (activation) host.startupProtectionChanged();
        host.worker.post(this::checkThanox);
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
            String selected = StartupInputMethod.selectedPackage(context, identities);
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
            inputMethodChanged(app == null ? null : app.pkg());
        }
    }

    private void inputMethodChanged(String selected) {
        if (control.selectInputMethod(selected)) {
            host.startupProtectionChanged();
            host.worker.post(this::publishStatus);
        }
    }

    void providerChanged() {
        providerReachable = false;
        reported = null;
    }

    void configurationLoaded(boolean live) {
        providerReachable = live;
        synchronized (arbitrationLock) {
            if (live && releaseConfirmed && verifiedPublication == publication
                    && evidence == StartupControl.Arbitration.AVAILABLE) {
                waitingForLiveConfig = false;
                releaseConfirmed = false;
                control.arbitration(evidence);
                host.startupProtectionChanged();
            }
        }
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
        StartupControl.Arbitration before;
        long observed;
        synchronized (arbitrationLock) { observed = publication; }
        StartupControl.Arbitration probe;
        try {
            var state = ThanoxAccess.state(context);
            if (state.binder() != null) thanoxExited = false;
            else if (thanoxBinder != null && evidence == StartupControl.Arbitration.THANOX
                    && !thanoxBinder.isBinderAlive()) thanoxExited = true;
            watchThanox(state.binder());
            // After a verified live registration, disappearance of its Binder and absence of
            // another live registration is stronger evidence than installation alone.
            probe = thanoxExited ? StartupControl.Arbitration.AVAILABLE : state.state();
        } catch (ReflectiveOperationException | RemoteException | RuntimeException | LinkageError unavailable) {
            probe = control.arbitration() == StartupControl.Arbitration.THANOX
                    ? StartupControl.Arbitration.THANOX : StartupControl.Arbitration.UNKNOWN;
        }
        synchronized (arbitrationLock) {
            if (observed != publication) return;
            verifiedPublication = observed;
            before = control.arbitration();
            evidence = probe;
            if (probe == StartupControl.Arbitration.THANOX) {
                resetPending |= before != StartupControl.Arbitration.THANOX;
                waitingForLiveConfig = true;
                releaseConfirmed = false;
            }
            control.arbitration(probe != StartupControl.Arbitration.THANOX && waitingForLiveConfig
                    ? StartupControl.Arbitration.UNKNOWN : probe);
        }
        if (before != control.arbitration()) host.startupProtectionChanged();
        publishStatus();
    }

    private void publishStatus() {
        if (context == null) return;
        var visible = evidence == StartupControl.Arbitration.THANOX ? evidence
                : host.startupLive() ? StartupControl.Arbitration.AVAILABLE : StartupControl.Arbitration.UNKNOWN;
        String status = "status=" + visible + " config_live=" + providerReachable
                + " stops_known=" + control.stopStateKnown();
        if (!status.equals(lastStatus)) {
            lastStatus = status;
            host.launchEvent("STARTUP_STATE " + status);
        }
        if (!providerReachable) return;
        var report = new Report(visible, visible == StartupControl.Arbitration.AVAILABLE ? control.inputMethod() : null);
        if (!report.equals(reported) || resetPending) try {
            Bundle extras = new Bundle();
            extras.putBoolean(BackgroundStore.RESET_AUTOSTART, resetPending);
            extras.putString(BackgroundStore.STARTUP_INPUT_METHOD, report.inputMethod());
            Bundle ack = context.getContentResolver().call(BackgroundStore.URI, BackgroundStore.REPORT_STARTUP_STATUS,
                    visible.name(), extras);
            if (ack != null) {
                resetPending = !ack.getBoolean("saved");
                reported = report;
            } else {
                reported = null;
            }
        } catch (RuntimeException ignored) { reported = null; /* Provider may not be available before boot. */ }
        if (reported != null && waitingForLiveConfig && !releaseConfirmed && !resetPending
                && evidence == StartupControl.Arbitration.AVAILABLE) {
            releaseConfirmed = true;
            host.requestReload();
        }
    }
}
