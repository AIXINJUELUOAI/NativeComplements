package dev.local.sunwindowdemo.features.background;

import dev.local.sunwindowdemo.background.internal.StartupRules;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** Publishes one consistent view of verified app settings and deliberate stops to native callbacks. */
public final class StartupControl {
    public enum Mode { NATIVE, ALLOW, DENY }
    public enum Arbitration { UNKNOWN, AVAILABLE, THANOX }
    public enum Origin { SELF_START, ASSOCIATED_WAKE, ACTIVE_SESSION, INTERACTION, UNKNOWN }
    public enum TaskRemoval { NATIVE, STOP_PACKAGE, RETAIN }
    public enum Kind { PACKAGE, APP, SERVICE, PROCESS }
    public record Identity(String pkg, int uid, long installed) {}
    public record Stop(Identity app, Kind kind, String name) {}
    public record Dismissal(Identity app) {}
    public record Settings(boolean available, Set<String> allowed) {
        public Settings { allowed = Set.copyOf(allowed); }
    }

    private record Policy(Settings settings, Map<Integer, Identity> apps, Arbitration arbitration,
                          boolean live, String inputMethod) {
        boolean available() {
            return live && settings.available && arbitration == Arbitration.AVAILABLE;
        }

        StartupRules.Setting setting(Identity app) {
            if (!available() || app == null || !app.equals(apps.get(app.uid))) return StartupRules.Setting.UNMANAGED;
            return settings.allowed.contains(app.pkg) || app.pkg.equals(inputMethod)
                    ? StartupRules.Setting.ENABLED : StartupRules.Setting.DISABLED;
        }
    }

    private record Snapshot(Policy policy, Map<Stop, Stop> stops, boolean stopsKnown) {
        boolean stopped(Identity app, String component, String process) {
            if (app == null || stops.isEmpty()) return false;
            return stops.containsKey(new Stop(app, Kind.PACKAGE, "")) || stops.containsKey(new Stop(app, Kind.APP, ""))
                    || component != null && stops.containsKey(new Stop(app, Kind.SERVICE, component))
                    || process != null && stops.containsKey(new Stop(app, Kind.PROCESS, process));
        }

        boolean retains(Identity app, String component, String process) {
            return StartupRules.retain(policy.setting(app), stopped(app, component, process), stopsKnown);
        }
    }

    private volatile Snapshot state = new Snapshot(
            new Policy(new Settings(false, Set.of()), Map.of(), Arbitration.UNKNOWN, false, null),
            Map.of(), false);
    // These are native task events, consumed only under the EVL monitor.
    private final Map<Identity, Dismissal> dismissals = new HashMap<>();
    private final Map<Integer, Integer> cardsById = new HashMap<>();

    public synchronized void configure(Settings settings, Map<Integer, Identity> identities, boolean live) {
        Snapshot before = state;
        if (before.policy.arbitration == Arbitration.THANOX) settings = new Settings(settings.available, Set.of());
        var policy = new Policy(settings, Map.copyOf(identities), before.policy.arbitration, live, before.policy.inputMethod);
        if (policy.equals(before.policy)) return;
        var stops = before.stops;
        if (live && settings.available && !stops.isEmpty()) {
            var installed = new HashMap<>(stops);
            installed.keySet().removeIf(stop -> !stop.app.equals(policy.apps.get(stop.app.uid)));
            stops = Map.copyOf(installed);
        }
        publish(policy, stops, before.stopsKnown);
    }

    public synchronized void arbitration(Arbitration result) {
        var before = state;
        var current = before.policy;
        if (result == current.arbitration) return;
        var settings = result == Arbitration.THANOX ? new Settings(current.settings.available, Set.of()) : current.settings;
        publish(new Policy(settings, current.apps, result, current.live, current.inputMethod), before.stops, before.stopsKnown);
    }

    public synchronized boolean selectInputMethod(String pkg) {
        var before = state;
        var current = before.policy;
        if (Objects.equals(current.inputMethod, pkg)) return false;
        publish(new Policy(current.settings, current.apps, current.arbitration, current.live, pkg), before.stops, before.stopsKnown);
        return true;
    }

    private void publish(Policy policy, Map<Stop, Stop> stops, boolean stopsKnown) {
        state = new Snapshot(policy, stops, stopsKnown);
        dismissals.keySet().removeIf(app -> policy.setting(app) != StartupRules.Setting.DISABLED);
    }

    public Arbitration arbitration() { return state.policy.arbitration; }
    public boolean enabled() { return state.policy.available(); }
    public boolean stopStateKnown() { return state.stopsKnown; }
    public String inputMethod() { return state.policy.inputMethod; }

    public Identity identity(int uid, String pkg) {
        Identity verified = state.policy.apps.get(uid);
        return verified != null && verified.pkg.equals(pkg) ? verified : null;
    }

