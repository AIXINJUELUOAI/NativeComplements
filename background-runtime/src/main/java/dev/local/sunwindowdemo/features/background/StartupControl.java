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
        HCE_UNRESOLVED, UNKNOWN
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
    public record User(int id, long serial) {}
    static final User SYSTEM = new User(0, 0);
    public record Identity(String pkg, int uid, long installed, User user) {
        // The historical identity (including on-disk stop records) was only for user 0.
        public Identity(String pkg, int uid, long installed) { this(pkg, uid, installed, SYSTEM); }
    }
    public record Stop(Identity app, Kind kind, String name) {}
    public record Dismissal(Identity app) {}
    public record Settings(boolean available, Set<String> allowed) {
        public Settings { allowed = Set.copyOf(allowed); }
    }
    public record UserConfiguration(User owner, Settings settings, boolean live) {}
    public record ArbitrationReport(User owner, Arbitration status, String inputMethod, boolean reset, long generation) {}

    private record Policy(Map<User, UserConfiguration> users, Map<Integer, Identity> apps,
                          Map<User, Arbitration> arbitration, Map<User, Identity> inputMethods) {
        boolean available(User user) {
            var config = users.get(user);
            return config != null && config.live && config.settings.available
                    && arbitration.get(config.owner) == Arbitration.AVAILABLE;
        }

        StartupRules.Setting setting(Identity app) {
            if (app == null || !app.equals(apps.get(app.uid)) || !available(app.user)) return StartupRules.Setting.UNMANAGED;
            return users.get(app.user).settings.allowed.contains(app.pkg) || app.equals(inputMethods.get(app.user))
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

    private volatile Snapshot state = new Snapshot(new Policy(Map.of(), Map.of(), Map.of(), Map.of()), Map.of(), false);
    private volatile Map<Path, Capability> capabilities = Map.of();
    // Only evidence from the adapter is authoritative. Reload and persistence acknowledgements
    // can complete a handoff for that configuration owner but never establish whether Thanox is running.
    private static final class Handoff {
        Arbitration status = Arbitration.UNKNOWN;
        boolean resetPending, waitingForLiveConfig, releaseAcknowledged;
    }

    private final Map<User, Handoff> owners = new HashMap<>();
    private Arbitration evidence = Arbitration.UNKNOWN;
    private long arbitrationGeneration;
    private boolean evidenceCurrent;
    // The adapter reports a real card removal only after confirming the native object.
    private final Map<Identity, Dismissal> dismissals = new HashMap<>();

    public synchronized void configure(Settings settings, Map<Integer, Identity> identities, boolean live) {
        configure(Map.of(SYSTEM, new UserConfiguration(SYSTEM, settings, live)), identities,
                live && settings.available ? Set.of(SYSTEM) : Set.of());
    }

    public synchronized boolean configure(Map<User, UserConfiguration> users, Map<Integer, Identity> identities,
                                          Set<User> knownInventories) {
        Snapshot before = state;
        for (var config : users.values()) owners.computeIfAbsent(config.owner, this::newHandoff);
        var policy = new Policy(Map.copyOf(users), Map.copyOf(identities), ownerStatuses(), before.policy.inputMethods);
        var stops = before.stops;
        if (!knownInventories.isEmpty() && !stops.isEmpty()) {
            var installed = new HashMap<>(stops);
            if (installed.keySet().removeIf(stop -> knownInventories.contains(stop.app.user)
                    && !stop.app.equals(policy.apps.get(stop.app.uid)))) stops = Map.copyOf(installed);
        }
        if (policy.equals(before.policy) && stops == before.stops) return false;
        publish(policy, stops, before.stopsKnown);
        return true;
    }

    public synchronized void forgetUser(User user) {
        owners.remove(user);
        var before = state;
        var current = before.policy;
        var users = new HashMap<>(current.users);
        users.entrySet().removeIf(entry -> entry.getKey().equals(user) || entry.getValue().owner.equals(user));
        var identities = new HashMap<>(current.apps);
        identities.values().removeIf(app -> app.user.equals(user));
        var inputMethods = new HashMap<>(current.inputMethods);
        inputMethods.remove(user);
        var stops = new HashMap<>(before.stops);
        stops.keySet().removeIf(stop -> stop.app.user.equals(user));
        publish(new Policy(Map.copyOf(users), Map.copyOf(identities), ownerStatuses(), Map.copyOf(inputMethods)),
                Map.copyOf(stops), before.stopsKnown);
    }

    public synchronized boolean suspendUser(User user) {
        var before = state;
        var current = before.policy;
        if (!current.users.containsKey(user)) return false;
        var users = new HashMap<>(current.users);
        users.replaceAll((id, config) -> id.equals(user) || config.owner.equals(user)
                ? new UserConfiguration(config.owner, config.settings, false) : config);
        publish(new Policy(Map.copyOf(users), current.apps, current.arbitration, current.inputMethods),
                before.stops, before.stopsKnown);
        return true;
    }

    public synchronized boolean invalidateInstallation(int uid) {
        var before = state;
        var current = before.policy;
        if (!current.apps.containsKey(uid)) return false;
        var apps = new HashMap<>(current.apps);
        apps.remove(uid);
        publish(new Policy(current.users, Map.copyOf(apps), current.arbitration, current.inputMethods),
                before.stops, before.stopsKnown);
        return true;
    }

    private Handoff newHandoff(User owner) {
        var handoff = new Handoff();
        if (evidence == Arbitration.THANOX) {
            handoff.status = Arbitration.THANOX;
            handoff.resetPending = handoff.waitingForLiveConfig = true;
        } else if (evidenceCurrent && evidence == Arbitration.AVAILABLE) {
            handoff.status = Arbitration.AVAILABLE;
        }
        return handoff;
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
        for (var handoff : owners.values()) {
            handoff.releaseAcknowledged = false;
            if (possibleActivation && handoff.status == Arbitration.AVAILABLE) handoff.status = Arbitration.UNKNOWN;
        }
        return publishArbitration();
    }

    public synchronized boolean arbitration(Arbitration result) {
        boolean changed = evidence != result;
        if (!evidenceCurrent || changed) arbitrationGeneration++;
        for (var handoff : owners.values()) {
            if (changed) handoff.releaseAcknowledged = false;
            if (result == Arbitration.THANOX) {
                if (changed) handoff.resetPending = true;
                handoff.waitingForLiveConfig = true;
            }
            handoff.status = result == Arbitration.AVAILABLE && handoff.waitingForLiveConfig
                    ? Arbitration.UNKNOWN : result;
        }
        evidence = result;
        evidenceCurrent = true;
        return publishArbitration();
    }

    private Map<User, Arbitration> ownerStatuses() {
        var statuses = new HashMap<User, Arbitration>();
        owners.forEach((user, handoff) -> statuses.put(user, handoff.status));
        return Map.copyOf(statuses);
    }

    private boolean publishArbitration() {
        var before = state;
        var current = before.policy;
        var statuses = ownerStatuses();
        if (statuses.equals(current.arbitration)) return false;
        publish(new Policy(current.users, current.apps, statuses, current.inputMethods), before.stops, before.stopsKnown);
        return true;
    }

    public ArbitrationReport arbitrationReport() { return arbitrationReport(SYSTEM); }

    public synchronized ArbitrationReport arbitrationReport(User owner) {
        var handoff = owners.get(owner);
        return new ArbitrationReport(owner, status(owner), inputMethod(owner),
                handoff != null && handoff.resetPending, arbitrationGeneration);
    }

    public Arbitration status(User user) {
        var policy = state.policy;
        var config = policy.users.get(user);
        if (config == null) return Arbitration.UNKNOWN;
        if (policy.arbitration.get(config.owner) == Arbitration.THANOX) return Arbitration.THANOX;
        return policy.available(user) && hasEffectPath() ? Arbitration.AVAILABLE : Arbitration.UNKNOWN;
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
        var handoff = owners.get(report.owner);
        if (handoff == null) return false;
        if (report.reset) handoff.resetPending = false;
        if (!evidenceCurrent || !handoff.waitingForLiveConfig || evidence != Arbitration.AVAILABLE
                || handoff.resetPending || handoff.releaseAcknowledged) return false;
        handoff.releaseAcknowledged = true;
        return true;
    }

    public boolean configurationLoaded(boolean live) { return configurationLoaded(SYSTEM, live); }

    public synchronized boolean configurationLoaded(User owner, boolean live) {
        var handoff = owners.get(owner);
        if (!live || !evidenceCurrent || handoff == null || !handoff.releaseAcknowledged
                || evidence != Arbitration.AVAILABLE) return false;
        handoff.waitingForLiveConfig = handoff.releaseAcknowledged = false;
        handoff.status = Arbitration.AVAILABLE;
        return publishArbitration();
    }

    public boolean selectInputMethod(Identity app) { return selectInputMethod(SYSTEM, app); }

    public synchronized boolean selectInputMethod(User user, Identity app) {
        var before = state;
        var current = before.policy;
        if ((app != null && !app.user.equals(user)) || Objects.equals(current.inputMethods.get(user), app)) return false;
        var inputMethods = new HashMap<>(current.inputMethods);
        if (app == null) inputMethods.remove(user);
        else inputMethods.put(user, app);
        publish(new Policy(current.users, current.apps, current.arbitration, Map.copyOf(inputMethods)), before.stops, before.stopsKnown);
        return true;
    }

    private void publish(Policy policy, Map<Stop, Stop> stops, boolean stopsKnown) {
        state = new Snapshot(policy, stops, stopsKnown);
        dismissals.keySet().removeIf(app -> policy.setting(app) != StartupRules.Setting.DISABLED);
    }

    public Arbitration arbitration() { return state.policy.arbitration.getOrDefault(SYSTEM, Arbitration.UNKNOWN); }
    public boolean enabled() {
        var policy = state.policy;
        for (var user : policy.users.keySet()) if (policy.available(user)) return true;
        return false;
    }
    public boolean enabled(User user) { return user != null && state.policy.available(user); }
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

    public String inputMethod(User user) {
        var policy = state.policy;
        var selected = policy.inputMethods.get(user);
        return policy.available(user) && selected != null && selected.equals(policy.apps.get(selected.uid)) ? selected.pkg : null;
    }

    public Identity identity(int uid) { return state.policy.apps.get(uid); }

    public Identity identity(int uid, String pkg) {
        Identity verified = identity(uid);
        return verified != null && verified.pkg.equals(pkg) ? verified : null;
    }

    public Mode launch(Path path, Identity target, String component, String process, Origin origin) {
        if (capability(path) != Capability.READY) return Mode.NATIVE;
        var current = state;
        var request = switch (origin) {
            case SELF_START, ASSOCIATED_WAKE -> StartupRules.Request.BACKGROUND;
            case ACTIVE_SESSION -> StartupRules.Request.ACTIVE_SESSION;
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
    public synchronized void recentsRebuilt(User user) { dismissals.keySet().removeIf(app -> app.user.equals(user)); }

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
        if (!current.stopsKnown) return Set.of();
        var result = new HashSet<Identity>();
        for (var app : current.policy.apps.values()) {
            if (current.retains(app, null, null)) result.add(app);
        }
        return result;
    }
}
