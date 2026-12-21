package dev.local.sunwindowdemo.features.desktop;

/** One native touch owner. Coordinates are physical pixels and timestamps are uptime milliseconds. */
public final class DoubleTapGesture {
    public enum Action { DOWN, UP, MOVE, CANCEL }

    private long down = -1, previousUp = -1;
    private float x, y, previousX, previousY;

    public void reset() {
        down = previousUp = -1;
    }

    public boolean event(Action action, long time, float px, float py, boolean eligible,
            int touchSlop, int doubleSlop, int timeout, int longPress) {
        if (!eligible || action == Action.CANCEL || !Float.isFinite(px) || !Float.isFinite(py)) {
            reset();
            return false;
        }
        if (action == Action.DOWN) {
            down = time;
            x = px;
            y = py;
            return false;
        }
        if (down < 0) return false;
        if (time < down || time - down >= longPress || distance(px - x, py - y) > touchSlop * touchSlop) {
            reset();
            return false;
        }
        if (action != Action.UP) return false;

        boolean doubleTap = previousUp >= 0 && down >= previousUp && down - previousUp <= timeout
                && distance(px - previousX, py - previousY) <= doubleSlop * doubleSlop;
        down = -1;
        if (doubleTap) {
            reset();
            return true;
        }
        previousUp = time;
        previousX = px;
        previousY = py;
        return false;
    }

    private static float distance(float x, float y) { return x * x + y * y; }
}
