package dev.local.sunwindowdemo.features.background;

import java.util.Map;
import java.util.Set;

public final class BackgroundPolicy {
    public enum Mode { SMART, ALLOW, DENY }
    public enum Action { ALLOW, FREEZE }
    public record AppRule(Mode mode, Action batch, Map<String, Action> actions,
                          boolean protectPlayback, boolean keepActive, boolean legacyProtectMain,
                          boolean autostart, Set<String> retainedProcesses) {
        public AppRule {
            actions = Map.copyOf(actions);
            retainedProcesses = Set.copyOf(retainedProcesses);
        }

        public boolean protectsProcess(String process, String main) {
            return retainedProcesses.contains(process) || legacyProtectMain && process.equals(main);
        }

        public boolean playbackProtected() { return mode != Mode.DENY || protectPlayback; }
    }

    public record Settings(boolean enabled, boolean autostartEnabled, Map<String, AppRule> rules, boolean debug) {
        public Settings(boolean enabled, boolean autostartEnabled, Map<String, AppRule> rules) {
            this(enabled, autostartEnabled, rules, false);
        }
        public Settings { rules = Map.copyOf(rules); }

        boolean managesAutostart() { return enabled && autostartEnabled; }

        public AppRule rule(String pkg) {
            return rules.getOrDefault(pkg, defaultPlaybackProtection(pkg, debug) ? STANDARD : DOUYIN_TEST);
        }
    }

    private static final String QQ = "com.tencent.mobileqq";
    private static final String WECHAT = "com.tencent.mm";
    private static final String DOUYIN = "com.ss.android.ugc.aweme";
    private static final AppRule STANDARD = new AppRule(Mode.SMART, null, Map.of(), true, false, false, false, Set.of());
    private static final AppRule DOUYIN_TEST = new AppRule(Mode.SMART, null, Map.of(), false, false, false, false, Set.of());

    private BackgroundPolicy() {}

    static boolean recent(long change, long now) {
        return change > now || change != 0 && now - change < 10_000;
    }

    static boolean exemptAssociation(AppRule source, AppRule target) {
        return source.keepActive() || target.keepActive() || source.mode() == Mode.ALLOW || target.mode() == Mode.ALLOW;
    }

    static boolean reviewPlayback(Settings settings, String pkg, boolean wakeLockConfigured) {
        if (wakeLockConfigured) return true;
        if (!settings.enabled()) return false;
        AppRule rule = settings.rule(pkg);
        return rule.playbackProtected()
                && (rule.batch() == Action.FREEZE || rule.actions().containsValue(Action.FREEZE)
                    || (rule.batch() == null && rule.mode() != Mode.ALLOW));
    }

    public static Mode storedMode(String name) {
        return switch (name) {
            case "SMART", "DEFAULT", "STRICT" -> Mode.SMART;
            case "ALLOW", "SYSTEM" -> Mode.ALLOW;
            case "DENY" -> Mode.DENY;
            default -> null;
        };
    }

    public static boolean supportsPlaybackOverride(String pkg) { return DOUYIN.equals(pkg); }

    static boolean defaultPlaybackProtection(String pkg, boolean debug) { return !debug || !supportsPlaybackOverride(pkg); }

    static boolean messageProcess(String pkg, String process, String main) {
        return (QQ.equals(pkg) || WECHAT.equals(pkg)) && (process.equals(main)
            || process.equals(QQ.equals(pkg) ? QQ + ":MSF" : WECHAT + ":push"));
    }

    static boolean keepRunning(AppRule rule, String pkg, String process, String main) {
        return rule.keepActive() && (process.equals(main) || messageProcess(pkg, process, main));
    }

    /** Remain cached/freezable and killable; only improve the selected process's cached rank. */
    static int backgroundAdj(AppRule rule, String process, String main, int nativeAdj) {
        return rule.protectsProcess(process, main) && nativeAdj >= 900 && nativeAdj <= 999
            ? 900 : nativeAdj;
    }

    static boolean inheritsSmart(AppRule rule, String process) {
        return rule.mode() == Mode.SMART && rule.batch() == null && !rule.actions().containsKey(process);
    }

    public static Action action(AppRule rule, String pkg, String process, String main) {
        return action(rule, pkg, process, main, false);
    }

    static Action action(AppRule rule, String pkg, String process, String main, boolean idleExempt) {
        if (keepRunning(rule, pkg, process, main)) return Action.ALLOW;
        Action override = rule.actions().get(process);
        if (override != null) return override;
        if (rule.batch() != null) return rule.batch();
        if (rule.mode() == Mode.ALLOW) return null;
        // ponytail: keep the narrow message exception until equivalent network wake is verified on-device.
        return rule.mode() == Mode.SMART && (idleExempt || messageProcess(pkg, process, main))
            ? Action.ALLOW : Action.FREEZE;
    }

    record Decision(Action action, boolean message, boolean runningWork, Mode mode,
                    boolean keepActive, boolean inheritsSmart) {
        boolean keepRunnable() { return runningWork || action == Action.ALLOW; }
        boolean useV2() { return !inheritsSmart && action == Action.FREEZE && !runningWork; }
        boolean retainInCache() { return message || keepActive; }
    }

    static Decision decision(AppRule rule, String pkg, String process, String main, boolean idleExempt,
                             boolean work, boolean visible, boolean foreground) {
        Action action = action(rule, pkg, process, main, idleExempt);
        if (action == null && !work && !visible) return null;
        boolean smart = inheritsSmart(rule, process);
        if (foreground) return new Decision(Action.ALLOW, false, true, rule.mode(), false, smart);
        if (action == null && !work) return null;
        boolean message = rule.mode() == Mode.SMART && action == Action.ALLOW && messageProcess(pkg, process, main);
        return new Decision(action, message, work, rule.mode(), keepRunning(rule, pkg, process, main), smart);
    }
}
