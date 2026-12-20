package dev.local.sunwindowdemo.window.runtime;

import dev.local.sunwindowdemo.contracts.WindowLauncher;
import dev.local.sunwindowdemo.foundation.LatestOperation;
import dev.local.sunwindowdemo.foundation.Operation;
import dev.local.sunwindowdemo.window.internal.OpenPolicy;
import java.util.HashSet;
import java.util.Set;
import java.util.function.Consumer;

/** One observation per send, so unrelated targets never cancel each other's receipts. */
public final class WindowCommands {
    private WindowCommands() {}

    @FunctionalInterface public interface Reply {
        void complete(boolean handled, boolean superseded, boolean dispatched, int taskId);
    }
    @FunctionalInterface public interface Send {
        void dispatch(Reply reply);
    }
    @FunctionalInterface public interface Timeout {
        Operation after(long delayMs, Runnable task);
    }

    // A failed cancellation must not replace a dispatch verdict or block another release.
    private static void release(Operation handle) {
        try { handle.close(); }
        catch (RuntimeException | LinkageError ignored) {}
    }

    /** A SystemUI session may own several concurrent notification clicks. */
    public static final class Scope implements Operation {
        private final Set<LatestOperation.Ticket> waiting = new HashSet<>();
        private boolean closed;

        public void open(WindowLauncher launcher, String pkg, Consumer<WindowLauncher.Result> completion) {
            if (closed) return;
            var ticket = new LatestOperation().begin();
            waiting.add(ticket);
            try {
                var handle = launcher.open(pkg, result -> {
                    if (!waiting.remove(ticket)) return;
                    release(ticket);
                    if (!closed) completion.accept(result);
                });
                if (ticket.current()) ticket.attach(handle);
                else release(handle);
            } catch (RuntimeException | LinkageError failure) {
                waiting.remove(ticket);
                release(ticket);
                throw failure;
            }
        }

        @Override public void close() {
            closed = true;
            var pending = Set.copyOf(waiting);
            waiting.clear();
            for (var ticket : pending) release(ticket);
        }
    }

    public static Operation observe(Send send, Timeout timeout, Consumer<WindowLauncher.Result> completion) {
        var receipt = new Receipt(completion);
        try {
            if (timeout != null) {
                var timer = timeout.after(15000, receipt::expire);
                if (receipt.completion == null) { release(timer); return Operation.NONE; }
                receipt.timer = timer;
            }
            send.dispatch(receipt);
            return receipt;
        } catch (RuntimeException | LinkageError failure) {
            receipt.close();
            throw failure;
        }
    }

    private static final class Receipt implements Reply, Operation {
        private Consumer<WindowLauncher.Result> completion;
        private Operation timer = Operation.NONE;

        Receipt(Consumer<WindowLauncher.Result> completion) { this.completion = completion; }
        @Override public void complete(boolean handled, boolean superseded, boolean dispatched, int taskId) {
            finish(OpenPolicy.reply(handled, superseded, dispatched, taskId));
        }
        void expire() { finish(new WindowLauncher.Result(WindowLauncher.Status.TIMED_OUT, -1)); }
        void finish(WindowLauncher.Result result) {
            var callback = completion;
            if (callback == null) return;
            close();
            callback.accept(result);
        }
        @Override public void close() {
            completion = null;
            var old = timer;
            timer = Operation.NONE;
            release(old);
        }
    }
}
