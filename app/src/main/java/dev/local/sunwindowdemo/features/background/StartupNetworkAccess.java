package dev.local.sunwindowdemo.features.background;

import android.util.SparseIntArray;
import dev.local.sunwindowdemo.hook.bridge.Hooks;
import java.lang.reflect.Method;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import static dev.local.sunwindowdemo.features.background.BackgroundHost.*;

/** Project per-UID exemptions only into the native power-related network policies. */
final class StartupNetworkAccess {
    private StartupNetworkAccess() {}

    static Consumer<Set<Integer>> install(Hooks module, ClassLoader loader, BackgroundHost host)
            throws ReflectiveOperationException {
        var policy = target(loader, "net.NetworkPolicyManagerService");
        var connectivity = type(loader, "android.net.ConnectivityManager");
        var netd = type(loader, "android.net.INetd");
        int standby = field(connectivity, "FIREWALL_CHAIN_STANDBY", int.class).getInt(null);
        var allowlists = Set.of(
                field(connectivity, "FIREWALL_CHAIN_DOZABLE", int.class).getInt(null),
                field(connectivity, "FIREWALL_CHAIN_POWERSAVE", int.class).getInt(null),
                field(connectivity, "FIREWALL_CHAIN_LOW_POWER_STANDBY", int.class).getInt(null),
                field(connectivity, "FIREWALL_CHAIN_BACKGROUND", int.class).getInt(null));
        int allow = field(netd, "FIREWALL_RULE_ALLOW", int.class).getInt(null);
        int unknownState = field(android.app.ActivityManager.class, "PROCESS_STATE_UNKNOWN", int.class).getInt(null);
        var ready = method(policy, "systemReady", void.class, CountDownLatch.class);
        var lock = field(policy, "mUidRulesFirstLock", Object.class);
        var idle = method(policy, "isUidIdle", boolean.class, int.class, int.class);
        var power = method(policy, "isAllowlistedFromPowerSaveUL", boolean.class, int.class, boolean.class);
        var lowPower = method(policy, "isAllowlistedFromLowPowerStandbyUL", boolean.class, int.class);
        var background = method(policy, "isUidExemptFromBackgroundRestrictions", boolean.class, int.class);
        var bulk = method(policy, "setUidFirewallRulesUL", void.class, int.class, SparseIntArray.class);
        var appIdle = method(policy, "updateRuleForAppIdleUL", void.class, int.class, int.class);
        var update = new Method[]{
                method(policy, "updateRuleForDeviceIdleUL", void.class, int.class),
                method(policy, "updateRuleForRestrictPowerUL", void.class, int.class),
                method(policy, "updateRuleForBackgroundUL", void.class, int.class),
                method(policy, "updateRulesForPowerRestrictionsUL", void.class, int.class),
                method(policy, "updateRuleForLowPowerStandbyUL", void.class, int.class)};
        var owner = new AtomicReference<Object>();
        try (var group = module.group()) {
            hook(group, ready, chain -> {
                Object result = chain.proceed();
                owner.set(chain.getThisObject());
                return result;
            });
            hook(group, idle, chain -> host.protects((Integer) chain.getArg(0)) ? false : chain.proceed());
            for (var query : new Method[]{power, lowPower, background}) {
                hook(group, query, chain -> host.protects((Integer) chain.getArg(0)) ? true : chain.proceed());
            }
            hook(group, bulk, chain -> {
                int id = (Integer) chain.getArg(0);
                var rules = (SparseIntArray) chain.getArg(1);
                if (rules == null || !host.startupLive() || id != standby && !allowlists.contains(id)) return chain.proceed();
                Set<StartupControl.Identity> apps = host.startup.control.protectedApps();
                if (apps.isEmpty()) return chain.proceed();
                // Android owns the original rule array. Keep metered and restricted-mode chains intact.
                var effective = rules.clone();
                for (var app : apps) {
                    if (id == standby) effective.delete(app.uid());
                    else effective.put(app.uid(), allow);
                }
                return chain.proceed(new Object[]{id, effective});
            });
            group.commit();
        }
        return uids -> {
            Object service = owner.get();
            if (service == null) return;
            try {
                synchronized (lock.get(service)) {
                    for (int uid : uids) {
                        appIdle.invoke(service, uid, unknownState);
                        for (var rule : update) rule.invoke(service, uid);
                    }
                }
            } catch (ReflectiveOperationException | RuntimeException failure) {
                host.unavailable("STARTUP_NETWORK_CHANGE", failure);
            }
        };
    }
}
