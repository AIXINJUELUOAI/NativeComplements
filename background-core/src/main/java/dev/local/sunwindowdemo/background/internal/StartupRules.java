package dev.local.sunwindowdemo.background.internal;

/** Decisions based on verified request, app setting and stop facts. */
public final class StartupRules {
    public enum Setting { UNMANAGED, DISABLED, ENABLED }
    public enum Request { BACKGROUND, ACTIVE_SESSION, INTERACTION, UNKNOWN }
    public enum Admission { NATIVE, ALLOW, DENY }
    public enum TaskRemoval { NATIVE, STOP_PACKAGE, RETAIN }

    private StartupRules() {}

    public static Admission admit(Setting setting, Request request, boolean stopped, boolean stopsKnown) {
        if (setting == Setting.UNMANAGED || request == Request.UNKNOWN || request == Request.INTERACTION) {
            return Admission.NATIVE;
        }
        if (stopped) return Admission.DENY;
        if (request == Request.ACTIVE_SESSION) return Admission.NATIVE;
        if (setting == Setting.DISABLED) return Admission.DENY;
        return stopsKnown ? Admission.ALLOW : Admission.NATIVE;
    }

    public static boolean retain(Setting setting, boolean stopped, boolean stopsKnown) {
        return setting == Setting.ENABLED && stopsKnown && !stopped;
    }

    public static TaskRemoval removeTask(Setting setting, boolean userRemoved, boolean stopped, boolean stopsKnown) {
        if (setting == Setting.DISABLED && userRemoved) return TaskRemoval.STOP_PACKAGE;
        return retain(setting, stopped, stopsKnown) ? TaskRemoval.RETAIN : TaskRemoval.NATIVE;
    }
}
