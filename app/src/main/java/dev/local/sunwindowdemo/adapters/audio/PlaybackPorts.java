package dev.local.sunwindowdemo;

import android.media.AudioAttributes;
import android.media.AudioPlaybackConfiguration;
import dev.local.sunwindowdemo.foundation.Operation;

/** Native handles live only in system_server. Each client sees only its own write operation. */
interface PlaybackPorts {
    /** Stable for one observed birth. A later player may have the same UID and interface ID. */
    interface WindowPlayer {
        int uid();
        void mute(boolean value) throws Throwable;
    }
    interface Mute extends PlaybackPorts {
        Operation onWindowPlayer(Runnable listener);
        WindowPlayer windowPlayer(AudioPlaybackConfiguration config) throws Exception;
    }
    interface AppPlayer {
        int uid();
        AudioAttributes attributes();
        void gain(float value) throws Throwable;
    }
    interface Volume extends PlaybackPorts {
        Operation onAppPlayer(Runnable listener);
        AppPlayer appPlayer(AudioPlaybackConfiguration config) throws Exception;
        int clientUid(AudioPlaybackConfiguration config) throws Exception;
        boolean isAAudio(AudioPlaybackConfiguration config) throws Exception;
    }
}
