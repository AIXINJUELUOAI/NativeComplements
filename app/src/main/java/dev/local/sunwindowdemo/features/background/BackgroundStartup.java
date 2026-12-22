package dev.local.sunwindowdemo.features.background;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.database.ContentObserver;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.IBinder;
import android.os.RemoteException;
import dev.local.sunwindowdemo.core.HostSnapshot;
import dev.local.sunwindowdemo.core.LauncherTargets;
import dev.local.sunwindowdemo.core.ModuleIdentity;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Owns the Android-side configuration and journal. Native callbacks use the in-memory control. */
final class BackgroundStartup {
    final StartupControl control;
    private final BackgroundHost host;
    private Context context;
    private StartupStops journal;
    private StartupUserAccess platform;
    private volatile Map<Integer, StartupUserAccess.Entry> directory = Map.of();
    private volatile boolean directoryKnown;
    private volatile Set<Integer> homeUids = Set.of(), settingsUids = Set.of();
    private final Map<StartupControl.User, Map<Integer, StartupControl.Identity>> inventories = new HashMap<>();
    private final Map<StartupControl.User, Source> sources = new HashMap<>();
    private final Object selectionLock = new Object();
    private final Map<StartupControl.User, Long> nativeSelections = new HashMap<>();
    private final Object arbitrationLock = new Object();
    private long publication;
    private IBinder thanoxBinder;
    private IBinder.DeathRecipient thanoxDeath;
    private boolean thanoxExited;
    private final Runnable persist = this::persistStops;
    private boolean stopsDirty;

    private record Report(StartupControl.ArbitrationReport status, String userName, List<BackgroundStore.Profile> profiles) {}

    private final class Source {
        final StartupControl.User owner;
        final Context context;
        final ContentObserver observer;
        Bundle config;
        IBinder session;
        IBinder.DeathRecipient death;
        boolean reachable;
        Report reported;
        String lastStatus;

        Source(StartupUserAccess.Entry entry) {
            owner = entry.user();
            context = entry.context();
            observer = new ContentObserver(host.worker) {
                @Override public void onChange(boolean selfChange) { requestRead(Source.this); }
                @Override public void onChange(boolean selfChange, Uri uri) {
                    var entry = directory.get(owner.id());
                    if (StartupInputMethod.URI.equals(uri) && entry != null && entry.user().equals(owner)) {
                        readInputMethod(entry);
                    } else requestRead(Source.this);
                }
            };
            context.getContentResolver().registerContentObserver(BackgroundStore.URI, false, observer);
            try { context.getContentResolver().registerContentObserver(StartupInputMethod.URI, false, observer); }
            catch (RuntimeException failure) { host.unavailable("STARTUP_INPUT_METHOD_OBSERVER", failure); }
        }

        void disconnect() {
            if (session != null) {
                try { session.unlinkToDeath(death, 0); }
                catch (java.util.NoSuchElementException ignored) { /* Already dead. */ }
            }
            session = null;
            death = null;
            reachable = false;
            reported = null;
        }

