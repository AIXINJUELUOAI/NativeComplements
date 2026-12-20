package dev.local.sunwindowdemo.foundation;

/** Single serial owner. Invalidate before cancellation: close() may call back synchronously. */
public final class LatestOperation implements Operation {
    private Ticket active;

    public final class Ticket implements Operation {
        private Operation resource;
        private Ticket() {}

        public boolean current() { return active == this; }

        /** A result or cancellation may have arrived before the operation returned its handle. */
        public void attach(Operation value) {
            if (resource != null) throw new IllegalStateException("Already attached");
            if (current()) resource = value;
            else value.close();
        }

        public boolean finish() {
            if (!current()) return false;
            active = null;
            var handle = resource;
            resource = null;
            if (handle != null) handle.close();
            return true;
        }

        @Override public void close() { finish(); }
    }

    public Ticket begin() {
        close();
        // A callback starting a new operation during cancellation takes precedence.
        Ticket next = new Ticket();
        if (active == null) active = next;
        return next;
    }

    public boolean running() { return active != null; }
    @Override public void close() { if (active != null) active.close(); }
}
