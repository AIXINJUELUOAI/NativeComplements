package dev.local.sunwindowdemo.features.background;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Bundle;
import android.os.Process;
import android.os.UserManager;
import android.provider.Settings.Global;
import dev.local.sunwindowdemo.core.ModuleIdentity;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import static dev.local.sunwindowdemo.features.background.BackgroundPolicy.*;

public final class BackgroundStore {
    public static final Uri URI = Uri.parse("content://" + ModuleIdentity.CURRENT.authority("background") + "/config");
    private static final String PREFS = "background_management";
    private static final String RULES = "rules";
    private static final String ENABLED = "enabled";
    private static final String PROTECT_PLAYBACK = "protect_playback";
    private static final String KEEP_ACTIVE = "keep_active";
    private static final String PROTECT_BACKGROUND = "protect_background"; // legacy default process only
    private static final String RETAINED_PROCESSES = "retained_processes";
    private static final String AUTOSTART_ENABLED = "autostart_enabled";
    private static final String AUTOSTART = "autostart";
    private static final String THANOX_BOOT = "startup_thanox_boot";
    static final Uri STARTUP_STATUS_URI = URI.buildUpon().appendPath("startup_status").build();
    static final String STARTUP_STATUS = "startup_status";
    static final String READ_STARTUP = "read_startup";
    static final String REPORT_STARTUP_STATUS = "report_startup_status";
    static final String SET_AUTOSTART = "set_autostart";
    static final String SET_PROFILE_AUTOSTART = "set_profile_autostart";
    static final String RESET_AUTOSTART = "reset_autostart";
    static final String STARTUP_INPUT_METHOD = "input_method";
    static final String STARTUP_USER_NAME = "user_name";
    static final String PROVIDER_SESSION = "provider_session";
    static final String STARTUP_PROFILES = "startup_profiles";
    static final String STARTUP_PROFILE_RULES = "startup_profile_rules";
    private static final String WAKE_LOCKS = "background_wake_locks";
    private static final String WAKE_LOCKS_ENABLED = "background_wake_locks_enabled";
    public static final WakeLockRule DEFAULT_WAKE_LOCK_RULE = new WakeLockRule(30, 15, 60);
    static final String OBSERVED = "observed:";
    static final int MAX_OBSERVED_PROCESSES = 64;

    private static boolean thanoxWithoutBootCount;
    private static boolean retryThanoxWrite;
    private static int lastBootCount = -1;

    private BackgroundStore() {}

