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
        control.capability(Path.BROADCAST, Capability.READY);
        control.capability(Path.SERVICE_BIND, Capability.READY);
        control.capability(Path.RECENTS, Capability.READY);
    }

    private void configure(Mode mode) {
        control.configure(new Settings(true, mode == Mode.ALLOW ? Set.of(app.pkg()) : Set.of()),
                Map.of(app.uid(), app), true);
    }

    @Test public void oneSwitchControlsKnownBackgroundWorkButPreservesInteraction() {
        configure(Mode.ALLOW);
        control.arbitration(Arbitration.AVAILABLE);
        assertEquals(Mode.ALLOW, launch(Origin.SELF_START));
        assertEquals(Mode.ALLOW, launch(Origin.ASSOCIATED_WAKE));
        configure(Mode.DENY);
        assertEquals(Mode.DENY, launch(Origin.SELF_START));
        assertEquals(Mode.DENY, launch(Origin.ASSOCIATED_WAKE));
        assertEquals(Mode.NATIVE, launch(Origin.INTERACTION));
        assertEquals(Mode.NATIVE, launch(Origin.ACTIVE_SESSION));
        assertEquals(Mode.NATIVE, launch(Origin.HCE_UNRESOLVED));
        assertEquals(Mode.NATIVE, launch(Origin.EXISTING_CONNECTION));
        assertEquals(Mode.NATIVE, launch(Origin.UNKNOWN));
        assertEquals(Mode.NATIVE, control.launch(Path.SERVICE_BIND, unrelated, null, null, Origin.ASSOCIATED_WAKE));
    }

    @Test public void companionPresenceAndReconnectFollowTheSwitchWhileActualActionsKeepTheirSession() {
        String component = "example.target/example.target.DeviceService", process = app.pkg() + ":device";
        control.arbitration(Arbitration.AVAILABLE);
        configure(Mode.DENY);
        assertEquals(Mode.NATIVE, control.launch(Path.COMPANION_BIND, app, component, process, Origin.ASSOCIATED_WAKE));
        control.capability(Path.COMPANION_BIND, Capability.READY);

        assertEquals(Mode.DENY, control.launch(Path.COMPANION_BIND, app, component, process, Origin.ASSOCIATED_WAKE));
        assertEquals(Mode.NATIVE, control.launch(Path.COMPANION_BIND, app, component, process, Origin.ACTIVE_SESSION));
        assertEquals(Mode.NATIVE, control.launch(Path.COMPANION_BIND, app, component, process, Origin.EXISTING_CONNECTION));
        assertEquals(Mode.DENY, control.launch(Path.COMPANION_BIND, app, component, process, Origin.ASSOCIATED_WAKE));

        configure(Mode.ALLOW);
        assertEquals(Mode.ALLOW, control.launch(Path.COMPANION_BIND, app, component, process, Origin.ASSOCIATED_WAKE));
        var stop = new Stop(app, Kind.PROCESS, process);
        control.recordStop(stop);
        assertEquals(Mode.DENY, control.launch(Path.COMPANION_BIND, app, component, process, Origin.ASSOCIATED_WAKE));
        assertEquals(Mode.DENY, control.launch(Path.COMPANION_BIND, app, component, process, Origin.ACTIVE_SESSION));
        assertTrue(control.resume(stop));
        assertEquals(Mode.ALLOW, control.launch(Path.COMPANION_BIND, app, component, process, Origin.ASSOCIATED_WAKE));

        control.arbitration(Arbitration.THANOX);
        assertEquals(Mode.NATIVE, control.launch(Path.COMPANION_BIND, app, component, process, Origin.ASSOCIATED_WAKE));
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

    @Test public void confirmedDismissalsOfTheSamePackageConsumeOneNativeStop() {
        configure(Mode.DENY);
        control.arbitration(Arbitration.AVAILABLE);
        var dismissal = control.cardDismissed(app);
        assertNotNull(dismissal);
        assertNull(control.cardDismissed(app)); // Clear all can remove two confirmed cards in one operation.
        assertNull(control.cardDismissed(unrelated));
        assertEquals(StartupExecution.StopReceipt.OUTCOME_UNKNOWN, StartupExecution.stopAfterRemoval(control, dismissal, target -> {
            assertEquals(app, target);
            return StartupExecution.StopReceipt.OUTCOME_UNKNOWN;
        }));
        assertEquals(StartupExecution.StopReceipt.NOT_ISSUED, StartupExecution.stopAfterRemoval(control, dismissal, target -> {
            throw new AssertionError("An uncertain stop must not be sent again");
        }));
    }

    @Test public void manualStopsAndThanoxTakePrecedenceOverSavedSettings() {
        configure(Mode.ALLOW);
        assertEquals(Mode.NATIVE, launch(Origin.SELF_START));
        control.arbitration(Arbitration.AVAILABLE);
        var service = new Stop(app, Kind.SERVICE, "example.target/.Push");
        control.recordStop(service);
        var previousStop = new Stop(app, Kind.PACKAGE, "");
        control.recordStop(previousStop);
        control.recordStop(new Stop(app, Kind.PACKAGE, ""));
        assertEquals(Mode.DENY, launch(Origin.SELF_START));
        assertFalse(control.resume(previousStop));
        assertTrue(control.resume(control.packageStop(app)));
        assertEquals(Mode.DENY, control.launch(Path.SERVICE_BIND, app, service.name(), null, Origin.ACTIVE_SESSION));
        assertEquals(Mode.ALLOW, control.launch(Path.SERVICE_BIND, app, "example.target/.Music", null, Origin.SELF_START));
        control.arbitration(Arbitration.THANOX);
        assertEquals(Arbitration.THANOX, control.arbitration());
        configure(Mode.ALLOW); // A stale settings read cannot restore enabled switches.
        assertEquals(TaskRemoval.NATIVE, control.removal(app, true));
        assertEquals(Mode.NATIVE, control.launch(Path.SERVICE_BIND, app, service.name(), null, Origin.SELF_START));
        control.arbitration(Arbitration.UNKNOWN);
        assertEquals(Mode.NATIVE, launch(Origin.SELF_START));
        finishHandoff();
        assertEquals(Mode.DENY, launch(Origin.SELF_START));
        assertEquals(TaskRemoval.STOP_PACKAGE, control.removal(app, true));
    }

    @Test public void dismissalCannotOutliveReopenSwitchChangeOrYield() {
        configure(Mode.DENY);
        control.arbitration(Arbitration.AVAILABLE);
        var first = control.cardDismissed(app);
        assertNull(control.cardDismissed(app));
        control.visible(app);
        assertFalse(control.takeDismissal(first));
        var second = control.cardDismissed(app);
        configure(Mode.ALLOW);
        configure(Mode.DENY);
        assertFalse(control.takeDismissal(second));
        var third = control.cardDismissed(app);
        control.arbitration(Arbitration.THANOX);
        finishHandoff();
        assertFalse(control.takeDismissal(third));
        assertTrue(control.takeDismissal(control.cardDismissed(app)));
    }

    @Test public void inputMethodSelectionRevokesOnlyTheMatchingInstallationsDismissal() {
        configure(Mode.DENY);
        control.arbitration(Arbitration.AVAILABLE);
        var dismissal = control.cardDismissed(app);
        control.selectInputMethod(app);
        assertFalse(control.takeDismissal(dismissal));
        assertTrue(control.retain(app, ":input"));
        var replacement = new Identity(app.pkg(), app.uid(), app.installed() + 1);
        control.configure(new Settings(true, Set.of()), Map.of(app.uid(), replacement), true);
        assertFalse(control.retain(replacement, ":input"));
        assertNull(control.arbitrationReport().inputMethod());
        control.selectInputMethod(null);
        assertEquals(Mode.DENY, control.launch(Path.SERVICE_BIND, replacement, null, null, Origin.SELF_START));
    }

    @Test public void unknownStopsSuspendGrantsWithoutDisablingAdmissionOrConfirmedDismissal() throws Exception {
        var saved = new Stop(app, Kind.SERVICE, "example.target/.Push");
        control.restoreStops(Set.of(saved), false);
        control.arbitration(Arbitration.AVAILABLE);
        configure(Mode.ALLOW);
        assertEquals(Mode.NATIVE, launch(Origin.SELF_START));
        assertEquals(Mode.DENY, control.launch(Path.SERVICE_BIND, app, saved.name(), null, Origin.ASSOCIATED_WAKE));
        assertFalse(control.retain(app, app.pkg()));

        configure(Mode.DENY);
        assertEquals(Mode.DENY, launch(Origin.SELF_START));
        assertEquals(Mode.DENY, launch(Origin.ASSOCIATED_WAKE));
        assertEquals(Mode.NATIVE, launch(Origin.INTERACTION));
        assertEquals(TaskRemoval.NATIVE, control.removal(app, false));
        assertEquals(StartupExecution.StopReceipt.NATIVE_RETURNED,
                StartupExecution.stopAfterRemoval(control, control.cardDismissed(app), target -> {
                    assertEquals(app, target);
                    return StartupExecution.StopReceipt.NATIVE_RETURNED;
                }));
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

    @Test public void staleStatusAckCannotRetakeControlOrClearAnotherActivation() {
        configure(Mode.ALLOW);
        control.arbitration(Arbitration.AVAILABLE);
        assertTrue(control.serviceRegistryChanged(true));
        assertEquals(Mode.NATIVE, launch(Origin.SELF_START));
        control.arbitration(Arbitration.THANOX);
        var active = control.arbitrationReport();
        assertTrue(active.reset());
        control.arbitration(Arbitration.AVAILABLE);
        assertFalse(control.arbitrationSaved(active));
        assertFalse(control.configurationLoaded(true));
        var release = control.arbitrationReport();
        assertTrue(release.reset());
        assertTrue(control.arbitrationSaved(release));
        control.serviceRegistryChanged(true);
        assertFalse(control.configurationLoaded(true));
        assertFalse(control.arbitrationSaved(control.arbitrationReport()));
        control.arbitration(Arbitration.THANOX);
        assertTrue(control.arbitrationReport().reset());
        assertFalse(control.arbitrationSaved(release));
        assertEquals(Arbitration.THANOX, control.arbitrationReport().status());
    }

    @Test public void missingProtectionDoesNotBecomeMissingAdmissionOrAFalseRejection() {
        configure(Mode.DENY);
        control.arbitration(Arbitration.AVAILABLE);
        control.capability(Path.FREEZER, Capability.UNAVAILABLE);
        assertEquals(Capability.UNKNOWN, control.capability(Path.JOB_ADMISSION));
        assertEquals(Mode.NATIVE, control.launch(Path.JOB_ADMISSION, app, null, null, Origin.SELF_START));
        control.capability(Path.JOB_ADMISSION, Capability.READY);
        assertEquals(Mode.DENY, control.launch(Path.JOB_ADMISSION, app, null, null, Origin.SELF_START));
        assertEquals(Mode.DENY, launch(Origin.SELF_START));
        assertEquals(TaskRemoval.STOP_PACKAGE, control.removal(app, true));
        var pending = control.cardDismissed(app);
        control.capability(Path.RECENTS, Capability.UNAVAILABLE);
        control.capability(Path.RECENTS, Capability.READY);
        assertFalse(control.takeDismissal(pending));
    }

    private Mode launch(Origin origin) { return control.launch(Path.SERVICE_BIND, app, null, null, origin); }

    private void finishHandoff() {
        control.arbitration(Arbitration.AVAILABLE);
        assertEquals(Arbitration.UNKNOWN, control.arbitrationReport().status());
        assertTrue(control.arbitrationSaved(control.arbitrationReport()));
        assertFalse(control.configurationLoaded(false));
        configure(Mode.DENY);
        assertTrue(control.configurationLoaded(true));
    }
}
