package dev.local.sunwindowdemo.features.multiapp;

import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.VersionedPackage;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Process;
import android.os.ResultReceiver;
import dev.local.sunwindowdemo.contracts.PackageNames;
import dev.local.sunwindowdemo.core.LauncherTargets;
import dev.local.sunwindowdemo.core.ModuleIdentity;
import dev.local.sunwindowdemo.core.ReflectiveAccess;
import dev.local.sunwindowdemo.hook.bridge.Hooks;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

import static dev.local.sunwindowdemo.features.multiapp.MultiAppChannel.Action;
import static dev.local.sunwindowdemo.features.multiapp.MultiAppControl.Install;
import static dev.local.sunwindowdemo.features.multiapp.MultiAppControl.Instance;
import static dev.local.sunwindowdemo.features.multiapp.MultiAppControl.PackageRemoval;
import static dev.local.sunwindowdemo.features.multiapp.MultiAppControl.Profile;
import static dev.local.sunwindowdemo.features.multiapp.MultiAppControl.ProfileCleanup;
import static dev.local.sunwindowdemo.features.multiapp.MultiAppControl.ProfileIdentity;
import static dev.local.sunwindowdemo.features.multiapp.MultiAppControl.Snapshot;
import static dev.local.sunwindowdemo.features.multiapp.MultiAppControl.Status;
import static dev.local.sunwindowdemo.features.multiapp.MultiAppPlatform.Owner;

/** Owns only profiles and per-user installs created through this feature. */
public final class MultiAppHost {
    private static final String MODULE = ModuleIdentity.CURRENT.packageName();
    private static final String REMOVED = ModuleIdentity.CURRENT.action("MULTIAPP_UNINSTALLED");
    private static final String RECEIPT = "nativecomplements-multiapp";
    private final MultiAppPlatform platform;
    private final MultiAppProfileCleanup profileCleanup;
    private final Handler worker;
    private final Consumer<String> note;
    private final Map<Uri, Removal> removals = new HashMap<>();

    private record Removal(Owner owner, ProfileIdentity profile, Install install,
                           PendingIntent callback, ResultReceiver reply, Runnable timeout) {}

    public static void install(Hooks hooks, ClassLoader loader, Consumer<String> note) {
        try {
            Class<?> lifecycle = Class.forName("com.android.server.am.ActivityManagerService$Lifecycle", false, loader);
            var phase = ReflectiveAccess.method(lifecycle, "onBootPhase", int.class);
            var service = ReflectiveAccess.field(lifecycle, "mService");
            var context = ReflectiveAccess.field(service.getType(), "mContext");
            if (phase.getReturnType() != void.class || context.getType() != Context.class) {
                throw new NoSuchMethodException("ActivityManager boot context");
            }
            var started = new AtomicBoolean();
            hooks.hook(phase).intercept(chain -> {
                var result = chain.proceed();
                if ((int) chain.getArg(0) == 600 && started.compareAndSet(false, true)) {
                    try { connect((Context) context.get(service.get(chain.getThisObject())), hooks, loader, note); }
                    catch (Exception | LinkageError unavailable) { failure(note, "CONNECT", unavailable); }
                }
                return result;
            });
        } catch (Exception | LinkageError unavailable) {
            failure(note, "BOOT", unavailable);
        }
    }

    private static void connect(Context context, Hooks hooks, ClassLoader loader, Consumer<String> note) {
        var thread = new HandlerThread("NativeComplements-MultiApp", Process.THREAD_PRIORITY_BACKGROUND);
        thread.start();
        var worker = new Handler(thread.getLooper());
        worker.post(() -> {
            try (var group = hooks.group()) {
                var platform = new MultiAppPlatform(context);
                var cleanup = MultiAppProfileCleanup.install(group, loader, note);
                var host = new MultiAppHost(platform, cleanup, worker, note);
                host.register(context);
                group.commit();
                if (cleanup != null) {
                    note.accept("MULTIAPP_PROFILE_CLEANUP_READY");
                    host.observePackageRemovals(context);
                }
                note.accept("MULTIAPP_READY");
            } catch (Exception | LinkageError unavailable) {
                thread.quit();
                failure(note, "REGISTER", unavailable);
            }
        });
    }

