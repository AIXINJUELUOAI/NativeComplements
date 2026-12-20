package dev.local.sunwindowdemo.contracts;

/** Screen-pixel coordinates shared by the two drag-to-dismiss surfaces. */
public final class HitTest {
    private HitTest() {}
    public static boolean circle(int left, int top, int right, int bottom, float x, float y, float factor) {
        if (right <= left || bottom <= top || !Float.isFinite(x) || !Float.isFinite(y)
                || !Float.isFinite(factor) || factor <= 0) return false;
        double width = (double) right - left, height = (double) bottom - top;
        double radius = Math.min(width, height) * .5 * factor;
        double dx = x - (left + width / 2), dy = y - (top + height / 2);
        return dx * dx + dy * dy <= radius * radius;
    }
}
