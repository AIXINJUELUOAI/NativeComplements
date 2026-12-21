package dev.local.sunwindowdemo.features.multiapp;

import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

import static dev.local.sunwindowdemo.features.multiapp.MultiAppControl.Install;
import static dev.local.sunwindowdemo.features.multiapp.MultiAppControl.Instance;
import static dev.local.sunwindowdemo.features.multiapp.MultiAppControl.Profile;
import static dev.local.sunwindowdemo.features.multiapp.MultiAppControl.Snapshot;
import static dev.local.sunwindowdemo.features.multiapp.MultiAppControl.Status;

public class MultiAppControlTest {
    private static final String CHAT = "example.chat";
    private static final Profile FIRST = new Profile(10, 15, true, true, true);
    private static final Profile SECOND = new Profile(11, 20, true, true, true);

    @Test public void samePackageUsesDifferentProfilesAndOtherPackagesCanReuseThem() {
        var first = new Instance(new Install(CHAT, 15, 1012000, 80), 2);
        var view = new Snapshot(1, 0, true, true, List.of(FIRST, SECOND), List.of(first));
        assertEquals(20, view.reusable(CHAT));
        assertEquals(15, view.reusable("example.other"));
        assertEquals(3, view.nextNumber(CHAT));
        var third = new Instance(new Install(CHAT, 20, 1112000, 90), 3);
        var after = new Snapshot(1, 0, true, true, List.of(FIRST, SECOND), List.of(first, third));
        assertFalse(after.canAdd(CHAT));
        assertNotEquals(view.observed(CHAT), after.observed(CHAT));
        var removed = new Snapshot(1, 0, true, true, List.of(FIRST, SECOND), List.of(third));
        assertEquals(3, removed.instances(CHAT).get(0).number());
        assertEquals(2, removed.nextNumber(CHAT));
    }

    @Test public void externalDisabledAndRecycledProfilesDoNotAuthorizeAStaleAdd() {
        var external = new Profile(10, 15, false, true, true);
        var disabled = new Profile(11, 20, true, false, false);
        var view = new Snapshot(1, 0, true, false, List.of(external, disabled), List.of());
        assertFalse(view.canAdd(CHAT));
        var replacement = new Profile(10, 24, true, true, true);
        var newer = new Snapshot(1, 0, true, false, List.of(replacement, disabled), List.of());
        assertTrue(newer.canAdd(CHAT));
        assertNotEquals(view.observed(CHAT), newer.observed(CHAT));
        assertFalse(new Snapshot(1, 1, false, false, List.of(replacement), List.of()).canAdd(CHAT));
    }

    @Test public void removalNeedsBothSuccessAndAbsenceToAuthorizeProfileCleanup() {
        var completed = MultiAppControl.uninstallCompleted(Status.OK, true);
        assertEquals(Status.OK, completed.status());
        assertTrue(completed.canCleanProfile());

        var inFlight = MultiAppControl.uninstallCompleted(Status.OK, false);
        assertEquals(Status.UNKNOWN, inFlight.status());
        assertFalse(inFlight.canCleanProfile());

        var timedOut = MultiAppControl.uninstallCompleted(Status.UNKNOWN, true);
        assertEquals(Status.OK, timedOut.status());
        assertFalse(timedOut.canCleanProfile());

        var refused = MultiAppControl.uninstallCompleted(Status.RESTRICTED, false);
        assertEquals(Status.RESTRICTED, refused.status());
        assertFalse(refused.canCleanProfile());
    }
}
