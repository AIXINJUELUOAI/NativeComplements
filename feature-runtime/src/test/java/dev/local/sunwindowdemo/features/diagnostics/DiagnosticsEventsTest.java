package dev.local.sunwindowdemo.features.diagnostics;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.PriorityQueue;
import org.junit.Test;
import static org.junit.Assert.*;

public class DiagnosticsEventsTest implements DiagnosticsEvents.Destination {
    private record Task(long due, Runnable run) {}
    private final PriorityQueue<Task> work = new PriorityQueue<>(Comparator.comparingLong(Task::due));
    private final ArrayList<String> batches = new ArrayList<>();
    private long now;
    private final DiagnosticsEvents events = new DiagnosticsEvents("system",
            (delay, task) -> work.add(new Task(now + delay, task)), this);
    private Runnable changed;
    private int failures, registrations, reads;
    private boolean enabled, changeDuringRead, eventDuringWrite, failWrite;
    private void runNext() {
        var task = work.remove();
        now = task.due();
        task.run().run();
    }
    private void event() { events.event("system", "window_opened", ""); }
    @Override public void observe(Runnable notify) {
        ++registrations;
        if (failures-- > 0) throw new IllegalStateException("not ready");
        changed = notify;
    }
    @Override public boolean recording() {
        ++reads;
        if (changeDuringRead) {
            changeDuringRead = false;
            enabled = true;
            changed.run();
            return false;
        }
        return enabled;
    }
    @Override public void send(String batch) {
        DiagnosticsBuffer.batch("system", batch);
        if (failWrite) throw new IllegalStateException();
        batches.add(batch);
        if (eventDuringWrite) {
            eventDuringWrite = false;
            event();
        }
    }

    @Test public void retriesBootFailureWithoutIdlePollingOrDuplicateObservers() {
        failures = 1;
        for (int i = 0; i < 200; i++) event();
        assertEquals(1, work.size());
        assertEquals(0, registrations);
        runNext();
        runNext();
        assertEquals(2, registrations);
        assertEquals(1, reads);
        event();
        assertTrue(work.isEmpty());
        changeDuringRead = true;
        for (int i = 0; i < 100; i++) changed.run();
        assertEquals(1, work.size());
        runNext();
        runNext();
        assertEquals(3, reads);
        assertEquals(2, registrations);
        runNext();
        assertEquals("system:process_loaded:\n", batches.get(0));
        assertTrue(work.isEmpty());
    }

    @Test public void permanentFailureStopsAndSubsequentEventsCanReconnect() {
        failures = 4;
        event();
        for (int i = 0; i < 4; i++) runNext();
        assertTrue(work.isEmpty());
        event();
        event();
        assertEquals(1, work.size());
        assertEquals(30_000, work.peek().due() - now);
        runNext();
        assertEquals(1, reads);
        assertTrue(work.isEmpty());
    }

    @Test public void batchesAreBoundedAndStopDiscardsPendingSession() {
        enabled = true;
        event();
        runNext();
        for (int i = 0; i < 100; i++) event();
        assertEquals(1, work.size());
        runNext();
        runNext();
        assertEquals(2, batches.size());
        assertEquals(64, batches.stream().mapToLong(batch -> batch.lines().count()).sum());
        eventDuringWrite = true;
        event();
        runNext();
        assertEquals(1, work.size());
        enabled = false;
        changed.run();
        runNext();
        runNext();
        assertEquals(3, batches.size());
        assertTrue(work.isEmpty());
        enabled = true;
        changed.run();
        runNext();
        runNext();
        assertEquals("system:process_loaded:\n", batches.get(3));
    }

    @Test public void failedSendNeverReplaysOldEventsOrChangesSource() {
        enabled = true;
        event();
        runNext();
        event();
        failWrite = true;
        runNext();
        assertTrue(batches.isEmpty());
        failWrite = false;
        runNext();
        events.event("phone", "sms_allowed", "");
        events.event("system", "unknown", "");
        runNext();
        assertEquals("system:process_loaded:\n", batches.get(0));
        assertTrue(work.isEmpty());
    }

    @Test public void readableStateCannotRestartTheRetryBudgetForABrokenWriteEndpoint() {
        enabled = true;
        failWrite = true;
        event();
        // Initial read and send, then three attempts with 1, 2 and 4 seconds of backoff.
        for (int i = 0; i < 8; i++) runNext();
        assertEquals(4, reads);
        assertEquals(9000, now);
        assertTrue(work.isEmpty());
        failWrite = false;
        event();
        assertEquals(30_000, work.peek().due() - now);
        runNext();
        runNext();
        assertEquals(java.util.List.of("system:process_loaded:\n"), batches);
        assertTrue(work.isEmpty());
    }

    @Test public void secondFailureCanReuseThePendingRetryAfterAnEarlyRecovery() {
        enabled = true;
        failWrite = true;
        event();
        runNext();
        runNext();
        changed.run();
        runNext();
        runNext();
        assertEquals(1, work.size());
        failWrite = false;
        runNext();
        runNext();
        assertEquals(3, reads);
        assertEquals("system:process_loaded:\n", batches.get(0));
        assertTrue(work.isEmpty());
    }
}