    private MultiAppHost(MultiAppPlatform platform, MultiAppProfileCleanup profileCleanup,
                         Handler worker, Consumer<String> note) {
        this.platform = platform;
        this.profileCleanup = profileCleanup;
        this.worker = worker;
        this.note = note;
    }

    private void register(Context context) throws ReflectiveOperationException {
        var requests = new BroadcastReceiver() {
            @Override public void onReceive(Context context, Intent intent) {
                int sender = getSentFromUid();
                if (Process.isApplicationUid(sender)) worker.post(() -> receive(sender, intent));
            }
        };
        var uninstall = new BroadcastReceiver() {
            @Override public void onReceive(Context context, Intent intent) {
                if (REMOVED.equals(intent.getAction())) {
                    finishRemoval(intent.getData(),
                            uninstallReceipt(intent.getIntExtra(PackageInstaller.EXTRA_STATUS, Integer.MIN_VALUE)));
                }
            }
        };
        try {
            platform.register(requests, new IntentFilter(MultiAppChannel.REQUEST), MultiAppChannel.CONTROL,
                    worker, Context.RECEIVER_EXPORTED);
            platform.register(requests, new IntentFilter(MultiAppChannel.DESKTOP), MultiAppChannel.RECENTS_PERMISSION,
                    worker, Context.RECEIVER_EXPORTED);
            var callback = new IntentFilter(REMOVED);
            callback.addDataScheme(RECEIPT);
            platform.register(uninstall, callback, null, worker, Context.RECEIVER_NOT_EXPORTED);
        } catch (ReflectiveOperationException | RuntimeException failure) {
            try { context.unregisterReceiver(requests); } catch (IllegalArgumentException ignored) {}
            try { context.unregisterReceiver(uninstall); } catch (IllegalArgumentException ignored) {}
            throw failure;
        }
    }

    private void observePackageRemovals(Context context) {
        try {
            MultiAppPackageMonitor.register(context, worker, this::packageRemoved, note);
            note.accept("MULTIAPP_PACKAGE_MONITOR_READY");
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            failure(note, "PACKAGE_MONITOR_UNAVAILABLE", unavailable);
        }
    }

    private void packageRemoved(PackageRemoval event) {
        try {
            var owner = platform.ownerOfProfile(event.user());
            if (owner == null) return;
            var profile = platform.profile(owner, event.serial());
            if (profile == null || profile.user() != event.user()) return;
            var store = new MultiAppStore(owner.serial());
            var install = store.managedRemoval(event);
            if (install == null || !MultiAppPlatform.isInstalled(owner.context(), MODULE)
                    || !MultiAppPlatform.isInstalled(owner.context(), install.pkg())
                    || MultiAppPlatform.isInstalled(profile.context(), install.pkg())) return;

            var target = new ProfileIdentity(profile.user(), profile.serial(), owner.user(), owner.serial());
            var pending = removals.entrySet().stream()
                    .filter(entry -> entry.getValue().profile().equals(target) && entry.getValue().install().equals(install))
                    .findFirst().orElse(null);
            if (pending != null) {
                finishRemoval(pending.getKey(), Status.OK);
                return;
            }
            var cleanup = confirmedUninstall(owner, target, profile, install, store);
            note.accept("MULTIAPP_EXTERNAL_PROFILE_CLEANUP " + cleanup.name());
            announce(owner);
        } catch (Exception | LinkageError unavailable) {
            failure(note, "PACKAGE_REMOVED", unavailable);
        }
    }

