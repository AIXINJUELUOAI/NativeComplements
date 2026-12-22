package dev.local.sunwindowdemo.background.runtime;

import dev.local.sunwindowdemo.background.internal.ProtectionClaims;
import dev.local.sunwindowdemo.contracts.BackgroundProtection;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.IntFunction;
import java.util.function.IntPredicate;

/** Same-process owners. Publication must only update a snapshot and enqueue reconciliation. */
public final class ProtectionPool {
    private final ProtectionClaims claims = new ProtectionClaims();
    private final Consumer<Set<Integer>> publish;
    private final IntFunction<BackgroundProtection.Eligibility> parking;
    private final IntPredicate cleanup;
    private Set<Integer> published = Set.of();

    public ProtectionPool(Consumer<Set<Integer>> publish, IntFunction<BackgroundProtection.Eligibility> parking,
                          IntPredicate cleanup) {
        this.publish = publish;
        this.parking = parking;
        this.cleanup = cleanup;
    }

    private void update(ProtectionClaims.Owner owner, Set<Integer> values) {
        var next = claims.replace(owner, values);
        if (published.equals(next)) return;
        published = next;
        publish.accept(next);
    }

    public BackgroundProtection acquire() {
        return new BackgroundProtection() {
            private volatile boolean closed;
            private final ProtectionClaims.Owner owner = new ProtectionClaims.Owner();
            @Override public Eligibility parking(int uid) {
                return closed ? Eligibility.UNKNOWN : parking.apply(uid);
            }
            @Override public boolean protectsFromCleanup(int uid) {
                return !closed && cleanup.test(uid);
            }
            @Override public void replace(Set<Integer> owners) {
                synchronized (claims) {
                    if (!closed) update(owner, owners);
                }
            }
            @Override public void close() {
                synchronized (claims) {
                    if (closed) return;
                    closed = true;
                    update(owner, Set.of());
                }
            }
        };
    }
}
