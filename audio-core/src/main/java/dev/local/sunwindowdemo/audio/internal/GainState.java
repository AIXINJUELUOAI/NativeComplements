package dev.local.sunwindowdemo.audio.internal;

/** One observed AAudio player, starting at birth. Only the native caller owns the base. */
public final class GainState {
    private float base = 1f;
    private float multiplier = 1f;
    private boolean muted, released;

    public boolean changeMute(boolean value) { return !released && muted != value; }
    public boolean changeGain(float value) { return !released && multiplier != value; }
    public float external(float value) { return released ? value : muted ? 0f : value * multiplier; }
    public float mute(boolean value) { return value ? 0f : base * multiplier; }
    public float gain(float value) { return muted ? 0f : base * value; }
    public void commitBase(float value) { base = value; }
    public void commitMute(boolean value) { muted = value; }
    public void commitGain(float value) { multiplier = value; }
    public void release() { released = true; }
}
