package dev.local.sunwindowdemo.features.multiapp;

import android.app.BroadcastOptions;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.os.ResultReceiver;
import dev.local.sunwindowdemo.core.ModuleIdentity;
import java.util.ArrayList;
import java.util.function.Consumer;

import static dev.local.sunwindowdemo.features.multiapp.MultiAppControl.Install;
import static dev.local.sunwindowdemo.features.multiapp.MultiAppControl.Instance;
import static dev.local.sunwindowdemo.features.multiapp.MultiAppControl.Profile;
import static dev.local.sunwindowdemo.features.multiapp.MultiAppControl.ProfileCleanup;
import static dev.local.sunwindowdemo.features.multiapp.MultiAppControl.Snapshot;
import static dev.local.sunwindowdemo.features.multiapp.MultiAppControl.Status;

/** Explicit requests to the Android host. Each result endpoint belongs to a single request. */
final class MultiAppChannel {
    private MultiAppChannel() {}

    private static final ModuleIdentity MODULE = ModuleIdentity.CURRENT;
    static final String REQUEST = MODULE.action("MULTIAPP");
    static final String DESKTOP = MODULE.action("MULTIAPP_DESKTOP");
    private static final String CHANGED = MODULE.action("MULTIAPP_CHANGED");
    static final String CONTROL = MODULE.controlPermission();
    static final String RECENTS_PERMISSION = "android.permission.START_TASKS_FROM_RECENTS";
    static final int VERSION = 1;

    enum Action { READ, ADD, REMOVE, STYLE }
    record Result(Status status, Snapshot snapshot, ProfileCleanup cleanup) {}

    static Bundle target(Install install) {
        var data = new Bundle();
        data.putString("package", install.pkg());
        data.putLong("serial", install.serial());
        data.putInt("uid", install.uid());
        data.putLong("installed", install.installed());
        return data;
    }

    static Install target(Bundle data) {
        return new Install(data.getString("package"), data.getLong("serial", -1),
                data.getInt("uid", -1), data.getLong("installed", -1));
    }

    static void request(Context context, Action action, Bundle args, Consumer<Result> result) {
        send(context, REQUEST, action, args, result);
    }

    static void desktop(Context context, Consumer<Result> result) {
        send(context, DESKTOP, Action.READ, Bundle.EMPTY, result);
    }

    private static void send(Context context, String route, Action action, Bundle args, Consumer<Result> complete) {
        var main = new Handler(Looper.getMainLooper());
        // A timeout never reissues a mutation. The next read takes a fresh system snapshot.
        var timeout = new Runnable() {
            @Override public void run() {
                if (finished) return;
                finished = true;
                complete.accept(new Result(action == Action.READ ? Status.UNAVAILABLE : Status.UNKNOWN,
                        null, ProfileCleanup.NOT_REQUESTED));
            }
            boolean finished;
        };
        var reply = new ResultReceiver(main) {
            @Override protected void onReceiveResult(int version, Bundle data) {
                if (timeout.finished || version != VERSION || data == null) return;
                timeout.finished = true;
                main.removeCallbacks(timeout);
                Result answer;
                try {
                    answer = new Result(Status.valueOf(data.getString("status")), decode(data.getBundle("snapshot")),
                            ProfileCleanup.valueOf(data.getString("cleanup", ProfileCleanup.NOT_REQUESTED.name())));
                } catch (RuntimeException malformed) {
                    answer = new Result(action == Action.READ ? Status.UNAVAILABLE : Status.UNKNOWN,
                            null, ProfileCleanup.NOT_REQUESTED);
                }
                complete.accept(answer);
            }
        };
        var intent = new Intent(route).setPackage("android")
                .putExtra("version", VERSION).putExtra("action", action.name())
                .putExtra("args", args).putExtra("reply", reply);
        main.postDelayed(timeout, action == Action.READ ? 3500 : 30000);
        try {
            context.sendBroadcast(intent, null, sharedIdentity());
        } catch (RuntimeException unavailable) {
            main.removeCallbacks(timeout);
            timeout.run();
        }
    }

