package dev.local.sunwindowdemo.foundation;

import java.util.function.Consumer;

/**
 * One running read and at most one pending refresh. The serial owner calls request, finish
 * and close. A worker may check current before doing expensive or persistent work.
 */
public final class CoalescedRead implements Operation {
    private final Consumer<Ticket> start;
    private Ticket active;
    private boolean closed;

    public CoalescedRead(Consumer<Ticket> start) { this.start = start; }

    public void request() {
        if (closed) return;
        if (active != null) {
            active.current = false;
            return;
        }
        var ticket = new Ticket();
        active = ticket;
        try { start.accept(ticket); }
        catch (RuntimeException | Error failure) {
            ticket.current = false;
            if (active == ticket) active = null;
            throw failure;
        }
    }

    public final class Ticket {
        private volatile boolean current = true;
        private Ticket() {}
        public boolean current() { return current; }

        /** Exactly one completion may publish, even if the next read completes synchronously. */
        public boolean finish() {
            if (active != this) return false;
            active = null;
            boolean publish = current;
            current = false;
            if (!publish) request();
            return publish;
        }
    }

    @Override public void close() {
        closed = true;
        if (active != null) active.current = false;
        active = null;
    }
}
