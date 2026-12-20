package dev.local.sunwindowdemo.features.background;

import java.util.Map;
import java.util.Set;
import org.junit.Before;
import org.junit.Test;
import static org.junit.Assert.*;
import static dev.local.sunwindowdemo.features.background.StartupControl.*;

public class StartupControlTest {
    private final Identity app = new Identity("example.target", 10123, 10);
    private final Identity unrelated = new Identity("example.other", 10124, 10);
    private final StartupControl control = new StartupControl();

    @Before public void restoreStopState() {
        control.restoreStops(Set.of(), true);
    }

    private void configure(Mode mode) {
        control.configure(new Settings(true, mode == Mode.ALLOW ? Set.of(app.pkg()) : Set.of()),
                Map.of(app.uid(), app), true);
    }

    @Test public void oneSwitchControlsKnownBackgroundWorkButPreservesInteraction() {
        configure(Mode.ALLOW);
        control.arbitration(Arbitration.AVAILABLE);
        assertEquals(Mode.ALLOW, control.launch(app, null, null, Origin.SELF_START));
        assertEquals(Mode.ALLOW, control.launch(app, null, null, Origin.ASSOCIATED_WAKE));
        configure(Mode.DENY);
        assertEquals(Mode.DENY, control.launch(app, null, null, Origin.SELF_START));
        assertEquals(Mode.DENY, control.launch(app, null, null, Origin.ASSOCIATED_WAKE));
        assertEquals(Mode.NATIVE, control.launch(app, null, null, Origin.INTERACTION));
        assertEquals(Mode.NATIVE, control.launch(app, null, null, Origin.ACTIVE_SESSION));
        assertEquals(Mode.NATIVE, control.launch(app, null, null, Origin.UNKNOWN));
        assertEquals(Mode.NATIVE, control.launch(unrelated, null, null, Origin.ASSOCIATED_WAKE));
    }

    @Test public void protectionDoesNotDependOnPendingWorkOrCards() {
        configure(Mode.ALLOW);
        control.arbitration(Arbitration.AVAILABLE);
        assertEquals(TaskRemoval.RETAIN, control.removal(app, true));
        assertEquals(TaskRemoval.RETAIN, control.removal(app, false));
        assertTrue(control.retain(app, ":push"));
        assertTrue(control.retain(app, app.pkg()));
        control.recordStop(new Stop(app, Kind.PROCESS, ":push"));
        assertFalse(control.retain(app, ":push"));
        assertTrue(control.retain(app, app.pkg()));
        configure(Mode.DENY);
        assertEquals(TaskRemoval.STOP_PACKAGE, control.removal(app, true));
        assertEquals(TaskRemoval.NATIVE, control.removal(app, false));
        assertEquals(TaskRemoval.NATIVE, control.removal(unrelated, true));
        assertEquals(TaskRemoval.NATIVE, control.removal(new Identity(app.pkg(), app.uid(), 11), true));
    }

    @Test public void actualUserRemovalStopsThePackageEvenWithAnotherCard() throws Exception {
        configure(Mode.DENY);
        control.arbitration(Arbitration.AVAILABLE);
        control.restoreCards(Map.of(1, app.uid(), 2, app.uid(), 3, unrelated.uid()));
        var dismissal = control.cardRemoved(1, app);
        assertNotNull(dismissal);
        assertTrue(control.hasCard(2, app.uid()));
        assertNull(control.cardRemoved(1, null)); // Native detach can emit a duplicate.
        assertNull(control.cardRemoved(2, app)); // Clear all can remove two cards in one operation.
        assertTrue(control.hasCard(3, unrelated.uid()));
        assertTrue(StartupExecution.stopAfterRemoval(control, dismissal, target -> assertEquals(app, target)));
        assertFalse(StartupExecution.stopAfterRemoval(control, dismissal, target -> fail("Duplicate stop")));
        control.cardAdded(4, app.uid());
        assertNull(control.cardRemoved(4, null)); // System trim of the last card.
        assertNull(control.cardRemoved(4, app)); // A card that is already gone cannot authorize a stop.
    }

