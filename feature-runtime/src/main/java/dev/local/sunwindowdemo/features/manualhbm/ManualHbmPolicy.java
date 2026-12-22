package dev.local.sunwindowdemo.features.manualhbm;

/** The manual override is a bounded session; native automatic HBM is independent. */
final class ManualHbmPolicy {
    enum Availability { UNAVAILABLE, AUTO, PROTECTED, OFF }

    static final long SESSION_MS = 10 * 60_000L;

    private ManualHbmPolicy() {}

    static Availability availability(boolean nativeAllowed,
            boolean interactive, boolean powerSave, boolean thermalProtected, int batteryPercent) {
        return nativeAllowed && interactive && !powerSave && !thermalProtected && batteryPercent >= 10
                && batteryPercent <= 100 ? Availability.OFF : Availability.PROTECTED;
    }

    static boolean active(long expiresAt, long elapsedMs) { return expiresAt > elapsedMs; }
}