    public static SharedPreferences prefs(Context context) {
        return context.createDeviceProtectedStorageContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public static boolean eligible(ApplicationInfo info) {
        return userInstalled(info) && !ModuleIdentity.FULL_PACKAGE.equals(info.packageName)
            && !ModuleIdentity.WINDOW_PACKAGE.equals(info.packageName);
    }

    static boolean startupEligible(PackageInfo pkg) {
        return pkg != null && pkg.sharedUserId == null && pkg.firstInstallTime > 0 && startupApp(pkg.applicationInfo);
    }

    static boolean startupApp(ApplicationInfo info) {
        int excluded = ApplicationInfo.FLAG_SYSTEM | ApplicationInfo.FLAG_UPDATED_SYSTEM_APP | ApplicationInfo.FLAG_PERSISTENT;
        return info != null && Process.isApplicationUid(info.uid) && (info.flags & excluded) == 0
                && !ModuleIdentity.FULL_PACKAGE.equals(info.packageName) && !ModuleIdentity.WINDOW_PACKAGE.equals(info.packageName);
    }

    static boolean startupEligible(Context context, String pkg) {
        if (pkg == null) return false;
        var pm = context.getPackageManager();
        try {
            var info = pm.getPackageInfo(pkg, PackageManager.MATCH_DIRECT_BOOT_AWARE | PackageManager.MATCH_DIRECT_BOOT_UNAWARE);
            if (!startupEligible(info) || !android.os.UserHandle.getUserHandleForUid(info.applicationInfo.uid)
                    .equals(Process.myUserHandle())) return false;
            String[] owners = pm.getPackagesForUid(info.applicationInfo.uid);
            return owners != null && owners.length == 1 && pkg.equals(owners[0]);
        } catch (PackageManager.NameNotFoundException absent) { return false; }
    }

    static boolean userInstalled(ApplicationInfo info) {
        int excluded = ApplicationInfo.FLAG_SYSTEM | ApplicationInfo.FLAG_UPDATED_SYSTEM_APP | ApplicationInfo.FLAG_PERSISTENT;
        return info != null && info.uid >= 10000 && info.uid < 100000 && (info.flags & excluded) == 0;
    }

    static Bundle read(Context context) {
        SharedPreferences prefs = prefs(context);
        Bundle bundle = new Bundle();
        bundle.putBoolean(ENABLED, prefs.getBoolean(ENABLED, false));
        bundle.putBoolean(AUTOSTART_ENABLED, prefs.getBoolean(AUTOSTART_ENABLED, false));
        bundle.putString(RULES, prefs.getString(RULES, "{}"));
        bundle.putString(WAKE_LOCKS, prefs.getString(WAKE_LOCKS, "{}"));
        bundle.putBoolean(WAKE_LOCKS_ENABLED, prefs.getBoolean(WAKE_LOCKS_ENABLED, true));
        return bundle;
    }

    static synchronized Bundle hostConfig(Context context) {
        var config = read(context);
        // An older host can still be loaded in system_server until the device restarts.
        config.remove(ENABLED);
        config.remove(AUTOSTART_ENABLED);
        return config;
    }

    static synchronized Bundle startupConfig(Context context) {
        var config = new Bundle();
        var prefs = prefs(context);
        config.putString(RULES, prefs.getString(RULES, "{}"));
        config.putString(STARTUP_PROFILE_RULES, prefs.getString(STARTUP_PROFILE_RULES, "{}"));
        return config;
    }

    public record WakeLockRule(int delaySeconds, int budgetSeconds, int periodSeconds) implements BackgroundWakeBudget.Rule {
        public WakeLockRule {
            if (delaySeconds < 0 || delaySeconds > 120 || periodSeconds < 30 || periodSeconds > 300
                    || budgetSeconds < 1 || budgetSeconds > 60 || budgetSeconds >= periodSeconds)
                throw new IllegalArgumentException("wake lock budget");
        }
    }

    public record WakeLockSettings(boolean enabled, Map<String, WakeLockRule> overrides, Set<String> exempt) {
        public WakeLockRule rule(String pkg) {
            return exempt.contains(pkg) ? null : overrides.getOrDefault(pkg, DEFAULT_WAKE_LOCK_RULE);
        }
    }

    public static WakeLockSettings wakeLockSettings(Context context) { return wakeLockSettings(read(context)); }

    static WakeLockSettings wakeLockSettings(Bundle bundle) {
        if (bundle == null) return new WakeLockSettings(false, Map.of(), Set.of());
        Map<String, WakeLockRule> rules = new HashMap<>();
        Set<String> exempt = new TreeSet<>();
        JSONObject saved = object(bundle.getString(WAKE_LOCKS));
        for (Iterator<String> keys = saved.keys(); keys.hasNext();) {
            String pkg = keys.next();
            if (Boolean.FALSE.equals(saved.opt(pkg))) {
                exempt.add(pkg);
                continue;
            }
            JSONObject entry = saved.optJSONObject(pkg);
            if (entry == null) continue;
            try {
                rules.put(pkg, new WakeLockRule(entry.optInt("delay", -1), entry.optInt("budget", -1),
                    entry.optInt("period", -1)));
            } catch (IllegalArgumentException invalid) { /* Ignore invalid entries. */ }
        }
        return new WakeLockSettings(bundle.getBoolean(WAKE_LOCKS_ENABLED, true), Map.copyOf(rules), Set.copyOf(exempt));
    }

    public static void wakeLocksEnabled(Context context, boolean enabled) {
        save(context, prefs(context).edit().putBoolean(WAKE_LOCKS_ENABLED, enabled));
    }

    public static void wakeLockRule(Context context, String pkg, WakeLockRule rule) {
        Object entry = Boolean.FALSE;
        if (DEFAULT_WAKE_LOCK_RULE.equals(rule)) entry = null;
        else if (rule != null) {
            try { entry = new JSONObject().put("delay", rule.delaySeconds()).put("budget", rule.budgetSeconds())
                .put("period", rule.periodSeconds()); }
            catch (JSONException invalid) { throw new IllegalArgumentException("wake lock budget", invalid); }
        }
        setAppOption(context, WAKE_LOCKS, pkg, entry);
    }

    private static synchronized void setAppOption(Context context, String key, String pkg, Object value) {
        JSONObject options = object(prefs(context).getString(key, "{}"));
        try { options.put(pkg, value); }
        catch (JSONException malformed) { throw new IllegalArgumentException("background option", malformed); }
        save(context, prefs(context).edit().putString(key, options.toString()));
    }

    public static Settings settings(Context context) { return settings(read(context)); }

    static Settings settings(Bundle bundle) {
        if (bundle == null) return new Settings(false, false, Map.of());
        Map<String, AppRule> rules = new HashMap<>();
        JSONObject json = object(bundle.getString(RULES));
        for (Iterator<String> i = json.keys(); i.hasNext();) {
            String pkg = i.next();
            JSONObject row = json.optJSONObject(pkg);
            if (row == null) continue;
            Mode mode = storedMode(row.optString("mode"));
            if (mode == null) mode = Mode.SMART;
            Action batch = value(Action.class, row.optString("batch"), null);
            Map<String, Action> actions = new HashMap<>();
            JSONObject processes = row.optJSONObject("processes");
            if (processes != null) for (Iterator<String> names = processes.keys(); names.hasNext();) {
                String name = names.next();
                String stored = processes.optString(name);
                // Old low-memory rules already froze the process; retire only the killing step.
                // The old immediate kill rule has no safe equivalent, so it follows the app mode.
                Action action = "RECLAIM".equals(stored) && name.startsWith(pkg + ":")
                    ? Action.FREEZE : value(Action.class, stored, null);
                if (action != null) actions.put(name, action);
            }
            boolean protectPlayback = !supportsPlaybackOverride(pkg) || row.optBoolean(PROTECT_PLAYBACK,
                    defaultPlaybackProtection(pkg, dev.local.sunwindowdemo.BuildConfig.DEBUG));
            JSONArray retained = row.optJSONArray(RETAINED_PROCESSES);
            rules.put(pkg, new AppRule(mode, batch, actions, protectPlayback, row.optBoolean(KEEP_ACTIVE),
                retained == null && row.optBoolean(PROTECT_BACKGROUND), Boolean.TRUE.equals(row.opt(AUTOSTART)),
                retainedProcesses(retained)));
        }
        return new Settings(bundle.getBoolean(ENABLED), bundle.getBoolean(AUTOSTART_ENABLED), rules,
                dev.local.sunwindowdemo.BuildConfig.DEBUG);
    }

    public static void enabled(Context context, boolean value) {
        save(context, prefs(context).edit().putBoolean(ENABLED, value));
    }

    public static void autostartEnabled(Context context, boolean value) {
        save(context, prefs(context).edit().putBoolean(AUTOSTART_ENABLED, value));
    }

    public static synchronized void mode(Context context, String pkg, Mode mode) {
        change(context, pkg, row -> row.put("mode", mode.name()));
    }

    static synchronized void autostart(Context context, String pkg, boolean enabled) {
        change(context, pkg, row -> row.put(AUTOSTART, enabled));
    }

    record Profile(int user, long serial, String name, List<String> packages, StartupControl.Arbitration status, String inputMethod) {
        Profile { packages = List.copyOf(packages); }

        Bundle encode() {
            var row = new Bundle();
            row.putInt("user", user);
            row.putLong("serial", serial);
            row.putString(STARTUP_USER_NAME, name);
            row.putStringArrayList("packages", new ArrayList<>(packages));
            row.putString("status", status.name());
            row.putString(STARTUP_INPUT_METHOD, inputMethod);
            return row;
        }

        static Profile decode(Bundle row) {
            var packages = row.getStringArrayList("packages");
            return new Profile(row.getInt("user", -1), row.getLong("serial", -1),
                    row.getString(STARTUP_USER_NAME),
                    packages == null ? List.of() : packages,
                    StartupControl.Arbitration.valueOf(row.getString("status", "UNKNOWN")),
                    row.getString(STARTUP_INPUT_METHOD));
        }
    }

    public record ProfileView(int user, long serial, String name, List<String> packages, StartupControl.Arbitration status,
                              Set<String> allowed, String inputMethod) {}

    public record StartupView(StartupControl.Arbitration status, Set<String> allowed, String inputMethod, String userName,
                              List<ProfileView> profiles) {
        public static StartupView unconfirmed() {
            return new StartupView(StartupControl.Arbitration.UNKNOWN, Set.of(), null, null, List.of());
        }

        public boolean effectivelyAllowed(String pkg) { return pkg.equals(inputMethod) || allowed.contains(pkg); }
    }

    static StartupView startupView(Context context) {
        var snapshot = context.getContentResolver().call(URI, STARTUP_STATUS, null, null);
        if (snapshot == null) throw new IllegalStateException("startup status unavailable");
        var status = StartupControl.Arbitration.valueOf(snapshot.getString("status", "UNKNOWN"));
        ArrayList<String> allowed = snapshot.getStringArrayList("allowed");
        var profileRows = snapshot.getParcelableArrayList(STARTUP_PROFILES, Bundle.class);
        var profiles = new ArrayList<ProfileView>();
        if (profileRows != null) for (var row : profileRows) {
            var profile = Profile.decode(row);
            var values = row.getStringArrayList("allowed");
            profiles.add(new ProfileView(profile.user, profile.serial, profile.name, profile.packages, profile.status,
                    values == null ? Set.of() : Set.copyOf(values), profile.inputMethod));
        }
        return new StartupView(status, status == StartupControl.Arbitration.THANOX || allowed == null ? Set.of() : Set.copyOf(allowed),
                status == StartupControl.Arbitration.AVAILABLE ? snapshot.getString(STARTUP_INPUT_METHOD) : null,
                snapshot.getString(STARTUP_USER_NAME), List.copyOf(profiles));
    }

    static void setAutostart(Context context, String pkg, boolean enabled) {
        var extras = new Bundle();
        extras.putBoolean("enabled", enabled);
        context.getContentResolver().call(URI, SET_AUTOSTART, pkg, extras);
    }

    static boolean setProfileAutostart(Context context, ProfileView profile, String pkg, boolean enabled) {
        var extras = new Bundle();
        extras.putInt("user", profile.user);
        extras.putLong("serial", profile.serial);
        extras.putBoolean("enabled", enabled);
        Bundle ack = context.getContentResolver().call(URI, SET_PROFILE_AUTOSTART, pkg, extras);
        return ack != null && ack.getBoolean("saved");
    }

    static boolean profileAccessible(Context context, Profile profile) {
        return profileAccessible(context, profile.user, profile.serial);
    }

    static boolean profileAccessible(Context context, int user, long serial) {
        if (serial < 0 || StartupUserAccess.uid(user, 0) < 0) return false;
        var users = context.getSystemService(UserManager.class);
        var handle = StartupUserAccess.handle(user);
        try {
            return users != null && !Process.myUserHandle().equals(handle)
                    && users.getUserProfiles().contains(handle) && users.getSerialNumberForUser(handle) == serial;
        } catch (RuntimeException unavailable) { return false; }
    }

    static StartupControl.Settings profileSettings(Bundle config, long serial) {
        if (config != null) try {
            String serialized = config.getString(STARTUP_PROFILE_RULES);
            if (serialized != null) {
                var profiles = new JSONObject(serialized);
                var key = Long.toString(serial);
                if (!profiles.has(key)) return new StartupControl.Settings(true, Set.of());
                var array = profiles.getJSONArray(key);
                var allowed = new TreeSet<String>();
                for (int i = 0; i < array.length(); i++) allowed.add(array.getString(i));
                return new StartupControl.Settings(true, allowed);
            }
        } catch (JSONException ignored) { /* Unknown config must not act as an empty allowlist. */ }
        return new StartupControl.Settings(false, Set.of());
    }

    static synchronized boolean saveProfileAutostart(Context context, Profile profile, String pkg, boolean enabled) {
        if (startupWriteBlocked(context) || !profile.packages.contains(pkg) || !profileAccessible(context, profile)) return false;
        var prefs = prefs(context);
        String previous = prefs.getString(STARTUP_PROFILE_RULES, "{}");
        try {
            var profiles = new JSONObject(previous);
            var stored = profileSettings(startupConfig(context), profile.serial);
            if (!stored.available()) return false;
            var allowed = new TreeSet<>(stored.allowed());
            if (enabled) allowed.add(pkg);
            else allowed.remove(pkg);
            String key = Long.toString(profile.serial);
            if (allowed.isEmpty()) profiles.remove(key);
            else profiles.put(key, new JSONArray(allowed));
            if (!prefs.edit().putString(STARTUP_PROFILE_RULES, profiles.toString()).commit()) {
                prefs.edit().putString(STARTUP_PROFILE_RULES, previous).commit();
                return false;
            }
            context.getContentResolver().notifyChange(URI, null);
            return true;
        } catch (JSONException malformed) { return false; }
    }

    private static int bootCount(Context context) {
        try {
            int boot = Global.getInt(context.getContentResolver(), Global.BOOT_COUNT, -1);
            if (boot >= 0) lastBootCount = boot;
        } catch (RuntimeException unavailable) { /* Keep the known count on a transient read failure. */ }
        return lastBootCount;
    }

    static synchronized boolean thanoxActive(Context context) {
        int boot = bootCount(context);
        return thanoxWithoutBootCount || boot >= 0 && prefs(context).getInt(THANOX_BOOT, -1) == boot;
    }

    static synchronized boolean startupWriteBlocked(Context context) {
        return retryThanoxWrite || thanoxActive(context);
    }

    static synchronized boolean saveThanox(Context context, boolean active, boolean reset) {
        var prefs = prefs(context);
        int boot = bootCount(context);
        int savedBoot = prefs.getInt(THANOX_BOOT, -1);
        boolean wasActive = thanoxWithoutBootCount || boot >= 0 && savedBoot == boot;
        thanoxWithoutBootCount = active && boot < 0;
        if (!active && !wasActive && !reset && !retryThanoxWrite) return true;

        String previous = prefs.getString(RULES, null);
        String closed = closedAutostartRules(previous);
        boolean rulesChanged = !Objects.equals(previous, closed);
        boolean profilesChanged = !prefs.getString(STARTUP_PROFILE_RULES, "{}").equals("{}");
        int nextBoot = active ? boot : -1;
        if (savedBoot != nextBoot || rulesChanged || profilesChanged || retryThanoxWrite) {
            // Keep a same-boot provider restart from accepting an enable during the conflict.
            var edit = prefs.edit();
            if (nextBoot < 0) edit.remove(THANOX_BOOT); else edit.putInt(THANOX_BOOT, nextBoot);
            if (rulesChanged) edit.putString(RULES, closed);
            if (profilesChanged) edit.remove(STARTUP_PROFILE_RULES);
            retryThanoxWrite = !edit.commit();
            if (rulesChanged || profilesChanged) context.getContentResolver().notifyChange(URI, null);
        }
        return !retryThanoxWrite;
    }

    public static synchronized String rulesForRestore(Context context, String rules) {
        return startupWriteBlocked(context) ? closedAutostartRules(rules) : rules;
    }

    private static String closedAutostartRules(String serialized) {
        if (serialized == null) return null;
        try {
            var rules = new JSONObject(serialized);
            boolean changed = false;
            for (var keys = rules.keys(); keys.hasNext();) {
                var rule = rules.optJSONObject(keys.next());
                if (rule != null && Boolean.TRUE.equals(rule.opt(AUTOSTART))) {
                    rule.put(AUTOSTART, false);
                    changed = true;
                }
            }
            return changed ? rules.toString() : serialized;
        } catch (JSONException malformed) {
            return serialized; // Malformed rules have no effective startup switches.
        }
    }

    public static StartupControl.Settings startupSettings(Context context) { return startupSettings(read(context)); }

    static StartupControl.Settings startupSettings(Bundle configuration) {
        if (configuration == null) return new StartupControl.Settings(false, Set.of());
        final JSONObject rules;
        try { rules = new JSONObject(configuration.getString(RULES, "{}")); }
        catch (JSONException malformed) { return new StartupControl.Settings(false, Set.of()); }
        Set<String> allowed = new TreeSet<>();
        for (Iterator<String> iterator = rules.keys(); iterator.hasNext();) {
            String pkg = iterator.next();
            JSONObject rule = rules.optJSONObject(pkg);
            if (rule != null && Boolean.TRUE.equals(rule.opt(AUTOSTART))) allowed.add(pkg);
        }
        return new StartupControl.Settings(true, allowed);
    }

    public static synchronized void protectPlayback(Context context, String pkg, boolean enabled) {
        if (!supportsPlaybackOverride(pkg)) throw new IllegalArgumentException("playback override");
        change(context, pkg, row -> row.put(PROTECT_PLAYBACK, enabled));
    }

    public static synchronized void keepActive(Context context, String pkg, boolean enabled) {
        change(context, pkg, row -> row.put(KEEP_ACTIVE, enabled));
    }

    public static synchronized void protectProcess(Context context, String pkg, String name, String main, boolean enabled) {
        if (!validProcessName(name) || !validProcessName(main)) return;
        change(context, pkg, row -> {
            JSONArray saved = row.optJSONArray(RETAINED_PROCESSES);
            Set<String> names = retainedProcesses(saved);
            // First edit materializes the legacy main-only flag using the actual manifest default process.
            if (saved == null && row.optBoolean(PROTECT_BACKGROUND)) names.add(main);
            if (enabled) names.add(name); else names.remove(name);
            // Empty is an explicit override; do not fall back to the legacy flag after clearing.
            row.put(RETAINED_PROCESSES, new JSONArray(names));
        });
    }

    private static Set<String> retainedProcesses(JSONArray saved) {
        Set<String> names = new TreeSet<>();
        if (saved != null) for (int i = 0; i < saved.length(); i++) {
            if (saved.opt(i) instanceof String name && validProcessName(name)) names.add(name);
        }
        return names;
    }

    private static boolean validProcessName(String name) {
        return name != null && name.length() <= 255 && name.matches("[a-zA-Z0-9_.:]+");
    }

    public static synchronized void batch(Context context, String pkg, Action action) {
        change(context, pkg, row -> {
            if (action == null) row.remove("batch"); else row.put("batch", action.name());
            if (action == Action.FREEZE) row.put(KEEP_ACTIVE, false);
            row.remove("processes");
        });
    }

    public static synchronized void process(Context context, String pkg, String name, Action action) {
        change(context, pkg, row -> {
            if ((pkg.equals(name) || messageProcess(pkg, name, pkg)) && action == Action.FREEZE) row.put(KEEP_ACTIVE, false);
            JSONObject processes = row.optJSONObject("processes");
            if (processes == null) processes = new JSONObject();
            if (action == null) processes.remove(name); else processes.put(name, action.name());
            row.put("processes", processes);
        });
    }

    public static Set<String> observedProcesses(Context context, String pkg) {
        return Set.copyOf(prefs(context).getStringSet(OBSERVED + pkg, Set.of()));
    }

    static synchronized void recordProcess(Context context, String pkg, String name) {
        if (pkg == null || name == null || pkg.length() > 255 || name.length() > 255
                || !pkg.matches("[a-zA-Z0-9_.]+") || !name.matches("[a-zA-Z0-9_.:]+")) return;
        Set<String> names = new TreeSet<>(observedProcesses(context, pkg));
        if (names.size() < MAX_OBSERVED_PROCESSES && names.add(name)) {
            prefs(context).edit().putStringSet(OBSERVED + pkg, names).apply();
        }
    }

    private interface Edit { void update(JSONObject row) throws JSONException; }

    private static void change(Context context, String pkg, Edit edit) {
        JSONObject rules = object(prefs(context).getString(RULES, "{}"));
        JSONObject row = rules.optJSONObject(pkg);
        if (row == null) row = new JSONObject();
        try {
            edit.update(row);
            rules.put(pkg, row);
        } catch (JSONException malformed) {
            throw new IllegalArgumentException("background rule", malformed);
        }
        save(context, prefs(context).edit().putString(RULES, rules.toString()));
    }

    private static void save(Context context, SharedPreferences.Editor edit) {
        edit.apply();
        context.getContentResolver().notifyChange(URI, null);
    }

    private static JSONObject object(String serialized) {
        try { return new JSONObject(serialized == null ? "{}" : serialized); }
        catch (JSONException malformed) { return new JSONObject(); }
    }

    private static <T extends Enum<T>> T value(Class<T> type, String key, T fallback) {
        try { return Enum.valueOf(type, key); }
        catch (IllegalArgumentException invalid) { return fallback; }
    }
}
