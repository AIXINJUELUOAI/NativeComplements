package dev.local.sunwindowdemo;

import java.util.regex.Pattern;

/** Shared Android transport constants. Validation of the caller and lease remains at each receiver. */
final class HostProtocol {
    private HostProtocol() {}
    static final String SYSTEM_UI = "com.android.systemui";
    static final String COMMAND = dev.local.sunwindowdemo.core.ModuleIdentity.CURRENT.packageName() + ".COMMAND";
    static final int VERSION = 16;
    private static final Pattern TOKEN = Pattern.compile("sunwindow5:[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}");
    static boolean validToken(String value) { return value != null && TOKEN.matcher(value).matches(); }
}
