package dev.local.sunwindowdemo.features.appvolume;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.drawable.Drawable;
import android.media.AudioManager;
import android.media.AudioPlaybackConfiguration;
import android.media.VolumeShaper;
import android.os.Handler;
import android.os.Binder;
import android.os.IBinder;
import android.os.IInterface;
import android.os.SystemClock;
import android.util.Log;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import dev.local.sunwindowdemo.AppVolumeHost;

/** Local media player state and attenuation, owned by the SystemUI main thread. */
final class MediaPlayers {
    private static final String TAG = "PixelOSMediaVolume";
    private static final int SHAPER_ID = 0x504f5356;
    private final PackageManager packages;
    private final Context context;
    private final Handler handler;
    private final Binder owner = new Binder();
    private final SharedPreferences preferences;
    private final Method clientUid, playerId, playerState, playerType, playerProxy, playerBinder;
    private final int aaudio;
    private final int paused;
    private final int started;
    private final Shaper shaper;
    private final Map<PlayerKey, Integer> applied = new HashMap<>();
    private final Map<Integer, GainRequest> pending = new HashMap<>();
    private final Set<PlayerKey> failed = new HashSet<>();
    private final Set<Runnable> observers = new HashSet<>();
    private final Map<String, App> knownApps = new HashMap<>();
    private List<Player> players = List.of();
    private List<App> apps = List.of();
    private boolean enabled;
    private boolean showPercentage = true;
    private boolean aaudioReady, probingAAudio;
    private long nextProbe;
    private List<AudioPlaybackConfiguration> snapshot = List.of();

    MediaPlayers(Context context, Handler handler, boolean enabled) throws ReflectiveOperationException {
        AudioManager audio = context.getSystemService(AudioManager.class);
        if (audio == null) throw new IllegalStateException("AudioManager unavailable");
        this.context = context;
        this.handler = handler;
        packages = context.getPackageManager();
        this.enabled = enabled;
        preferences = context.getSharedPreferences("nativecomplements_app_volume", Context.MODE_PRIVATE);
        Class<?> config = AudioPlaybackConfiguration.class;
        clientUid = config.getMethod("getClientUid");
        playerId = config.getMethod("getPlayerInterfaceId");
        playerState = config.getMethod("getPlayerState");
        playerType = config.getMethod("getPlayerType");
        aaudio = config.getField("PLAYER_TYPE_AAUDIO").getInt(null);
        started = config.getField("PLAYER_STATE_STARTED").getInt(null);
        paused = config.getField("PLAYER_STATE_PAUSED").getInt(null);
        playerProxy = config.getMethod("getPlayerProxy");
        playerBinder = config.getDeclaredMethod("getIPlayer");
        if (!IInterface.class.isAssignableFrom(playerBinder.getReturnType()))
            throw new NoSuchMethodException("native player identity");
        playerBinder.setAccessible(true);
        shaper = Shaper.resolve(playerProxy.getReturnType());

        update(audio.getActivePlaybackConfigurations());
        audio.registerAudioPlaybackCallback(new AudioManager.AudioPlaybackCallback() {
            @Override
            public void onPlaybackConfigChanged(List<AudioPlaybackConfiguration> configurations) {
                update(configurations);
            }
        }, handler);
    }

    void probeAAudio() {
        if (aaudioReady || probingAAudio || SystemClock.uptimeMillis() < nextProbe) return;
        probingAAudio = true;
        nextProbe = SystemClock.uptimeMillis() + 2_000;
        AppVolumeHost.status(context, handler, ready -> {
            probingAAudio = false;
            aaudioReady = ready;
            if (ready) update(snapshot);
        });
    }

    boolean showPercentage() { return showPercentage; }
    boolean enabled() { return enabled; }
    void setShowPercentage(boolean show) {
        if (showPercentage == show) return;
        showPercentage = show;
        notifyObservers();
    }

    void observe(Runnable observer) { observers.add(observer); }
    void unobserve(Runnable observer) { observers.remove(observer); }
    List<App> apps() { return enabled ? apps : List.of(); }
    int gain(App app) { return Math.max(0, Math.min(100, preferences.getInt(app.key(), 100))); }

    void preview(App app, int gain) {
        if (!enabled) return;
        for (Player player : players) {
            if (player.app().equals(app)) apply(player, gain);
        }
    }

    void save(App app, int gain) {
        if (!enabled) return;
        if (gain(app) != gain) preferences.edit().putInt(app.key(), gain).apply();
        preview(app, gain);
    }

    void setEnabled(boolean enabled) {
        if (this.enabled == enabled) return;
        this.enabled = enabled;
        if (!enabled) {
            pending.clear();
            AppVolumeHost.send(context, handler, owner, -1, null, 100, true, ignored -> {});
        }
        for (Player player : players) {
            if (!enabled && player.aaudio()) { applied.remove(player.key()); continue; }
            if (applied.containsKey(player.key()) || enabled && preferences.contains(player.app().key())) {
                apply(player, enabled ? gain(player.app()) : 100);
            }
        }
        notifyObservers();
    }

