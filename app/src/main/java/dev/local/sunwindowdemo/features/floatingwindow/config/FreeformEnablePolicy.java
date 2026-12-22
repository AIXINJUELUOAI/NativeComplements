package dev.local.sunwindowdemo;

/** Manager-side enable diagnostics, advisory after user confirmation. No settings writes or text parsing. */
public final class FreeformEnablePolicy {
    private FreeformEnablePolicy() {}
    public enum Decision { ALLOWED, SETTING_REQUIRED, SETTING_UNKNOWN, BACKEND_UNKNOWN, PREFLIGHT_FAILED, RUNTIME_UNAVAILABLE, OWNERSHIP_CONFLICT }
    public record Capability(boolean known, boolean multiWindow, boolean freeform, boolean preflightReady, boolean ownershipConflict) {}
    public static Decision evaluate(Integer globalSetting, Capability capability) {
        return evaluate(globalSetting, false, capability);
    }
    public static Decision evaluate(Integer globalSetting, boolean systemFeature, Capability capability) {
        if (capability != null && capability.ownershipConflict()) return Decision.OWNERSHIP_CONFLICT;
        boolean locallyConfigured = systemFeature || Integer.valueOf(1).equals(globalSetting);
        if (capability != null && capability.known()) {
            if (!capability.preflightReady()) return Decision.PREFLIGHT_FAILED;
            if (capability.multiWindow() && capability.freeform()) return Decision.ALLOWED;
            if (!locallyConfigured) return globalSetting == null ? Decision.SETTING_UNKNOWN : Decision.SETTING_REQUIRED;
            return Decision.RUNTIME_UNAVAILABLE;
        }
        if (!locallyConfigured) return globalSetting == null ? Decision.SETTING_UNKNOWN : Decision.SETTING_REQUIRED;
        return Decision.BACKEND_UNKNOWN;
    }
    public static boolean matchesStatus(int senderUid, int protocol, String event, String expected, String received,
                                        long requestedAt, long now, long timeout) {
        return senderUid == 1000 && protocol == 16 && "STATUS".equals(event) && expected != null
                && expected.equals(received) && now >= requestedAt && now - requestedAt <= timeout;
    }
}
