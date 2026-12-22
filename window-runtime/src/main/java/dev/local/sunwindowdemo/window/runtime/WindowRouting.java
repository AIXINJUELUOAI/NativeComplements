package dev.local.sunwindowdemo.window.runtime;

import dev.local.sunwindowdemo.window.internal.RoutingPolicy;

/** Same-stack queries; no callbacks, system access or scheduling under the WM lock. */
public final class WindowRouting {
    private WindowRouting() {}

    /** Only public action, MIME and scheme values cross this boundary. No URI, payload or grants. */
    public static boolean sendsContent(String action) {
        return "android.intent.action.SEND".equals(action) || "android.intent.action.SEND_MULTIPLE".equals(action);
    }

    public static boolean installer(String action, String mime) {
        // Sending an APK as a file does not grant permission to route an installer.
        return !sendsContent(action) && ("application/vnd.android.package-archive".equalsIgnoreCase(mime)
                || "android.intent.action.INSTALL_PACKAGE".equals(action)
                || "android.content.pm.action.CONFIRM_INSTALL".equals(action));
    }

    public static boolean fullscreen(String action, String mime) {
        if (installer(action, mime)) return true;
        if (action == null) return false;
        return action.startsWith("android.settings.") || switch (action) {
            case "android.content.pm.action.REQUEST_PERMISSIONS",
                 "android.app.action.CONFIRM_DEVICE_CREDENTIAL", "android.app.action.CONFIRM_DEVICE_CREDENTIAL_WITH_USER",
                 "android.intent.action.OPEN_DOCUMENT", "android.intent.action.OPEN_DOCUMENT_TREE",
                 "android.intent.action.CREATE_DOCUMENT", "android.intent.action.GET_CONTENT",
                 "android.intent.action.PICK", "android.intent.action.PICK_ACTIVITY",
                 "android.provider.action.PICK_IMAGES" -> true;
            default -> false;
        };
    }

    public static boolean eligible(String action, String mime, boolean home, String scheme) {
        if (home || fullscreen(action, mime) || "tel".equalsIgnoreCase(scheme) || "voicemail".equalsIgnoreCase(scheme))
            return false;
        return action == null || switch (action) {
            case "android.intent.action.CHOOSER", "android.intent.action.DIAL", "android.intent.action.CALL",
                 "android.intent.action.CALL_EMERGENCY", "android.intent.action.CALL_PRIVILEGED",
                 "android.intent.action.UNINSTALL_PACKAGE" -> false;
            default -> true;
        };
    }

    public static boolean target(boolean excluded, boolean allowed, boolean reserved, boolean sameUser) {
        return RoutingPolicy.eligibleTarget(excluded, allowed, reserved, sameUser);
    }
    public static boolean source(boolean chooser, int uid, boolean reserved) {
        return RoutingPolicy.eligibleSource(chooser, uid, reserved);
    }
    public static boolean share(boolean eligible, boolean clearsTask, String target, String source) {
        return target != null && RoutingPolicy.share(eligible, clearsTask, target.equals(source));
    }
    public static boolean park(boolean enabled, boolean keepAwake, boolean recovering, boolean starting,
                               boolean edgeHidden, String frame, boolean moving, boolean entering,
                               boolean restoring, boolean closing, boolean fullTransition, boolean parked, int user) {
        return RoutingPolicy.park(enabled, keepAwake, recovering || starting, edgeHidden, "mini".equals(frame),
                moving || entering || restoring || closing || fullTransition, parked, user);
    }
}
