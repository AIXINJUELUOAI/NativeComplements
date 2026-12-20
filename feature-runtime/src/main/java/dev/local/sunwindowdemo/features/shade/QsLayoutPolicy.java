package dev.local.sunwindowdemo.features.shade;

/** Stateless layout decisions shared by both Compose signatures. */
final class QsLayoutPolicy {
    private QsLayoutPolicy() {}

    static boolean bottom(int placement, int visibility) { return placement != 0 && visibility == 1; }
    static boolean nativeSlots(boolean media, int visibility, int shortcut) {
        return !media && visibility == 0 && shortcut == 0;
    }
    static boolean compactBrightness(int visibility, boolean available) { return visibility == 1 && available; }
    static boolean compactMedia(int preference, boolean enabled) { return preference != 0 && enabled; }

    static boolean slotBrightness(int visibility, boolean compact, int nativeVisibility) {
        return visibility == 1 || visibility == 0 && (compact ? nativeVisibility == 2 : nativeVisibility != 0);
    }

    static long labelSize(long encoded, int scale) {
        float size = Float.intBitsToFloat((int) encoded);
        long unit = encoded >>> 32;
        if ((unit != 1 && unit != 2) || !Float.isFinite(size) || size <= 0 || scale <= 0) return encoded;
        float resized = size * scale / 100f;
        if (!Float.isFinite(resized)) return encoded;
        return (unit << 32) | Integer.toUnsignedLong(Float.floatToRawIntBits(resized));
    }
}
