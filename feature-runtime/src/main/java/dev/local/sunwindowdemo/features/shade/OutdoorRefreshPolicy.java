package dev.local.sunwindowdemo.features.shade;

/** Computes the module's vote from the current display and a sample in the selected unit. */
final class OutdoorRefreshPolicy {
    enum Trigger { MANUAL, BRIGHTNESS, LIGHT }

    private OutdoorRefreshPolicy() {}

    static boolean vote(boolean enabled, boolean screenOn, boolean modeAvailable, Trigger trigger,
            float sample, int threshold, boolean wasActive) {
        if (!enabled || !screenOn || !modeAvailable) return false;
        if (trigger == Trigger.MANUAL) return true;
        if (!Float.isFinite(sample) || sample < 0f) return false;
        float boundary = !wasActive ? threshold : switch (trigger) {
            case BRIGHTNESS -> Math.max(1, threshold - 3);
            case LIGHT -> threshold * 0.85f;
            case MANUAL -> threshold;
        };
        return sample >= boundary;
    }
}
