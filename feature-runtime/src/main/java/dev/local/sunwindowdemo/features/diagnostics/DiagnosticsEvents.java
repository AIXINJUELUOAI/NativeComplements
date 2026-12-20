package dev.local.sunwindowdemo.features.diagnostics;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.atomic.AtomicBoolean;

/** One process, one serial worker. Hook callers only offer validated events and request work. */
final class DiagnosticsEvents {
    interface Destination {
        void observe(Runnable changed);
        boolean recording();
        void send(String batch);
    }
    @FunctionalInterface interface Worker { void after(long delayMs, Runnable action); }

    private final String source;
    private final Worker worker;
    private final Destination destination;
    private final AtomicBoolean refreshPending = new AtomicBoolean();
    private final AtomicBoolean flushPending = new AtomicBoolean();
    private volatile ArrayBlockingQueue<String> session;
    private volatile long connectDelay;
    // Worker only. No periodic wakeup when idle, including after a permanent connection failure.
    private boolean observing, retryPending;
    private int attempts;

    DiagnosticsEvents(String source, Worker worker, Destination destination) {
        this.source = source;
        this.worker = worker;
        this.destination = destination;
    }

    void event(String caller, String event, String exception) {
        if (!source.equals(caller) || !DiagnosticsBuffer.valid(caller, event, exception)) return;
        var events = session;
        if (events != null) {
            events.offer(source + ":" + event + ":" + exception);
            requestFlush();
        } else {
            long delay = connectDelay;
            if (delay >= 0) requestRefresh(delay);
        }
    }

    private void requestRefresh(long delay) {
        if (refreshPending.compareAndSet(false, true)) worker.after(delay, () -> {
            // Notifications arriving during the read must trigger one more read.
            connectDelay = -1;
            refreshPending.set(false);
            refresh();
        });
    }

    private void refresh() {
        try {
            if (!observing) {
                destination.observe(() -> requestRefresh(0));
                observing = true;
            }
            if (!destination.recording()) {
                session = null;
                attempts = 0;
            } else if (session == null) {
                var next = new ArrayBlockingQueue<String>(64);
                next.offer(source + ":process_loaded:");
                session = next;
                requestFlush();
            }
        } catch (RuntimeException | LinkageError failure) { unavailable(); }
    }

    private void unavailable() {
        session = null;
        if (retryPending) {
            // A notification may have recovered and failed again while the old timer was pending.
            if (attempts == 0) attempts = 1;
            return;
        }
        if (attempts >= 3) {
            connectDelay = 30_000;
            return;
        }
        retryPending = true;
        worker.after(1000L << attempts++, () -> {
            retryPending = false;
            if (attempts > 0 && session == null) refresh();
        });
    }

    private void requestFlush() {
        if (!flushPending.compareAndSet(false, true)) return;
        worker.after(500, () -> {
            try {
                var events = session;
                if (events == null) return;
                var batch = new StringBuilder();
                for (int i = 0; i < 32; i++) {
                    String line = events.poll();
                    if (line == null) break;
                    batch.append(line).append('\n');
                }
                if (batch.length() > 0) {
                    destination.send(batch.toString());
                    // Reading state does not prove that events can be written.
                    attempts = 0;
                }
            } catch (RuntimeException | LinkageError failure) {
                unavailable();
            } finally {
                flushPending.set(false);
                var remaining = session;
                if (remaining != null && !remaining.isEmpty()) requestFlush();
            }
        });
    }
}
