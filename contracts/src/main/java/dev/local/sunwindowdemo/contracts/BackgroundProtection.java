package dev.local.sunwindowdemo.contracts;

import dev.local.sunwindowdemo.foundation.Operation;
import java.util.Set;

/** Local system_server snapshots only. A lease covers one publisher's complete set of sessions. */
public interface BackgroundProtection extends Operation {
    enum Eligibility { UNKNOWN, DENIED, ALLOWED }
    BackgroundProtection UNAVAILABLE = new BackgroundProtection() {
        @Override public Eligibility parking(int uid) { return Eligibility.UNKNOWN; }
        @Override public boolean protectsFromCleanup(int uid) { return false; }
        @Override public void replace(Set<Integer> owners) {}
        @Override public void close() {}
    };
    Eligibility parking(int uid);
    boolean protectsFromCleanup(int uid);
    void replace(Set<Integer> owners);
}