    public Mode launch(Identity target, String component, String process, Origin origin) {
        var current = state;
        var request = switch (origin) {
            case SELF_START, ASSOCIATED_WAKE -> StartupRules.Request.BACKGROUND;
            case ACTIVE_SESSION -> StartupRules.Request.ACTIVE_SESSION;
            case INTERACTION -> StartupRules.Request.INTERACTION;
            case UNKNOWN -> StartupRules.Request.UNKNOWN;
        };
        return switch (StartupRules.admit(current.policy.setting(target), request,
                current.stopped(target, component, process), current.stopsKnown)) {
            case NATIVE -> Mode.NATIVE;
            case ALLOW -> Mode.ALLOW;
            case DENY -> Mode.DENY;
        };
    }

    public TaskRemoval removal(Identity target, boolean userRemoved) {
        var current = state;
        return switch (StartupRules.removeTask(current.policy.setting(target), userRemoved,
                current.stopped(target, null, null), current.stopsKnown)) {
            case NATIVE -> TaskRemoval.NATIVE;
            case STOP_PACKAGE -> TaskRemoval.STOP_PACKAGE;
            case RETAIN -> TaskRemoval.RETAIN;
        };
    }

    /** Only used for the initial native recents load or a native restore of that list. */
    public synchronized void restoreCards(Map<Integer, Integer> owners) {
        cardsById.clear();
        cardsById.putAll(owners);
        dismissals.clear();
    }

    public synchronized void cardAdded(int task, int uid) { cardsById.put(task, uid); }
    public synchronized void cardOwnerChanged(int task, int uid) { cardsById.replace(task, uid); }
    public synchronized boolean hasCard(int task, int uid) { return Objects.equals(cardsById.get(task), uid); }

    /** The adapter supplies an owner only for a confirmed user removal of this particular card. */
    public synchronized Dismissal cardRemoved(int task, Identity userRemoval) {
        Integer uid = cardsById.remove(task);
        if (uid == null || userRemoval == null || uid != userRemoval.uid
                || removal(userRemoval, true) != TaskRemoval.STOP_PACKAGE || dismissals.containsKey(userRemoval)) return null;
        var dismissal = new Dismissal(userRemoval);
        dismissals.put(userRemoval, dismissal);
        return dismissal;
    }

    public synchronized boolean takeDismissal(Dismissal pending) {
        return pending != null && removal(pending.app, true) == TaskRemoval.STOP_PACKAGE && discardDismissal(pending);
    }

    public synchronized boolean discardDismissal(Dismissal pending) {
        if (dismissals.get(pending.app) != pending) return false;
        dismissals.remove(pending.app);
        return true;
    }

    public synchronized void visible(Identity app) { dismissals.remove(app); }

    public Stop packageStop(Identity app) { return state.stops.get(new Stop(app, Kind.PACKAGE, "")); }
    public Stop appStop(Identity app) { return state.stops.get(new Stop(app, Kind.APP, "")); }
    public Stop serviceStop(Identity app, String component) { return state.stops.get(new Stop(app, Kind.SERVICE, component)); }
    public Stop processStop(Identity app, String process) { return state.stops.get(new Stop(app, Kind.PROCESS, process)); }

    public synchronized boolean recordStop(Stop stop) {
        var before = state;
        if (!stop.app.equals(before.policy.apps.get(stop.app.uid))) return false;
        if (stop.kind == Kind.PACKAGE || stop.kind == Kind.APP) dismissals.remove(stop.app);
        var stops = new HashMap<>(before.stops);
        // A new command supersedes the previous stop token, even for the same target.
        boolean changed = stops.put(stop, stop) == null;
        state = new Snapshot(before.policy, Map.copyOf(stops), before.stopsKnown);
        return changed;
    }

    public synchronized boolean resume(Stop stop) {
        var before = state;
        if (stop == null || before.stops.get(stop) != stop) return false;
        var stops = new HashMap<>(before.stops);
        stops.remove(stop);
        state = new Snapshot(before.policy, Map.copyOf(stops), before.stopsKnown);
        return true;
    }

    /** Only positive exemptions require a verified stop baseline and live stop observers. */
    public synchronized void restoreStops(Set<Stop> saved, boolean observingStops) {
        var before = state;
        var stops = new HashMap<>(before.stops);
        saved.forEach(stop -> stops.putIfAbsent(stop, stop));
        state = new Snapshot(before.policy, Map.copyOf(stops), observingStops);
    }

    public Set<Stop> stops() { return state.stops.keySet(); }

    public boolean retain(Identity target, String process) { return protect(target, null, process); }
    public boolean protect(Identity target, String component, String process) { return state.retains(target, component, process); }

    public boolean protectUid(int uid) {
        var current = state;
        return current.retains(current.policy.apps.get(uid), null, null);
    }

    public Set<Identity> protectedApps() {
        var current = state;
        if (!current.policy.available() || !current.stopsKnown) return Set.of();
        var result = new HashSet<Identity>();
        for (var app : current.policy.apps.values()) {
            if (current.retains(app, null, null)) result.add(app);
        }
        return result;
    }
}