    @Test public void manualStopsAndThanoxTakePrecedenceOverSavedSettings() {
        configure(Mode.ALLOW);
        assertEquals(Mode.NATIVE, control.launch(app, null, null, Origin.SELF_START));
        control.arbitration(Arbitration.AVAILABLE);
        var service = new Stop(app, Kind.SERVICE, "example.target/.Push");
        control.recordStop(service);
        var previousStop = new Stop(app, Kind.PACKAGE, "");
        control.recordStop(previousStop);
        control.recordStop(new Stop(app, Kind.PACKAGE, ""));
        assertEquals(Mode.DENY, control.launch(app, null, null, Origin.SELF_START));
        assertFalse(control.resume(previousStop));
        assertTrue(control.resume(control.packageStop(app)));
        assertEquals(Mode.DENY, control.launch(app, service.name(), null, Origin.ACTIVE_SESSION));
        assertEquals(Mode.ALLOW, control.launch(app, "example.target/.Music", null, Origin.SELF_START));
        control.arbitration(Arbitration.THANOX);
        assertEquals(Arbitration.THANOX, control.arbitration());
        configure(Mode.ALLOW); // A stale settings read cannot restore enabled switches.
        assertEquals(TaskRemoval.NATIVE, control.removal(app, true));
        assertEquals(Mode.NATIVE, control.launch(app, service.name(), null, Origin.SELF_START));
        control.arbitration(Arbitration.UNKNOWN);
        assertEquals(Mode.NATIVE, control.launch(app, null, null, Origin.SELF_START));
        control.arbitration(Arbitration.AVAILABLE);
        assertEquals(Mode.DENY, control.launch(app, null, null, Origin.SELF_START));
        assertEquals(TaskRemoval.STOP_PACKAGE, control.removal(app, true));
    }

    @Test public void dismissalCannotOutliveReopenSwitchChangeOrYield() {
        configure(Mode.DENY);
        control.arbitration(Arbitration.AVAILABLE);
        var first = removeCard(1);
        assertNull(control.cardRemoved(1, app));
        control.visible(app);
        assertFalse(control.takeDismissal(first));
        var second = removeCard(2);
        configure(Mode.ALLOW);
        configure(Mode.DENY);
        assertFalse(control.takeDismissal(second));
        var third = removeCard(3);
        control.arbitration(Arbitration.THANOX);
        control.arbitration(Arbitration.AVAILABLE);
        assertFalse(control.takeDismissal(third));
        assertTrue(control.takeDismissal(removeCard(4)));
    }

    @Test public void cardChangesDoNotRevokeDismissalButSelectingTheInputMethodDoes() {
        configure(Mode.DENY);
        control.arbitration(Arbitration.AVAILABLE);
        var first = removeCard(1);
        control.cardAdded(2, app.uid());
        assertTrue(control.takeDismissal(first));
        var second = control.cardRemoved(2, app);
        control.selectInputMethod(app.pkg());
        assertFalse(control.takeDismissal(second));
        assertTrue(control.retain(app, ":input"));
        control.selectInputMethod(null);
        assertEquals(Mode.DENY, control.launch(app, null, null, Origin.SELF_START));
    }

    @Test public void unknownStopsSuspendGrantsWithoutDisablingAdmissionOrConfirmedDismissal() throws Exception {
        var saved = new Stop(app, Kind.SERVICE, "example.target/.Push");
        control.restoreStops(Set.of(saved), false);
        control.arbitration(Arbitration.AVAILABLE);
        configure(Mode.ALLOW);
        assertEquals(Mode.NATIVE, control.launch(app, null, null, Origin.SELF_START));
        assertEquals(Mode.DENY, control.launch(app, saved.name(), null, Origin.ASSOCIATED_WAKE));
        assertFalse(control.retain(app, app.pkg()));

        configure(Mode.DENY);
        assertEquals(Mode.DENY, control.launch(app, null, null, Origin.SELF_START));
        assertEquals(Mode.DENY, control.launch(app, null, null, Origin.ASSOCIATED_WAKE));
        assertEquals(Mode.NATIVE, control.launch(app, null, null, Origin.INTERACTION));
        assertEquals(TaskRemoval.NATIVE, control.removal(app, false));
        assertTrue(StartupExecution.stopAfterRemoval(control, removeCard(7), target -> assertEquals(app, target)));
    }

    @Test public void stoppingTheAppDoesNotLoseItsSavedAllowOrGrantProtectionToAStaleInstall() throws Exception {
        configure(Mode.ALLOW);
        control.arbitration(Arbitration.AVAILABLE);
        var stop = new Stop(app, Kind.APP, "");
        control.recordStop(stop);
        assertFalse(control.protectUid(app.uid()));
        assertEquals("native", StartupExecution.protect(control.protectUid(app.uid()), () -> "native", "kept"));
        assertTrue(control.resume(stop));
        assertEquals("kept", StartupExecution.protect(control.protectUid(app.uid()), () -> "native", "kept"));

        control.recordStop(stop);
        var replacement = new Identity(app.pkg(), app.uid(), app.installed() + 1);
        control.configure(new Settings(true, Set.of(app.pkg())), Map.of(app.uid(), replacement), true);
        assertTrue(control.retain(replacement, app.pkg()));
        assertFalse(control.retain(app, app.pkg()));
    }

    private Dismissal removeCard(int task) {
        control.cardAdded(task, app.uid());
        return control.cardRemoved(task, app);
    }
}
