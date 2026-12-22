package dev.local.sunwindowdemo.window.runtime;

/** Time since the first confirmed absence. Reappearance starts a new observation period. */
public final class CleanupGrace {
    public static final long GRACE_MS = 5 * 60_000L;
    private long absentSince = -1;

    public void observe(boolean present, long now) {
        if (present) absentSince = -1;
        else if (absentSince < 0) absentSince = now;
    }
    public long absentSince() { return absentSince; }
    public boolean protectedAt(long now) {
        return absentSince < 0 || now < absentSince || now - absentSince < GRACE_MS;
    }
}
