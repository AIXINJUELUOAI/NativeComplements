package dev.local.sunwindowdemo.features.background;

import java.util.LinkedHashMap;

/** Counts actual authenticator binds, never cached token reads or account contents. */
final class BackgroundAccountPolicy {
    private static final long WINDOW_MS = 60_000;
    private static final int ALLOWED_BINDS = 3, MAX_KEYS = 256;
    private record Key(int source, int target, String route) {}
    private record Window(long since, long generation, int count) {}
    private final LinkedHashMap<Key, Window> windows = new LinkedHashMap<>();

    enum Result { ALLOWED_ACCOUNT_VISIBLE, ALLOWED_NATIVE, BLOCKED_OFF, BLOCKED_ACCOUNT_RATE }

    Result decide(int source, int target, String route, boolean sourceVisible,
                  long sourceChange, long targetChange, long now) {
        if (BackgroundPolicy.recent(targetChange, now)) return Result.ALLOWED_NATIVE;
        boolean self = source == target;
        if ("ACCOUNT_ADD".equals(route) && sourceVisible) return Result.ALLOWED_ACCOUNT_VISIBLE;
        if (!restrictable(route, false, sourceVisible, self)) return Result.ALLOWED_NATIVE;
        // A cross-app feature probe can bind an authenticator without starting any UI.
        if (!self && "ACCOUNT_FEATURES".equals(route)) return Result.BLOCKED_OFF;
        if (BackgroundPolicy.recent(sourceChange, now)) return Result.ALLOWED_NATIVE;
        if ("ACCOUNT_ADD".equals(route)) return Result.BLOCKED_OFF;
        return exhausted(source, target, route, Math.max(sourceChange, targetChange), now)
                ? Result.BLOCKED_ACCOUNT_RATE : Result.ALLOWED_NATIVE;
    }

    static boolean restrictable(String route, boolean expectsUi, boolean sourceVisible, boolean self) {
        if (expectsUi) return false;
        if ("ACCOUNT_FEATURES".equals(route)) return !sourceVisible || !self;
        // No Activity argument does not prove no login UI: foreground callers may handle the returned Intent.
        if ("ACCOUNT_ADD".equals(route)) return !sourceVisible && !self;
        return "ACCOUNT_TOKEN".equals(route) && !sourceVisible;
    }

    synchronized boolean exhausted(int source, int target, String route, long generation, long now) {
        windows.entrySet().removeIf(entry -> now < entry.getValue().since
            || now - entry.getValue().since >= WINDOW_MS);
        Key key = new Key(source, target, route);
        Window old = windows.get(key);
        int count = old == null || old.generation != generation ? 0 : old.count;
        long since = count == 0 ? now : old.since;
        windows.put(key, new Window(since, generation, Math.min(ALLOWED_BINDS + 1, count + 1)));
        if (windows.size() > MAX_KEYS) windows.remove(windows.keySet().iterator().next());
        return count >= ALLOWED_BINDS;
    }
}
