package dev.local.sunwindowdemo.features.background;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.AudioPlaybackConfiguration;
import java.util.HashSet;
import java.util.List;

/** Native playback state for wake-lock budgeting and window parking. */
final class BackgroundPlaybackAccess {
    private BackgroundPlaybackAccess() {}

    static void connect(Context context, BackgroundHost host) throws ReflectiveOperationException {
        AudioManager audio = context.getSystemService(AudioManager.class);
        var uid = BackgroundHost.method(AudioPlaybackConfiguration.class, "getClientUid", int.class);
        var active = BackgroundHost.method(AudioPlaybackConfiguration.class, "isActive", boolean.class);
        var callback = new AudioManager.AudioPlaybackCallback() {
            @Override public void onPlaybackConfigChanged(List<AudioPlaybackConfiguration> configurations) {
                var playing = new HashSet<Integer>();
                try {
                    for (var player : configurations) {
                        if (!(Boolean) active.invoke(player)
                                || player.getAudioAttributes().getUsage() != AudioAttributes.USAGE_MEDIA) continue;
                        int owner = (Integer) uid.invoke(player);
                        if (owner >= 10000 && owner < 100000) playing.add(owner);
                    }
                    host.playback(playing);
                    host.playbackReady(true);
                } catch (ReflectiveOperationException | RuntimeException failure) {
                    host.playbackReady(false);
                    host.unavailable("PLAYBACK", failure);
                }
            }
        };
        audio.registerAudioPlaybackCallback(callback, host.worker);
        callback.onPlaybackConfigChanged(audio.getActivePlaybackConfigurations());
    }
}
