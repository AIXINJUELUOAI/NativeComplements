package dev.local.sunwindowdemo.background.runtime;

import dev.local.sunwindowdemo.contracts.BackgroundProtection;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.Test;
import static org.junit.Assert.*;

public class ProtectionPoolTest {
    @Test public void overlappingClaimsExpireIndependently() {
        var live = new AtomicReference<>(Set.<Integer>of());
        var pool = new ProtectionPool(live::set, uid -> BackgroundProtection.Eligibility.ALLOWED,
                uid -> live.get().contains(uid));
        var window = pool.acquire();
        var another = pool.acquire();
        window.replace(Set.of(12000, 110000, 1000));
        assertEquals(Set.of(12000), live.get());
        another.replace(Set.of(12000, 12001));
        window.close();
        window.close();
        window.replace(Set.of(12002));
        assertEquals(Set.of(12000, 12001), live.get());
        assertTrue(another.protectsFromCleanup(12000));
        assertEquals(BackgroundProtection.Eligibility.UNKNOWN, window.parking(12000));
        another.replace(Set.of());
        assertTrue(live.get().isEmpty());
    }
}