        void close() {
            host.worker.removeCallbacksAndMessages(this);
            disconnect();
            config = null;
            try { context.getContentResolver().unregisterContentObserver(observer); }
            catch (RuntimeException failure) { host.unavailable("STARTUP_PROVIDER_OBSERVER_CLOSE", failure); }
        }
    }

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
        if (Build.VERSION.SDK_INT != 37) return;
        try {
            var store = new StartupStops(HostSnapshot.directory(system));
            control.restoreStops(store.read(), observingStops);
            journal = store;
        } catch (Exception error) { host.unavailable("STARTUP_STOP_STATE", error); }
        try {
            var access = new StartupUserAccess(system);
            var receiver = new BroadcastReceiver() {
                @Override public void onReceive(Context ignored, Intent intent) {
                    String action = intent.getAction();
                    if (action == null) return;
                    if (intent.getData() != null && "package".equals(intent.getData().getScheme())) {
                        packageChanged(intent.getData().getSchemeSpecificPart(), intent.getIntExtra(Intent.EXTRA_UID, -1));
                    } else {
                        int user = intent.getIntExtra("android.intent.extra.user_handle", -1);
                        var handle = intent.getParcelableExtra(Intent.EXTRA_USER, android.os.UserHandle.class);
                        if (handle != null && user < 0) for (var entry : directory.values()) {
                            if (StartupUserAccess.handle(entry.user().id()).equals(handle)) user = entry.user().id();
                        }
                        if (action.equals("android.intent.action.USER_STOPPING")
                                || action.equals("android.intent.action.USER_STOPPED")
                                || action.equals("android.intent.action.USER_REMOVED")
                                || action.equals("android.intent.action.MANAGED_PROFILE_UNAVAILABLE")) {
                            var stopping = user(user);
                            if (stopping != null && control.suspendUser(stopping)) host.startupProtectionChanged();
                        }
                        refreshDirectory(user);
                    }
                }
            };
            var lifecycle = new IntentFilter();
            for (String event : List.of("USER_ADDED", "USER_REMOVED", "USER_STARTED", "USER_STOPPING", "USER_STOPPED",
                    "USER_UNLOCKED", "USER_SWITCHED", "USER_INFO_CHANGED", "MANAGED_PROFILE_AVAILABLE",
                    "MANAGED_PROFILE_UNAVAILABLE", "PROFILE_ACCESSIBLE", "PROFILE_INACCESSIBLE")) {
                lifecycle.addAction("android.intent.action." + event);
            }
            lifecycle.addAction("android.intent.action.ACTION_PREFERRED_ACTIVITY_CHANGED");
            access.observe(receiver, lifecycle, host.worker);
            try {
                var packages = new IntentFilter(Intent.ACTION_PACKAGE_ADDED);
                packages.addAction(Intent.ACTION_PACKAGE_REMOVED);
                packages.addAction(Intent.ACTION_PACKAGE_CHANGED);
                packages.addAction(Intent.ACTION_PACKAGE_REPLACED);
                packages.addDataScheme("package");
                access.observe(receiver, packages, host.worker);
            } catch (ReflectiveOperationException | RuntimeException failure) {
                system.unregisterReceiver(receiver);
                throw failure;
            }
            platform = access;
            refreshDirectory(-1);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
            host.unavailable("STARTUP_USERS", failure);
        }
    }

    void refreshDirectory(int changedUser) {
        if (platform == null) return;
        Map<Integer, StartupUserAccess.Entry> next;
        try {
            next = platform.directory();
        } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
            directoryKnown = false;
            // A failed directory read is not evidence that users or their saved stops were deleted.
            sources.values().forEach(source -> source.config = null);
            publishConfiguration();
            invalidateThanox(true);
            host.unavailable("STARTUP_USERS_READ", failure);
            return;
        }
        var previous = directory;
        directory = next;
        directoryKnown = true;
        readNativeCallers();
        for (var old : previous.values()) {
            var current = next.get(old.user().id());
            if (current == null || !current.user().equals(old.user())) {
                control.forgetUser(old.user());
                inventories.remove(old.user());
                synchronized (selectionLock) { nativeSelections.remove(old.user()); }
                schedulePersist();
            }
        }
        for (var source : List.copyOf(sources.values())) {
            var entry = next.get(source.owner.id());
            if (entry == null || !entry.user().equals(source.owner) || !entry.running() || !entry.hasManager()) {
                sources.remove(source.owner);
                source.close();
            }
        }
        for (var entry : next.values()) {
            var owner = next.get(entry.ownerId());
            if (owner == null || !owner.hasManager()) continue;
            if (entry.running() && (!inventories.containsKey(entry.user()) || changedUser == entry.user().id())) {
                loadInventory(entry);
                readInputMethod(entry);
            }
            if (entry.hasManager() && entry.running() && !sources.containsKey(entry.user())) {
                try { sources.put(entry.user(), new Source(entry)); }
                catch (RuntimeException failure) { host.unavailable("STARTUP_PROVIDER_OBSERVER", failure); }
            }
        }
        publishConfiguration();
        for (var source : sources.values()) if (source.config == null || changedUser == source.owner.id()) requestRead(source);
        checkThanox();
    }

    private void loadInventory(StartupUserAccess.Entry entry) {
        try {
            var apps = new HashMap<Integer, StartupControl.Identity>();
            var seen = new HashSet<Integer>();
            for (var info : entry.context().getPackageManager().getInstalledPackages(StartupUserAccess.PACKAGE_FLAGS)) {
                var app = info.applicationInfo;
                if (app == null || StartupUserAccess.userId(app.uid) != entry.user().id()) continue;
                if (!seen.add(app.uid)) apps.remove(app.uid);
                else if (BackgroundStore.startupEligible(info) && (app.flags & ApplicationInfo.FLAG_INSTALLED) != 0) {
                    apps.put(app.uid, new StartupControl.Identity(app.packageName, app.uid, info.firstInstallTime, entry.user()));
                }
            }
            inventories.put(entry.user(), Map.copyOf(apps));
        } catch (RuntimeException failure) {
            inventories.remove(entry.user());
            host.unavailable("STARTUP_PACKAGES", failure);
        }
    }

    private void packageChanged(String pkg, int uid) {
        int id = StartupUserAccess.userId(uid);
        if (id < 0) return;
        if (ThanoxAccess.isThanox(pkg)) thanoxPackageChanged();
        if (ModuleIdentity.CURRENT.packageName().equals(pkg) || !directoryKnown) {
            refreshDirectory(id);
        } else {
            if (LauncherTargets.isLauncher(pkg) || "com.android.settings".equals(pkg)) readNativeCallers();
            var entry = directory.get(id);
            if (entry != null && inventories.containsKey(entry.user())) {
                if (control.invalidateInstallation(uid)) host.startupProtectionChanged();
                var apps = new HashMap<>(inventories.get(entry.user()));
                apps.remove(uid);
                try {
                    var pm = entry.context().getPackageManager();
                    String[] names = pm.getPackagesForUid(uid);
                    if (names != null && names.length == 1) {
                        var info = pm.getPackageInfo(names[0], StartupUserAccess.PACKAGE_FLAGS);
                        if (BackgroundStore.startupEligible(info) && info.applicationInfo.uid == uid
                                && (info.applicationInfo.flags & ApplicationInfo.FLAG_INSTALLED) != 0) {
                            apps.put(uid, new StartupControl.Identity(names[0], uid, info.firstInstallTime, entry.user()));
                        }
                    }
                } catch (PackageManager.NameNotFoundException absent) { /* Removed during this event. */ }
                catch (RuntimeException failure) {
                    inventories.remove(entry.user());
                    publishConfiguration();
                    host.unavailable("STARTUP_PACKAGE", failure);
                    return;
                }
                inventories.put(entry.user(), Map.copyOf(apps));
                readInputMethod(entry);
                publishConfiguration();
                publishStatus();
            }
        }
    }

    private void readNativeCallers() {
        var homes = new HashSet<Integer>();
        var settings = new HashSet<Integer>();
        for (var entry : directory.values()) if (entry.running()) {
            var pm = entry.context().getPackageManager();
            String home = LauncherTargets.home(entry.context());
            try {
                if (home != null) {
                    int uid = pm.getPackageUid(home, 0);
                    if (StartupUserAccess.userId(uid) == entry.user().id()) homes.add(uid);
                }
            } catch (PackageManager.NameNotFoundException | RuntimeException ignored) { /* Unknown caller. */ }
            try {
                var app = pm.getApplicationInfo("com.android.settings", 0);
                if ((app.flags & (ApplicationInfo.FLAG_SYSTEM | ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0
                        && StartupUserAccess.userId(app.uid) == entry.user().id()) settings.add(app.uid);
            } catch (PackageManager.NameNotFoundException | RuntimeException ignored) { /* Unknown caller. */ }
        }
        homeUids = Set.copyOf(homes);
        settingsUids = Set.copyOf(settings);
    }

    boolean homeUid(int uid) { return directoryKnown && homeUids.contains(uid); }
    boolean settingsUid(int uid) { return directoryKnown && settingsUids.contains(uid); }

    boolean ownsRecent(StartupControl.User caller, StartupControl.User target) {
        var entries = directory;
        var entry = directoryKnown ? entries.get(target.id()) : null;
        var launcher = entries.get(caller.id());
        return launcher != null && launcher.running() && launcher.user().equals(caller)
                && entry != null && entry.running() && entry.user().equals(target)
                && (target.equals(caller) || entry.parentId() == caller.id());
    }

    private void publishConfiguration() {
        var configs = new HashMap<StartupControl.User, StartupControl.UserConfiguration>();
        var apps = new HashMap<Integer, StartupControl.Identity>();
        if (directoryKnown) for (var entry : directory.values()) {
            var owner = directory.get(entry.ownerId());
            if (owner == null || !owner.hasManager()) continue;
            var source = sources.get(owner.user());
            var config = source == null ? null : source.config;
            var settings = entry.user().equals(owner.user()) ? BackgroundStore.startupSettings(config)
                    : BackgroundStore.profileSettings(config, entry.user().serial());
            var inventory = inventories.get(entry.user());
            configs.put(entry.user(), new StartupControl.UserConfiguration(owner.user(), settings,
                    entry.running() && config != null && inventory != null));
            if (inventory != null && entry.running()) apps.putAll(inventory);
        }
        Set<StartupControl.Stop> before = control.stops();
        // Stopped users keep their stop baseline. Only compare against complete, published inventories.
        var known = new HashSet<StartupControl.User>();
        for (var entry : directory.values()) if (entry.running() && configs.containsKey(entry.user())
                && inventories.containsKey(entry.user())) known.add(entry.user());
        if (control.configure(configs, apps, known)) host.startupProtectionChanged();
        if (!control.stops().equals(before)) schedulePersist();
    }

    private void requestRead(Source source) {
        host.worker.removeCallbacksAndMessages(source);
        host.worker.postAtTime(() -> reload(source), source, android.os.SystemClock.uptimeMillis());
    }

    private void reload(Source source) {
        if (sources.get(source.owner) != source || !directoryKnown) return;
        try {
            var configuration = source.context.getContentResolver().call(BackgroundStore.URI, BackgroundStore.READ_STARTUP, null, null);
            var session = configuration == null ? null : configuration.getBinder(BackgroundStore.PROVIDER_SESSION);
            if (session != source.session) {
                source.disconnect();
                if (session != null) {
                    IBinder.DeathRecipient death = () -> host.worker.post(() -> {
                        if (source.session == session) source.disconnect();
                        // Keep an observed live snapshot until a fresh read, user stop, or uninstall.
                    });
                    session.linkToDeath(death, 0);
                    source.session = session;
                    source.death = death;
                }
            }
            source.reachable = session != null;
            source.config = source.reachable ? configuration : null;
        } catch (RemoteException | RuntimeException failure) {
            source.disconnect();
            source.config = null;
            host.unavailable("STARTUP_CONFIG_READ", failure);
        }
        publishConfiguration();
        if (control.configurationLoaded(source.owner, BackgroundStore.startupSettings(source.config).available()))
            host.startupProtectionChanged();
        if (stopsDirty) schedulePersist();
        publishStatus();
        host.requestLaunchFlush();
    }

    private void readInputMethod(StartupUserAccess.Entry entry) {
        // A clone may inherit its parent's secure settings. Only a native selection identifying
        // the clone's own installed service can grant an allowance in that clone.
        var user = entry.user();
        if (entry.ownerId() != user.id()) return;
        readInputMethod(user, entry.context(), inventories.getOrDefault(user, Map.of()));
    }

    void readInputMethod(StartupControl.User user, Context scope, Map<Integer, StartupControl.Identity> identities) {
        long before;
        synchronized (selectionLock) { before = nativeSelections.getOrDefault(user, 0L); }
        try {
            var selected = StartupInputMethod.selectedIdentity(scope, identities);
            synchronized (selectionLock) {
                if (before == nativeSelections.getOrDefault(user, 0L)) inputMethodChanged(user, selected);
            }
        }
        catch (RuntimeException failure) { host.unavailable("STARTUP_INPUT_METHOD_READ", failure); }
    }

    void nativeInputMethod(int userId, ApplicationInfo info) {
        var user = user(userId);
        if (user == null) return;
        var app = info != null && StartupUserAccess.userId(info.uid) == userId ? target(info) : null;
        synchronized (selectionLock) {
            nativeSelections.merge(user, 1L, Long::sum);
            inputMethodChanged(user, app);
        }
    }

    private void inputMethodChanged(StartupControl.User user, StartupControl.Identity selected) {
        if (control.selectInputMethod(user, selected)) {
            host.startupProtectionChanged();
            host.worker.post(this::publishStatus);
        }
    }

    private void thanoxPackageChanged() {
        thanoxExited = false;
        invalidateThanox(true);
        checkThanox();
    }

    StartupControl.Identity target(ApplicationInfo app) {
        return BackgroundStore.startupApp(app) ? control.identity(app.uid, app.packageName) : null;
    }

    StartupControl.User user(int id) {
        var entry = directoryKnown ? directory.get(id) : null;
        return entry == null ? null : entry.user();
    }

    Context userContext(int id) {
        var entry = directoryKnown ? directory.get(id) : null;
        return entry == null || !entry.running() ? null : entry.context();
    }

    StartupControl.User configurationOwner(int id) {
        var entries = directory;
        var entry = directoryKnown ? entries.get(id) : null;
        var owner = entry == null ? null : entries.get(entry.ownerId());
        return owner != null && owner.hasManager() ? owner.user() : null;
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
            if (!directoryKnown) return;
            var state = ThanoxAccess.state(directory.values());
            if (state.binder() != null) exited = false;
            else if (thanoxBinder != null && control.arbitrationEvidence() == StartupControl.Arbitration.THANOX) exited = true;
            watchThanox(state.binder());
            probe = StartupControl.thanoxEvidence(state.installed(), state.binder() != null, exited);
        } catch (ReflectiveOperationException | RemoteException | RuntimeException | LinkageError unavailable) {
            probe = control.arbitrationEvidence() == StartupControl.Arbitration.THANOX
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
        if (!directoryKnown) return;
        for (var source : sources.values()) {
            var status = control.arbitrationReport(source.owner);
            String summary = "status=" + status.status() + " config_live=" + source.reachable
                    + " stops_known=" + control.stopStateKnown() + " user=" + source.owner.id();
            if (!summary.equals(source.lastStatus)) {
                source.lastStatus = summary;
                host.launchEvent("STARTUP_STATE " + summary);
            }
            if (!source.reachable) continue;
            var profiles = new ArrayList<BackgroundStore.Profile>();
            for (var entry : directory.values()) {
                var user = entry.user();
                if (entry.ownerId() != source.owner.id() || user.equals(source.owner)) continue;
                var packages = inventories.getOrDefault(user, Map.of()).values().stream()
                        .map(StartupControl.Identity::pkg).sorted().toList();
                profiles.add(new BackgroundStore.Profile(user.id(), user.serial(), entry.name(), packages,
                        control.status(user), control.inputMethod(user)));
            }
            profiles.sort(Comparator.comparingInt(BackgroundStore.Profile::user));
            var report = new Report(status, directory.get(source.owner.id()).name(), List.copyOf(profiles));
            if (report.equals(source.reported)) continue;
            try {
                var extras = new Bundle();
                extras.putBoolean(BackgroundStore.RESET_AUTOSTART, status.reset());
                extras.putString(BackgroundStore.STARTUP_INPUT_METHOD, status.inputMethod());
                extras.putString(BackgroundStore.STARTUP_USER_NAME, report.userName());
                var rows = new ArrayList<Bundle>(profiles.size());
                for (var profile : profiles) rows.add(profile.encode());
                extras.putParcelableArrayList(BackgroundStore.STARTUP_PROFILES, rows);
                Bundle ack = source.context.getContentResolver().call(BackgroundStore.URI, BackgroundStore.REPORT_STARTUP_STATUS,
                        status.status().name(), extras);
                source.reported = ack != null && ack.getBoolean("saved") ? report : null;
                if (source.reported != null && control.arbitrationSaved(status)) requestRead(source);
            } catch (RuntimeException ignored) {
                source.reported = null;
            }
        }
    }
}
