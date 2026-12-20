package dev.local.sunwindowdemo.features.background;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.LooperMode;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35, manifest = Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
public class BackgroundPlaybackAccessTest {
    private static final int UID = 10123;
    private static final BackgroundPlaybackAccess.Owner OWNER = new BackgroundPlaybackAccess.Owner(UID, 12345, 145);
    private static final BackgroundPlaybackAccess.Track TRACK = new BackgroundPlaybackAccess.Track(OWNER, 65, 56);
    private static final BackgroundPolicy.Settings SETTINGS = new BackgroundPolicy.Settings(true, false, Map.of());

    @Test public void confirmationSurvivesItsOwnPublicationButNotRealPlaybackOrForegroundChanges() throws Exception {
        var constructor = BackgroundHost.class.getDeclaredConstructor(Consumer.class);
        constructor.setAccessible(true);
        var host = constructor.newInstance((Consumer<String>) ignored -> {});
        Shadows.shadowOf(host.worker.getLooper()).pause();
        Field live = field(BackgroundHost.class, "live");
        Object previousHost = live.get(null);
        try {
            live.set(null, host);
            var state = nested(BackgroundHost.class, "Snapshot").getDeclaredConstructor(BackgroundPolicy.Settings.class,
                Map.class, Map.class);
            state.setAccessible(true);
            field(BackgroundHost.class, "state").set(host, state.newInstance(SETTINGS,
                Map.of(UID, "example.app"), Map.of()));
            field(BackgroundHost.class, "uidStateReady").setBoolean(host, true);
            field(BackgroundHost.class, "visibilityReady").setBoolean(host, true);
            host.playbackReady(true);
            host.gpsReady();

            var audio = new BackgroundPlaybackAccess(host);
            field(BackgroundHost.class, "playbackAccess").set(host, audio);
            var player = nested(BackgroundPlaybackAccess.class, "Player").getDeclaredConstructor(OWNER.getClass(), int.class);
            player.setAccessible(true);
            Field playing = field(BackgroundPlaybackAccess.class, "playing");
            playing.set(audio, Map.of(UID, Set.of(player.newInstance(OWNER, 167))));
            Method refresh = method("refresh");
            Method finish = method("finish", Map.class, Map.class);
            Field candidates = field(BackgroundPlaybackAccess.class, "candidates");
            var rule = SETTINGS.rule("example.app");
            var idle = Map.of(TRACK, new BackgroundPlaybackAccess.Sample(false, true, "00131C58"));
            var active = Map.of(TRACK, new BackgroundPlaybackAccess.Sample(true, true, "00131C58"));

            refresh.invoke(audio);
            Object sampled = candidates.get(audio);
            assertFalse(((Map<?, ?>) sampled).isEmpty());
            assertTrue(host.working(UID, rule));
            long wakeChange = host.foregroundChange(UID);
            finish.invoke(audio, sampled, idle);
            assertTrue(host.working(UID, rule)); // one sample is not enough
            finish.invoke(audio, sampled, idle);
            assertFalse(host.working(UID, rule));
            assertTrue(host.foregroundChange(UID) > wakeChange);
            assertTrue(host.canLimitWakeLock(UID));
            refresh.invoke(audio);
            assertFalse(host.working(UID, rule));
            assertSame(sampled, candidates.get(audio));
            assertTrue(host.worker.hasCallbacks((Runnable) field(BackgroundPlaybackAccess.class, "probe").get(audio)));

            finish.invoke(audio, sampled, active); // same player can resume without a new AudioManager identity
            assertTrue(host.working(UID, rule));
            finish.invoke(audio, sampled, idle);
            finish.invoke(audio, sampled, idle);
            assertFalse(host.working(UID, rule));
            finish.invoke(audio, sampled, Map.of()); // a failed/incomplete recheck must restore protection
            assertTrue(host.working(UID, rule));
            finish.invoke(audio, sampled, idle);
            finish.invoke(audio, sampled, idle);
            assertFalse(host.working(UID, rule));
            try (var windows = BackgroundHost.windowProtection()) {
                windows.replace(Set.of(UID));
            }
            finish.invoke(audio, sampled, idle); // old probe may finish before the foreground refresh runs
            assertTrue(host.working(UID, rule));

            refresh.invoke(audio);
            sampled = candidates.get(audio);
            finish.invoke(audio, sampled, idle);
            finish.invoke(audio, sampled, idle);
            assertFalse(host.working(UID, rule));
            playing.set(audio, Map.of(UID, Set.of(player.newInstance(OWNER, 168))));
            refresh.invoke(audio);
            assertTrue(host.working(UID, rule));
            playing.set(audio, Map.of(UID, Set.of(player.newInstance(OWNER, 167))));
            refresh.invoke(audio);
            finish.invoke(audio, sampled, idle); // a reused identity must not accept a sample from before the switch
            finish.invoke(audio, candidates.get(audio), idle);
            assertTrue(host.working(UID, rule));
        } finally {
            live.set(null, previousHost);
            host.worker.removeCallbacksAndMessages(null);
            host.worker.getLooper().quitSafely();
        }
    }

    @Test public void readsFullMixerRowButDoesNotTreatAnActiveTrackAsIdle() {
        String mixer = """
             ## BEGIN thread dump
            Output thread 0x123, name AudioOut_D, tid 20, type 0 (MIXER):
              3 Tracks of which 0 are active
                Type     Id Active Client(pid/uid) Session Port Id S  Flags   Format Chn mask  SRate ST Usg CT  G db  L dB  R dB  VS dB  PortVol dB  PortMuted   Server FrmCnt  FrmRdy F Underruns  Flushed BitPerfect InternalMute   Latency
                  F1 S     55     no    4000/  10170      49      36 S  0x600 00000001 00000001  48000  1   d  4   -12    -6    -6  0           -6      false 000012FC   4860       0 f         0        0      false        false   21.00 t
                         63     no   12345/  10123     129      54 P  0x600 00000001 00000003  44100  3   1  0  -inf     0     0  0          -31      false 0014F0F3   2658      76 A     47975     3704      false        false   63.30 k
                         65     no   12345/  10123     145      56 A  0x209 00000001 00000003  44100  3   1  0   -31     0     0  0          -31      false 00131C58   2658       0 f     23036     1364      false        false   54.28 k
             ## BEGIN setParameters dump
            """;
        var tracks = BackgroundPlaybackAccess.parseTracks(mixer);
        assertEquals(Map.of(TRACK, "00131C58"), BackgroundPlaybackAccess.inactiveFrames(Set.of(OWNER), tracks));
        var playing = BackgroundPlaybackAccess.parseTracks(mixer.replace("65     no", "65    yes"));
        assertTrue(BackgroundPlaybackAccess.inactiveFrames(Set.of(OWNER), playing).isEmpty());
    }

    private static Class<?> nested(Class<?> owner, String name) throws ClassNotFoundException {
        return Class.forName(owner.getName() + "$" + name);
    }

    private static Field field(Class<?> owner, String name) throws Exception {
        Field field = owner.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    private static Method method(String name, Class<?>... parameters) throws Exception {
        Method method = BackgroundPlaybackAccess.class.getDeclaredMethod(name, parameters);
        method.setAccessible(true);
        return method;
    }
}