    private void receive(int sender, Intent intent) {
        ResultReceiver reply = null;
        Owner owner = null;
        Action action = null;
        try {
            boolean desktop = MultiAppChannel.DESKTOP.equals(intent.getAction());
            owner = platform.owner(sender);
            if (owner == null || !authorized(owner, sender, desktop)) return;
            if (intent.getIntExtra("version", 0) != MultiAppChannel.VERSION) return;
            reply = intent.getParcelableExtra("reply", ResultReceiver.class);
            var args = intent.getBundleExtra("args");
            if (reply == null || args == null) return;
            action = Action.valueOf(intent.getStringExtra("action"));
            if (desktop && action != Action.READ) return;

            var store = new MultiAppStore(owner.serial());
            var before = read(owner, store, desktop);
            if (action == Action.READ) {
                MultiAppChannel.reply(reply, Status.OK, before);
                return;
            }
            if (removals.values().stream().anyMatch(removal -> removal.owner().serial() == before.owner())) {
                MultiAppChannel.reply(reply, Status.RESTRICTED, before);
                return;
            }

            Status status;
            switch (action) {
                case ADD -> status = add(owner, store, before, args);
                case REMOVE -> {
                    var target = MultiAppChannel.target(args);
                    status = remove(owner, store, target, reply);
                    if (status == Status.OK) return; // Android's uninstall callback owns the reply.
                }
                case STYLE -> {
                    if (args.getLong("owner", -1) != owner.serial()) {
                        MultiAppChannel.reply(reply, Status.STALE, before);
                        return;
                    }
                    if (!args.containsKey("numbered")) {
                        MultiAppChannel.reply(reply, Status.STALE, before);
                        return;
                    }
                    store.setNumbered(args.getBoolean("numbered"));
                    store.save(owner.serial());
                    status = Status.OK;
                }
                default -> throw new IllegalArgumentException("multiapp action");
            }
            var after = read(owner, store, false);
            MultiAppChannel.reply(reply, status, after);
            if (action == Action.STYLE || action == Action.ADD) announce(owner);
        } catch (Exception | LinkageError error) {
            failure(note, "REQUEST", error);
            if (reply != null) MultiAppChannel.reply(reply, action == Action.READ ? Status.UNAVAILABLE : Status.UNKNOWN, null);
            if (owner != null && action == Action.ADD) announce(owner);
        }
    }

    private static boolean authorized(Owner owner, int sender, boolean desktop) {
        String pkg = desktop ? LauncherTargets.home(owner.context()) : MODULE;
        if (pkg == null) return false;
        var info = MultiAppPlatform.packageInfo(owner.context(), pkg);
        return info != null && info.applicationInfo != null && info.applicationInfo.uid == sender
                && (info.applicationInfo.flags & ApplicationInfo.FLAG_INSTALLED) != 0;
    }

    private Snapshot read(Owner owner, MultiAppStore store, boolean desktop) throws ReflectiveOperationException {
        var profiles = new ArrayList<Profile>();
        var instances = new ArrayList<Instance>();
        for (var profile : platform.profiles(owner)) {
            boolean owned = store.owns(profile.serial());
            if (desktop && !owned) continue;
            profiles.add(new Profile(profile.user(), profile.serial(), owned, profile.enabled(), profile.ready()));
            for (var install : MultiAppPlatform.installed(profile)) {
                var instance = store.instance(install);
                if (!desktop || instance.managed()) instances.add(instance);
            }
        }
        return new Snapshot(owner.serial(), desktop ? 0 : platform.remaining(owner),
                !desktop && platform.installAllowed(owner), store.numbered(), profiles, instances);
    }

