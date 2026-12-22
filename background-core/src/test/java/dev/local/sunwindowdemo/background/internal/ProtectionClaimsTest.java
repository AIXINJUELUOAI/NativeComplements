package dev.local.sunwindowdemo.background.internal;

import java.util.HashSet;
import java.util.Set;
import org.junit.Test;
import static org.junit.Assert.*;

public class ProtectionClaimsTest {
    @Test public void callerMutationAndLaterReleasesCannotChangePublishedSnapshots() {
        var claims = new ProtectionClaims();
        var owner = new ProtectionClaims.Owner();
        var peer = new ProtectionClaims.Owner();
        var source = new HashSet<>(Set.of(9999, 10000, 99999, 100000));
        var first = claims.replace(owner, source);
        source.clear();
        assertEquals(Set.of(10000, 99999), first);
        assertThrows(UnsupportedOperationException.class, first::clear);
        assertSame(first, claims.replace(owner, Set.of(10000, 99999)));
        var both = claims.replace(peer, Set.of(10000, 11000));
        assertEquals(Set.of(10000, 11000), claims.replace(owner, Set.of()));
        assertEquals(Set.of(10000, 11000, 99999), both);
        assertEquals(Set.of(10000, 99999), first);
    }
}
