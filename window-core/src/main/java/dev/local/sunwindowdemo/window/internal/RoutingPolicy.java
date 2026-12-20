package dev.local.sunwindowdemo.window.internal;

/** Staged admission; the host can short-circuit before reading more expensive native facts. */
public final class RoutingPolicy {
    private RoutingPolicy() {}

    public static boolean eligibleTarget(boolean excluded, boolean allowed, boolean reserved, boolean sameUser) {
        return !excluded && allowed && !reserved && sameUser;
    }
    public static boolean eligibleSource(boolean chooser, int uid, boolean reserved) {
        return chooser || uid >= 10000 && !reserved;
    }
    public static boolean share(boolean eligible, boolean clearsTask, boolean samePackage) {
        return eligible && !clearsTask && !samePackage;
    }
    public static boolean park(boolean enabled, boolean keepAwake, boolean pending, boolean edgeHidden,
                               boolean mini, boolean changing, boolean parked, int user) {
        return enabled && !keepAwake && !pending && edgeHidden && mini && !changing && !parked && user == 0;
    }
}
