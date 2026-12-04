package dev.local.sunwindowdemo.features.navbar;

/** Ignores brief luminance reversals and blends from the currently displayed color. */
final class NavbarColorTransition {
    private static final long STABLE_MS = 150, BLEND_MS = 180;
    private int current, from, target, candidate;
    private long candidateSince, blendSince;
    private boolean pending, blending;

    NavbarColorTransition(int initial) {
        current = from = target = candidate = initial;
    }

    void offer(int color, long now) {
        value(now);
        if (color == target) {
            pending = false;
        } else if (!pending || candidate != color) {
            candidate = color;
            candidateSince = now;
            pending = true;
        }
    }

    int value(long now) {
        if (blending) {
            float fraction = Math.max(0f, Math.min(1f, (now - blendSince) / (float) BLEND_MS));
            float eased = fraction * fraction * (3f - 2f * fraction);
            current = 0;
            for (int shift = 0; shift <= 24; shift += 8) {
                int start = (from >>> shift) & 255, end = (target >>> shift) & 255;
                current |= Math.round(start + (end - start) * eased) << shift;
            }
            blending = fraction < 1f;
        }
        if (pending && now - candidateSince >= STABLE_MS) {
            from = current;
            target = candidate;
            blendSince = now;
            pending = false;
            blending = from != target;
        }
        return current;
    }

    boolean isRunning() { return pending || blending; }
}
