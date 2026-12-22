package dev.local.sunwindowdemo.features.multiapp;

import dev.local.sunwindowdemo.feature.internal.MultiAppRules;
import java.util.Comparator;
import java.util.List;
import java.util.StringJoiner;
import java.util.stream.Collectors;

/** Values verified by the platform. A display number is never a target for an operation. */
public final class MultiAppControl {
    private MultiAppControl() {}

    public enum Status { OK, UNAVAILABLE, UNKNOWN, STALE, NO_SLOT, RESTRICTED, FAILED }

    /** A request for profile removal is distinct from observed profile disappearance. */
    public enum ProfileCleanup { NOT_REQUESTED, RETAINED, REQUESTED, RESTRICTED, UNAVAILABLE, UNKNOWN }

    public record RemovalCompletion(Status status, boolean canCleanProfile) {}

    public static RemovalCompletion uninstallCompleted(Status receipt, boolean absent) {
        if (absent) return new RemovalCompletion(Status.OK, receipt == Status.OK);
        return new RemovalCompletion(receipt == Status.OK ? Status.UNKNOWN : receipt, false);
    }

    public record ProfileIdentity(int user, long serial, int parent, long parentSerial) {}
    public record Profile(int user, long serial, boolean owned, boolean enabled, boolean ready) {}
    public record Install(String pkg, long serial, int uid, long installed) {}
    public record PackageRemoval(String pkg, int user, long serial, int uid) {
        public boolean matches(Install install) {
            return install != null && serial == install.serial() && uid == install.uid() && pkg.equals(install.pkg());
        }
    }

    public record Instance(Install install, int number) {
        public boolean managed() { return number >= 2; }
    }

    public record Snapshot(long owner, int remaining, boolean installAllowed, boolean numbered,
                           List<Profile> profiles, List<Instance> instances) {
        public Snapshot {
            profiles = List.copyOf(profiles);
            instances = List.copyOf(instances);
        }

        public List<Instance> instances(String pkg) {
            return instances.stream().filter(item -> pkg.equals(item.install().pkg()))
                    .sorted(Comparator.comparingInt((Instance item) -> item.managed() ? item.number() : Integer.MAX_VALUE)
                            .thenComparingLong(item -> item.install().serial())).toList();
        }

        public Profile profile(long serial) {
            return profiles.stream().filter(profile -> profile.serial() == serial).findFirst().orElse(null);
        }

        public long reusable(String pkg) {
            var candidates = profiles.stream().filter(item -> item.owned() && item.enabled())
                    .map(Profile::serial).collect(Collectors.toSet());
            var occupied = instances(pkg).stream().map(item -> item.install().serial()).collect(Collectors.toSet());
            return MultiAppRules.reusable(candidates, occupied);
        }

        public boolean canAdd(String pkg) {
            return installAllowed && (remaining > 0 || reusable(pkg) >= 0);
        }

        public int nextNumber(String pkg) {
            return MultiAppRules.firstFreeNumber(instances(pkg).stream()
                    .map(Instance::number).collect(Collectors.toSet()));
        }

        /** An old add button cannot create another copy after a lost reply or a profile change. */
        public String observed(String pkg) {
            var facts = new StringJoiner(";");
            facts.add(Long.toString(owner));
            profiles.stream().map(Profile::serial).sorted().forEach(serial -> facts.add("p:" + serial));
            instances(pkg).stream().map(Instance::install).sorted(Comparator.comparingLong(Install::serial))
                    .forEach(install -> facts.add(install.serial() + ":" + install.uid() + ":" + install.installed()));
            return facts.toString();
        }
    }
}
