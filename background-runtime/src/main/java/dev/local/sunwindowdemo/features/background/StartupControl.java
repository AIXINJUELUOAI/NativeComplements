package dev.local.sunwindowdemo.features.background;

import dev.local.sunwindowdemo.background.internal.StartupRules;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** Publishes one consistent view of verified app settings and deliberate stops to native callbacks. */
public final class StartupControl {
    public enum Mode { NATIVE, ALLOW, DENY }
    public enum Arbitration { UNKNOWN, AVAILABLE, THANOX }
    public enum Origin {
        SELF_START, ASSOCIATED_WAKE, ACTIVE_SESSION, INTERACTION, EXISTING_CONNECTION,
        COMPANION_PRIMARY, COMPANION_SECONDARY, HCE_UNRESOLVED, UNKNOWN
    }
    public enum TaskRemoval { NATIVE, STOP_PACKAGE, RETAIN }
    public enum Path {
        BOOT, BOOT_SCHEDULING, BROADCAST, ACTIVITY, SERVICE_BIND, SERVICE_START, SERVICE_RESTART,
        PROVIDER, ACCOUNT, SYNC_BIND, COMPANION_BIND, JOB_ADMISSION, ALARM_ADMISSION, RECENTS, RECENTS_SERVICES, STOP_OBSERVATION,
        RECLAIM, FREEZER, CPU_RECLAIM, CHILD_RECLAIM, JOB_PROTECTION, ALARM_PROTECTION, SERVICE_POLICY,
        SERVICE_TIMEOUT, NETWORK
    }
    public enum Capability { UNKNOWN, READY, UNAVAILABLE }
    public enum Kind { PACKAGE, APP, SERVICE, PROCESS }
    public record Identity(String pkg, int uid, long installed) {}
    public record Stop(Identity app, Kind kind, String name) {}
    public record Dismissal(Identity app) {}
    public record Settings(boolean available, Set<String> allowed) {
        public Settings { allowed = Set.copyOf(allowed); }
    }
    public record ArbitrationReport(Arbitration status, String inputMethod, boolean reset, long generation) {}

