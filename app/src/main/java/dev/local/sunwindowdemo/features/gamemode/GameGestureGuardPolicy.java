package dev.local.sunwindowdemo.features.gamemode;

/** Pure value-rule state machine for triple-swipe game gesture protection. No Android dependencies. */
public final class GameGestureGuardPolicy {
    public enum Edge { LEFT_BACK, RIGHT_BACK, BOTTOM_NAV, TOP_BAR }

    public static final int REQUIRED_SWIPES = 3;
    public static final long WINDOW_MS = 2500L;
    public static final long MAX_SWIPE_DURATION_MS = 1000L;
    public static final long TRANSIENT_GRACE_MS = 2500L;

    public static final int ACTION_DOWN = 0;
    public static final int ACTION_UP = 1;
    public static final int ACTION_MOVE = 2;
    public static final int ACTION_CANCEL = 3;
    public static final int ACTION_POINTER_DOWN = 5;

    private static final int EDGE_COUNT = Edge.values().length;
    private final int[] streak = new int[EDGE_COUNT];
    private final long[] lastSwipeAt = new long[EDGE_COUNT];
    private final long[] graceUntil = new long[EDGE_COUNT];

    private boolean streamActive;
    private int streamDevice;
    private long streamDownTime;
    private Edge streamEdge;
    private boolean streamAllowed;
    private boolean streamCounted;
    private boolean streamMultiTouch;
    private float startX;
    private float startY;
    private float streamThreshold;

    /**
     * Evaluates one touchscreen event in a system gesture consumer.
     *
     * @return {@code true} if the consumer MUST suppress this event (never pilfering pointers or
     *         sending ACTION_CANCEL to the game); {@code false} to pass through natively.
     */
    public synchronized boolean onTouch(Edge edge, int actionMasked, int deviceId, long downTime,
                                        long eventTime, int pointerCount, boolean fingerTouchscreen,
                                        float x, float y, float touchSlop, float swipeThreshold) {
        if (actionMasked == ACTION_DOWN) {
            clearStream();
            if (edge == null || !fingerTouchscreen || pointerCount != 1) return false;
            float threshold = Float.isFinite(swipeThreshold) && swipeThreshold > 0f
                    ? swipeThreshold : Math.max(1f, touchSlop);
            int idx = edge.ordinal();
            boolean inGrace = graceUntil[idx] > eventTime;
            if (!inGrace && streak[idx] > 0 && eventTime - lastSwipeAt[idx] > WINDOW_MS) {
                streak[idx] = 0;
            }
            boolean allow = inGrace || streak[idx] >= REQUIRED_SWIPES - 1;
            streamActive = true;
            streamDevice = deviceId;
            streamDownTime = downTime;
            streamEdge = edge;
            streamAllowed = allow;
            streamCounted = false;
            streamMultiTouch = false;
            startX = x;
            startY = y;
            streamThreshold = threshold;
            return !allow;
        }

        if (!streamActive || streamDevice != deviceId || streamDownTime != downTime) {
            return false;
        }

        if (actionMasked == ACTION_POINTER_DOWN || pointerCount > 1) {
            streamMultiTouch = true;
        } else if (actionMasked == ACTION_MOVE && !streamCounted && !streamMultiTouch
                && pointerCount == 1 && eventTime >= downTime
                && eventTime - downTime <= MAX_SWIPE_DURATION_MS) {
            if (qualifies(streamEdge, x - startX, y - startY, streamThreshold)) {
                streamCounted = true;
                if (!streamAllowed) {
                    recordSwipe(streamEdge, eventTime);
                }
            }
        }

        boolean suppress = !streamAllowed;
        if (actionMasked == ACTION_UP || actionMasked == ACTION_CANCEL) {
            if (streamAllowed && streamCounted) {
                int idx = streamEdge.ordinal();
                streak[idx] = 0;
                if (streamEdge == Edge.TOP_BAR || streamEdge == Edge.BOTTOM_NAV) {
                    graceUntil[idx] = eventTime + TRANSIENT_GRACE_MS;
                }
            }
            clearStream();
        }
        return suppress;
    }

    /**
     * Evaluates a discrete edge swipe callback such as {@code DisplayPolicy.requestTransientBars}.
     *
     * @return {@code true} to block the callback; {@code false} to allow it natively.
     */
    public synchronized boolean shouldBlockCallback(Edge edge, long now) {
        if (edge == null) return false;
        int idx = edge.ordinal();
        if (graceUntil[idx] > now) return false;
        if (streak[idx] > 0 && now - lastSwipeAt[idx] > WINDOW_MS) {
            streak[idx] = 0;
        }
        int next = ++streak[idx];
        lastSwipeAt[idx] = now;
        if (next < REQUIRED_SWIPES) return true;
        streak[idx] = 0;
        if (edge == Edge.TOP_BAR || edge == Edge.BOTTOM_NAV) {
            graceUntil[idx] = now + TRANSIENT_GRACE_MS;
        }
        return false;
    }

    public synchronized void grantGrace(Edge edge, long now) {
        if (edge == null) return;
        int idx = edge.ordinal();
        streak[idx] = 0;
        graceUntil[idx] = Math.max(graceUntil[idx], now + TRANSIENT_GRACE_MS);
    }

    public synchronized void reset() {
        for (int i = 0; i < EDGE_COUNT; i++) {
            streak[i] = 0;
            lastSwipeAt[i] = 0L;
            graceUntil[i] = 0L;
        }
        clearStream();
    }

    private void recordSwipe(Edge edge, long eventTime) {
        int idx = edge.ordinal();
        if (streak[idx] > 0 && eventTime - lastSwipeAt[idx] > WINDOW_MS) {
            streak[idx] = 0;
        }
        streak[idx]++;
        lastSwipeAt[idx] = eventTime;
    }

    private void clearStream() {
        streamActive = false;
        streamEdge = null;
        streamAllowed = false;
        streamCounted = false;
        streamMultiTouch = false;
    }

    private static boolean qualifies(Edge edge, float dx, float dy, float threshold) {
        if (edge == null || !Float.isFinite(dx) || !Float.isFinite(dy)) return false;
        float absDx = Math.abs(dx);
        float absDy = Math.abs(dy);
        return switch (edge) {
            case LEFT_BACK -> dx >= threshold && dx > absDy;
            case RIGHT_BACK -> -dx >= threshold && -dx > absDy;
            case BOTTOM_NAV -> (-dy >= threshold && -dy > absDx * 0.5f)
                    || (absDx >= threshold && absDx > absDy);
            case TOP_BAR -> dy >= threshold && dy > absDx;
        };
    }
}