    private void update(List<AudioPlaybackConfiguration> snapshot) {
        this.snapshot = List.copyOf(snapshot);
        List<Player> next = new ArrayList<>();
        Set<PlayerKey> instances = new HashSet<>();
        Map<String, App> visible = new LinkedHashMap<>();
        for (AudioPlaybackConfiguration config : snapshot) {
            if (!AppVolumeHost.media(config.getAudioAttributes())) continue;
            try {
                boolean nativeAudio = (Integer) playerType.invoke(config) == aaudio;
                if (nativeAudio ? !aaudioReady : shaper == null) continue;
                int uid = (Integer) clientUid.invoke(config);
                if (uid < 10_000 || uid == android.os.Process.myUid()
                        || uid / 100_000 != android.os.Process.myUid() / 100_000) continue;
                String[] names = packages.getPackagesForUid(uid);
                if (names == null || names.length != 1) continue;
                Object proxy = playerProxy.invoke(config);
                var endpoint = (IInterface) playerBinder.invoke(config);
                if (proxy == null || endpoint == null) continue;
                int id = (Integer) playerId.invoke(config);
                int state = (Integer) playerState.invoke(config);
                String key = uid + ":" + names[0];
                App app = knownApps.computeIfAbsent(key, unused -> loadApp(key, names[0]));
                var instance = new PlayerKey(uid, id, endpoint.asBinder());
                if (instances.add(instance)) next.add(new Player(instance, names[0], app, proxy, nativeAudio));
                if (state == started || state == paused) visible.putIfAbsent(key, app);
            } catch (ReflectiveOperationException | RuntimeException ignored) {
                // Released players and ambiguous shared UIDs are omitted.
            }
        }
        players = next;
        applied.keySet().retainAll(instances);
        failed.retainAll(instances);
        knownApps.keySet().retainAll(next.stream().map(player -> player.app().key()).toList());
        for (Player player : players) {
            if (!enabled && !player.aaudio() && applied.containsKey(player.key())) {
                apply(player, 100);
            } else if (enabled && preferences.contains(player.app().key()) && !applied.containsKey(player.key())) {
                apply(player, gain(player.app()));
            }
        }
        List<App> activeApps = new ArrayList<>(visible.values());
        activeApps.sort(java.util.Comparator.comparing(App::name).thenComparing(App::key));
        if (!activeApps.equals(apps)) {
            apps = List.copyOf(activeApps);
            if (enabled) notifyObservers();
        }
    }

    private void notifyObservers() {
        for (Runnable observer : List.copyOf(observers)) observer.run();
    }

    private App loadApp(String key, String packageName) {
        try {
            var info = packages.getApplicationInfo(packageName, 0);
            return new App(key, info.loadLabel(packages).toString(), info.loadIcon(packages));
        } catch (PackageManager.NameNotFoundException error) {
            return new App(key, packageName, packages.getDefaultActivityIcon());
        }
    }

    private void apply(Player player, int gain) {
        var key = player.key();
        Integer old = applied.get(key);
        if (player.aaudio()) {
            GainRequest queued = pending.get(key.uid());
            if (queued != null && queued.level() == gain && queued.instances().contains(key)) return;
            if (queued == null && old != null && old == gain) return;
            Set<PlayerKey> instances = new HashSet<>();
            for (Player current : players) {
                if (current.aaudio() && current.app().key().equals(player.app().key())) instances.add(current.key());
            }
            var request = new GainRequest(gain, instances);
            pending.put(key.uid(), request);
            AppVolumeHost.send(context, handler, owner, key.uid(), player.packageName(), gain, false, success -> {
                if (pending.get(key.uid()) != request) return;
                pending.remove(key.uid());
                if (success) {
                    for (Player current : players) {
                        if (current.aaudio() && request.instances().contains(current.key())) applied.put(current.key(), gain);
                    }
                } else if (failed.add(key)) Log.w(TAG, "Could not adjust AAudio player");
            });
            return;
        }
        if (old != null && old == gain) return;
        try {
            shaper.apply(player.proxy(), gain, old != null);
            applied.put(key, gain);
        } catch (ReflectiveOperationException | RuntimeException error) {
            if (failed.add(key)) Log.w(TAG, "Could not adjust local audio player", error);
        }
    }

    record App(String key, String name, Drawable icon) {}
    private record PlayerKey(int uid, int id, IBinder endpoint) {}
    private record GainRequest(int level, Set<PlayerKey> instances) {}
    private record Player(PlayerKey key, String packageName, App app, Object proxy, boolean aaudio) {}

    private record Shaper(Method apply, Method setId, VolumeShaper.Operation replace) {
        static Shaper resolve(Class<?> proxy) {
            try {
                var apply = proxy.getMethod("applyVolumeShaper", VolumeShaper.Configuration.class, VolumeShaper.Operation.class);
                var setId = VolumeShaper.Configuration.Builder.class.getMethod("setId", int.class);
                var operations = Class.forName("android.media.VolumeShaper$Operation$Builder");
                var builder = operations.getConstructor(VolumeShaper.Operation.class).newInstance(VolumeShaper.Operation.PLAY);
                operations.getMethod("replace", int.class, boolean.class).invoke(builder, SHAPER_ID, false);
                var replace = (VolumeShaper.Operation) operations.getMethod("build").invoke(builder);
                return new Shaper(apply, setId, replace);
            } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
                Log.w(TAG, "Ordinary player gain unavailable", unavailable);
                return null;
            }
        }

        void apply(Object player, int gain, boolean replacing) throws ReflectiveOperationException {
            float level = gain / 100f;
            var shape = new VolumeShaper.Configuration.Builder().setDuration(1)
                    .setInterpolatorType(VolumeShaper.Configuration.INTERPOLATOR_TYPE_LINEAR)
                    .setCurve(new float[] {0f, 1f}, new float[] {level, level});
            setId.invoke(shape, SHAPER_ID);
            apply.invoke(player, shape.build(), replacing ? replace : VolumeShaper.Operation.PLAY);
        }
    }
}