    private Status add(Owner owner, MultiAppStore store, Snapshot before, Bundle args) throws Exception {
        var original = MultiAppChannel.target(args);
        if (!PackageNames.platformName(original.pkg()) || original.serial() != owner.serial()) return Status.STALE;
        String pkg = original.pkg();
        if (!original.equals(original(owner, pkg)) || !before.observed(pkg).equals(args.getString("observed"))) {
            return Status.STALE;
        }
        if (!MultiAppPlatform.launchable(owner, original) || !before.installAllowed()) return Status.RESTRICTED;
        if (!before.canAdd(pkg)) return Status.NO_SLOT;

        long reusable = before.reusable(pkg);
        var profile = reusable < 0 ? null : platform.profile(owner, reusable);
        if (reusable >= 0 && (profile == null || !store.owns(reusable))) return Status.STALE;
        try {
            if (profile == null) {
                if (platform.remaining(owner) <= 0) return Status.NO_SLOT;
                profile = platform.create(owner);
                if (profile == null) return Status.UNKNOWN;
                store.own(profile.serial());
                store.save(owner.serial());
            }
            profile = platform.profile(owner, profile.serial());
            if (profile == null || !profile.enabled() || !platform.start(profile)) return Status.RESTRICTED;
            profile = platform.profile(owner, profile.serial());
            if (profile == null || !profile.enabled() || !original.equals(original(owner, pkg))) return Status.STALE;
            if (MultiAppPlatform.isInstalled(profile.context(), pkg)) return Status.STALE;
            if (!platform.install(profile, pkg)) return Status.FAILED;
        } catch (ReflectiveOperationException failure) {
            if (MultiAppPlatform.denied(failure)) return platform.remaining(owner) <= 0 && profile == null
                    ? Status.NO_SLOT : Status.RESTRICTED;
            throw failure;
        }

        var live = platform.profile(owner, profile.serial());
        if (live == null || live.user() != profile.user()) return Status.UNKNOWN;
        var instance = MultiAppPlatform.identity(MultiAppPlatform.packageInfo(live.context(), pkg), live.user(), live.serial());
        if (instance == null) return Status.UNKNOWN;
        store.record(new Instance(instance, before.nextNumber(pkg)));
        store.save(owner.serial());
        return Status.OK;
    }

    private static Install original(Owner owner, String pkg) {
        return MultiAppPlatform.identity(MultiAppPlatform.packageInfo(owner.context(), pkg), owner.user(), owner.serial());
    }

    private Status remove(Owner owner, MultiAppStore store, Install request, ResultReceiver reply)
            throws ReflectiveOperationException {
        if (!PackageNames.platformName(request.pkg()) || !store.instance(request).managed()) return Status.STALE;
        var profile = platform.profile(owner, request.serial());
        if (profile == null || !store.owns(profile.serial())) return Status.STALE;
        var info = MultiAppPlatform.packageInfo(profile.context(), request.pkg());
        if (!request.equals(MultiAppPlatform.identity(info, profile.user(), profile.serial()))) return Status.STALE;

        var key = Uri.fromParts(RECEIPT, UUID.randomUUID().toString(), null);
        var intent = new Intent(REMOVED, key).setPackage("android");
        var callback = PendingIntent.getBroadcast(profile.context(), 0, intent,
                PendingIntent.FLAG_ONE_SHOT | PendingIntent.FLAG_MUTABLE);
        var targetProfile = new ProfileIdentity(profile.user(), profile.serial(), owner.user(), owner.serial());
        Runnable timeout = () -> finishRemoval(key, Status.UNKNOWN);
        removals.put(key, new Removal(owner, targetProfile, request, callback, reply, timeout));
        try {
            profile.context().getPackageManager().getPackageInstaller()
                    .uninstall(new VersionedPackage(info.packageName, info.getLongVersionCode()), callback.getIntentSender());
        } catch (RuntimeException unavailable) {
            removals.remove(key);
            cancelReceipt(callback);
            return unavailable instanceof SecurityException ? Status.RESTRICTED : Status.UNKNOWN;
        }
        worker.postDelayed(timeout, 22000);
        return Status.OK;
    }