    private record Policy(Settings settings, Map<Integer, Identity> apps, Arbitration arbitration,
                          boolean live, Identity inputMethod) {
        boolean available() {
            return live && settings.available && arbitration == Arbitration.AVAILABLE;
        }

        StartupRules.Setting setting(Identity app) {
            if (!available() || app == null || !app.equals(apps.get(app.uid))) return StartupRules.Setting.UNMANAGED;
            return settings.allowed.contains(app.pkg) || app.equals(inputMethod)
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
    private volatile Map<Path, Capability> capabilities = Map.of();
    // Only evidence from the adapter is authoritative. Reload and persistence acknowledgements
    // can complete a handoff but never establish whether Thanox is running.
    private Arbitration evidence = Arbitration.UNKNOWN;
    private long arbitrationGeneration;
    private boolean evidenceCurrent, resetPending, waitingForLiveConfig, releaseAcknowledged;
    // The adapter reports a real card removal only after confirming the native object.
    private final Map<Identity, Dismissal> dismissals = new HashMap<>();

    public synchronized void configure(Settings settings, Map<Integer, Identity> identities, boolean live) {
        Snapshot before = state;
        if (evidence == Arbitration.THANOX) settings = new Settings(settings.available, Set.of());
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

    public static Arbitration thanoxEvidence(boolean installed, boolean liveBinder, boolean confirmedExit) {
        if (liveBinder) return installed ? Arbitration.THANOX : Arbitration.UNKNOWN;
        return !installed || confirmedExit ? Arbitration.AVAILABLE : Arbitration.UNKNOWN;
    }

    public synchronized Arbitration arbitrationEvidence() { return evidence; }

    /** A registration change invalidates outstanding observations before the next verified probe. */
    public synchronized boolean serviceRegistryChanged(boolean possibleActivation) {
        arbitrationGeneration++;
        evidenceCurrent = false;
        releaseAcknowledged = false;
        return possibleActivation && arbitration() == Arbitration.AVAILABLE && setArbitration(Arbitration.UNKNOWN);
    }

    public synchronized boolean arbitration(Arbitration result) {
        if (evidence != result) {
            if (result == Arbitration.THANOX) resetPending = true;
            releaseAcknowledged = false;
        }
        if (!evidenceCurrent || evidence != result) arbitrationGeneration++;
        evidence = result;
        evidenceCurrent = true;
        if (result == Arbitration.THANOX) waitingForLiveConfig = true;
        return setArbitration(result == Arbitration.AVAILABLE && waitingForLiveConfig ? Arbitration.UNKNOWN : result);
    }

    private boolean setArbitration(Arbitration result) {
        var before = state;
        var current = before.policy;
        if (result == current.arbitration) return false;
        var settings = result == Arbitration.THANOX ? new Settings(current.settings.available, Set.of()) : current.settings;
        publish(new Policy(settings, current.apps, result, current.live, current.inputMethod), before.stops, before.stopsKnown);
        return true;
    }

    public synchronized ArbitrationReport arbitrationReport() {
        var policy = state.policy;
        var status = evidence == Arbitration.THANOX ? Arbitration.THANOX
                : policy.available() && hasEffectPath() ? Arbitration.AVAILABLE : Arbitration.UNKNOWN;
        var inputMethod = status == Arbitration.AVAILABLE ? inputMethod() : null;
        return new ArbitrationReport(status, inputMethod, resetPending, arbitrationGeneration);
    }

    private boolean hasEffectPath() {
        for (var entry : capabilities.entrySet()) {
            if (entry.getKey() != Path.STOP_OBSERVATION && entry.getValue() == Capability.READY) return true;
        }
        return false;
    }

    /** Returns whether the adapter must read fresh preferences after persisting the handoff. */
    public synchronized boolean arbitrationSaved(ArbitrationReport report) {
        if (report.generation != arbitrationGeneration) return false;
        if (report.reset) resetPending = false;
        if (!evidenceCurrent || !waitingForLiveConfig || evidence != Arbitration.AVAILABLE
                || resetPending || releaseAcknowledged) return false;
        releaseAcknowledged = true;
        return true;
    }

    public synchronized boolean configurationLoaded(boolean live) {
        if (!live || !evidenceCurrent || !releaseAcknowledged || evidence != Arbitration.AVAILABLE) return false;
        waitingForLiveConfig = false;
        releaseAcknowledged = false;
        return setArbitration(Arbitration.AVAILABLE);
    }

    public synchronized boolean selectInputMethod(Identity app) {
        var before = state;
        var current = before.policy;
        if (Objects.equals(current.inputMethod, app)) return false;
        publish(new Policy(current.settings, current.apps, current.arbitration, current.live, app), before.stops, before.stopsKnown);
        return true;
    }

    private void publish(Policy policy, Map<Stop, Stop> stops, boolean stopsKnown) {
        state = new Snapshot(policy, stops, stopsKnown);
        dismissals.keySet().removeIf(app -> policy.setting(app) != StartupRules.Setting.DISABLED);
    }

    public Arbitration arbitration() { return state.policy.arbitration; }
    public boolean enabled() { return state.policy.available(); }
    public boolean stopStateKnown() { return state.stopsKnown; }
    public Capability capability(Path path) { return capabilities.getOrDefault(path, Capability.UNKNOWN); }

    public synchronized void capability(Path path, Capability result) {
        if (capability(path) == result) return;
        var changes = new EnumMap<Path, Capability>(Path.class);
        changes.putAll(capabilities);
        changes.put(path, result);
        capabilities = Map.copyOf(changes);
        if (path == Path.RECENTS && result != Capability.READY) dismissals.clear();
    }

    private String inputMethod() {
        var policy = state.policy;
        var selected = policy.inputMethod;
        return selected != null && selected.equals(policy.apps.get(selected.uid)) ? selected.pkg : null;
    }

    public Identity identity(int uid, String pkg) {
        Identity verified = state.policy.apps.get(uid);
        return verified != null && verified.pkg.equals(pkg) ? verified : null;
    }

    public Mode launch(Path path, Identity target, String component, String process, Origin origin) {
        if (capability(path) != Capability.READY) return Mode.NATIVE;
        var current = state;
        var request = switch (origin) {
            case SELF_START, ASSOCIATED_WAKE, COMPANION_SECONDARY -> StartupRules.Request.BACKGROUND;
            case ACTIVE_SESSION, COMPANION_PRIMARY -> StartupRules.Request.ACTIVE_SESSION;
            case INTERACTION -> StartupRules.Request.INTERACTION;
            case EXISTING_CONNECTION, HCE_UNRESOLVED, UNKNOWN -> StartupRules.Request.UNKNOWN;
        };
        return switch (StartupRules.admit(current.policy.setting(target), request,
                current.stopped(target, component, process), current.stopsKnown)) {
            case NATIVE -> Mode.NATIVE;
            case ALLOW -> Mode.ALLOW;
            case DENY -> Mode.DENY;
        };
    }

    public TaskRemoval removal(Identity target, boolean userRemoved) {
        if (capability(Path.RECENTS) != Capability.READY) return TaskRemoval.NATIVE;
        var current = state;
        return switch (StartupRules.removeTask(current.policy.setting(target), userRemoved,
                current.stopped(target, null, null), current.stopsKnown)) {
            case NATIVE -> TaskRemoval.NATIVE;
            case STOP_PACKAGE -> TaskRemoval.STOP_PACKAGE;
            case RETAIN -> TaskRemoval.RETAIN;
        };
    }

    public synchronized void recentsRebuilt() { dismissals.clear(); }

    /** The adapter has consumed evidence of this exact card instance being removed by the user. */
    public synchronized Dismissal cardDismissed(Identity userRemoval) {
        if (removal(userRemoval, true) != TaskRemoval.STOP_PACKAGE || dismissals.containsKey(userRemoval)) return null;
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
