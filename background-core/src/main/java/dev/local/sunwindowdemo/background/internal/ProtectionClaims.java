package dev.local.sunwindowdemo.background.internal;

import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Set;

/** Updated atomically per owner. An empty publication is equivalent to releasing its claims. */
public final class ProtectionClaims {
    public static final class Owner {}
    private final Map<Owner, Set<Integer>> claims = new IdentityHashMap<>();
    private Set<Integer> union = Set.of();

    public Set<Integer> replace(Owner owner, Set<Integer> requested) {
        if (claims.getOrDefault(owner, Set.of()).equals(requested)) return union;
        var valid = new HashSet<Integer>();
        for (int uid : requested) if (uid >= 10000 && uid < 100000) valid.add(uid);
        if (valid.isEmpty()) claims.remove(owner);
        else claims.put(owner, Set.copyOf(valid));
        if (claims.size() == 1) return union = claims.values().iterator().next();
        valid.clear();
        claims.values().forEach(valid::addAll);
        return union = Set.copyOf(valid);
    }
}
