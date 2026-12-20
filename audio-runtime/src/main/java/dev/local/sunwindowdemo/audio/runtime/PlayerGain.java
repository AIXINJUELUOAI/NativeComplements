package dev.local.sunwindowdemo.audio.runtime;

import dev.local.sunwindowdemo.audio.internal.GainState;
import dev.local.sunwindowdemo.contracts.GainPort;

/** Serialize only writes to this player. An exception leaves the previous state intact. */
public final class PlayerGain {
    private final GainState state = new GainState();

    public synchronized <T> T external(float value, GainPort<T> write) throws Throwable {
        T result = write.run(state.external(value));
        state.commitBase(value);
        return result;
    }
    public synchronized void mute(boolean value, GainPort<?> write) throws Throwable {
        if (!state.changeMute(value)) return;
        write.run(state.mute(value));
        state.commitMute(value);
    }
    public synchronized void gain(float value, GainPort<?> write) throws Throwable {
        if (!Float.isFinite(value) || value < 0f || value > 1f) throw new IllegalArgumentException("Gain");
        if (!state.changeGain(value)) return;
        write.run(state.gain(value));
        state.commitGain(value);
    }
    public synchronized void release() { state.release(); }
}