    private void finishRemoval(Uri key, Status receipt) {
        var removal = removals.remove(key);
        if (removal == null) return;
        worker.removeCallbacks(removal.timeout());
        cancelReceipt(removal.callback());
        var owner = removal.owner();
        var target = removal.profile();
        Status status = Status.UNKNOWN;
        ProfileCleanup cleanup = ProfileCleanup.NOT_REQUESTED;
        Snapshot after = null;
        try {
            if (!platform.sameSerial(owner.user(), owner.serial())) {
                status = Status.STALE;
            } else {
                var store = new MultiAppStore(owner.serial());
                var profile = platform.profile(owner, target.serial());
                boolean sameProfile = profile != null && profile.user() == target.user();
                boolean absent = sameProfile
                        ? !MultiAppPlatform.isInstalled(profile.context(), removal.install().pkg())
                        : !platform.sameSerial(target.user(), target.serial());
                var completion = MultiAppControl.uninstallCompleted(receipt, absent);
                status = completion.status();
                if (completion.canCleanProfile()) {
                    cleanup = confirmedUninstall(owner, target, sameProfile ? profile : null, removal.install(), store);
                }
                after = read(owner, store, false);
            }
        } catch (Exception | LinkageError error) {
            failure(note, "REMOVE", error);
        }
        try {
            MultiAppChannel.reply(removal.reply(), status, after, cleanup);
        } catch (RuntimeException | LinkageError error) {
            failure(note, "REMOVE_REPLY", error);
        } finally {
            announce(owner);
        }
    }

    private ProfileCleanup confirmedUninstall(Owner owner, ProfileIdentity target, MultiAppPlatform.Profile profile,
                                              Install install, MultiAppStore store) {
        if (!store.owns(target.serial()) || !store.instance(install).managed()) return ProfileCleanup.NOT_REQUESTED;
        try {
            // Consume the exact install once, irrespective of which native completion arrived first.
            if (profile == null) store.releaseProfile(target.serial());
            else store.forget(install);
            store.save(owner.serial());
        } catch (Exception | LinkageError failure) {
            failure(note, "REMOVE_STORE", failure);
            return ProfileCleanup.UNAVAILABLE;
        }
        if (profile == null) return ProfileCleanup.NOT_REQUESTED;
        if (profileCleanup == null) return ProfileCleanup.UNAVAILABLE;
        var cleanup = profileCleanup.removeEmpty(owner, profile, target, install.pkg());
        if (cleanup == ProfileCleanup.REQUESTED) {
            store.releaseProfile(target.serial());
            try { store.save(owner.serial()); }
            catch (Exception | LinkageError failure) { failure(note, "PROFILE_STORE", failure); }
        }
        return cleanup;
    }

    private static Status uninstallReceipt(int result) {
        return switch (result) {
            case PackageInstaller.STATUS_SUCCESS -> Status.OK;
            case PackageInstaller.STATUS_PENDING_USER_ACTION, PackageInstaller.STATUS_FAILURE_BLOCKED -> Status.RESTRICTED;
            case PackageInstaller.STATUS_FAILURE, PackageInstaller.STATUS_FAILURE_ABORTED,
                    PackageInstaller.STATUS_FAILURE_INVALID, PackageInstaller.STATUS_FAILURE_CONFLICT,
                    PackageInstaller.STATUS_FAILURE_STORAGE, PackageInstaller.STATUS_FAILURE_INCOMPATIBLE,
                    PackageInstaller.STATUS_FAILURE_TIMEOUT -> Status.FAILED;
            default -> Status.UNKNOWN;
        };
    }

    private void cancelReceipt(PendingIntent callback) {
        try { callback.cancel(); }
        catch (RuntimeException unavailable) { failure(note, "REMOVE_RECEIPT", unavailable); }
    }

    private void announce(Owner owner) {
        try {
            if (!platform.sameSerial(owner.user(), owner.serial())) return;
            MultiAppChannel.announce(owner.context(), MODULE);
            String home = LauncherTargets.home(owner.context());
            if (home != null) MultiAppChannel.announce(owner.context(), home);
        } catch (RuntimeException unavailable) {
            failure(note, "OBSERVE", unavailable);
        }
    }

    private static void failure(Consumer<String> note, String phase, Throwable failure) {
        note.accept("MULTIAPP_" + phase + " " + failure.getClass().getSimpleName());
    }
}