    static Bundle sharedIdentity() {
        return BroadcastOptions.makeBasic().setShareIdentityEnabled(true).toBundle();
    }

    static void reply(ResultReceiver reply, Status status, Snapshot snapshot) {
        reply(reply, status, snapshot, ProfileCleanup.NOT_REQUESTED);
    }

    static void reply(ResultReceiver reply, Status status, Snapshot snapshot, ProfileCleanup cleanup) {
        var result = new Bundle();
        result.putString("status", status.name());
        if (cleanup != ProfileCleanup.NOT_REQUESTED) result.putString("cleanup", cleanup.name());
        if (snapshot != null) result.putBundle("snapshot", encode(snapshot));
        reply.send(VERSION, result);
    }

    static BroadcastReceiver observe(Context context, Runnable changed) {
        var receiver = new BroadcastReceiver() {
            @Override public void onReceive(Context context, Intent intent) {
                if (getSentFromUid() == Process.SYSTEM_UID && CHANGED.equals(intent.getAction())) changed.run();
            }
        };
        context.registerReceiver(receiver, new IntentFilter(CHANGED), Context.RECEIVER_EXPORTED);
        return receiver;
    }

    static void announce(Context owner, String pkg) {
        owner.sendBroadcast(new Intent(CHANGED).setPackage(pkg), null, sharedIdentity());
    }

    private static Bundle encode(Snapshot state) {
        var result = new Bundle();
        result.putLong("owner", state.owner());
        result.putInt("remaining", state.remaining());
        result.putBoolean("installAllowed", state.installAllowed());
        result.putBoolean("numbered", state.numbered());
        var profiles = new ArrayList<Bundle>(state.profiles().size());
        for (var profile : state.profiles()) {
            var row = new Bundle();
            row.putInt("user", profile.user());
            row.putLong("serial", profile.serial());
            row.putBoolean("owned", profile.owned());
            row.putBoolean("enabled", profile.enabled());
            row.putBoolean("ready", profile.ready());
            profiles.add(row);
        }
        int count = state.instances().size();
        var packages = new ArrayList<String>(count);
        var identities = new long[count * 3];
        var numbers = new int[count];
        for (int i = 0; i < count; i++) {
            var instance = state.instances().get(i);
            var app = instance.install();
            packages.add(app.pkg());
            identities[i * 3] = app.serial();
            identities[i * 3 + 1] = app.uid();
            identities[i * 3 + 2] = app.installed();
            numbers[i] = instance.number();
        }
        result.putParcelableArrayList("profiles", profiles);
        result.putStringArrayList("packages", packages);
        result.putLongArray("installations", identities);
        result.putIntArray("numbers", numbers);
        return result;
    }

    private static Snapshot decode(Bundle data) {
        if (data == null) return null;
        var profiles = new ArrayList<Profile>();
        for (var row : data.getParcelableArrayList("profiles", Bundle.class)) {
            profiles.add(new Profile(row.getInt("user"), row.getLong("serial"), row.getBoolean("owned"),
                    row.getBoolean("enabled"), row.getBoolean("ready")));
        }
        var packages = data.getStringArrayList("packages");
        var identities = data.getLongArray("installations");
        var numbers = data.getIntArray("numbers");
        if (packages == null || identities == null || numbers == null
                || packages.size() != numbers.length || identities.length != numbers.length * 3L) {
            throw new IllegalArgumentException("multiapp snapshot");
        }
        var instances = new ArrayList<Instance>(numbers.length);
        for (int i = 0; i < numbers.length; i++) {
            var app = new Install(packages.get(i), identities[i * 3], (int) identities[i * 3 + 1], identities[i * 3 + 2]);
            instances.add(new Instance(app, numbers[i]));
        }
        return new Snapshot(data.getLong("owner"), data.getInt("remaining"), data.getBoolean("installAllowed"),
                data.getBoolean("numbered"), profiles, instances);
    }
}
