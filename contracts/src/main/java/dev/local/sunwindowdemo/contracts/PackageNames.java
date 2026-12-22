package dev.local.sunwindowdemo.contracts;

import java.util.regex.Pattern;

/** Syntax for package keys in settings and host messages. Identity still requires a UID check. */
public final class PackageNames {
    private static final Pattern NAME = Pattern.compile("[A-Za-z][A-Za-z0-9_]*(?:\\.[A-Za-z0-9_]+)++");
    private PackageNames() {}
    public static boolean valid(String value) {
        return value != null && value.length() <= 240 && platformName(value);
    }
    /** Existing task journals and protocol 16 do not impose the manager's 240-character limit. */
    public static boolean platformName(String value) { return value != null && NAME.matcher(value).matches(); }
}
