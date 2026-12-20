package dev.local.sunwindowdemo.window.runtime;

import dev.local.sunwindowdemo.contracts.WindowLauncher.*;
import java.util.ArrayList;
import org.junit.Test;
import static org.junit.Assert.*;

public class WindowCommandsTest {
    @Test public void replacingHostCancelsOnlyItsOutstandingObservations() {
        var old = new WindowCommands.Scope();
        var fresh = new WindowCommands.Scope();
        var replies = new ArrayList<WindowCommands.Reply>();
        var results = new ArrayList<Result>();
        dev.local.sunwindowdemo.contracts.WindowLauncher launch =
                (pkg, complete) -> WindowCommands.observe(replies::add, null, complete);
        old.open(launch, "first", results::add);
        old.open(launch, "second", results::add);
        fresh.open(launch, "third", results::add);
        replies.get(1).complete(true, false, false, -1);
        old.close();
        old.close();
        old.open(launch, "ignored", results::add);
        assertEquals(3, replies.size());
        replies.get(0).complete(false, false, false, -1);
        replies.get(2).complete(false, false, true, 44);
        assertEquals(java.util.List.of(new Result(Status.HANDLED, -1),
                new Result(Status.FAILED_AFTER_DISPATCH, 44)), results);
        fresh.close();
    }

    @Test public void synchronousCompletionMayCloseTheSessionBeforeHandleIsReturned() {
        var scope = new WindowCommands.Scope();
        int[] releases = {0};
        scope.open((pkg, complete) -> {
            complete.accept(new Result(Status.REJECTED, -1));
            complete.accept(new Result(Status.HANDLED, -1));
            return () -> {
                releases[0]++;
                throw new IllegalStateException("already completed");
            };
        }, "app", result -> {
            assertEquals(Status.REJECTED, result.status());
            scope.close();
        });
        assertEquals(1, releases[0]);
    }

    @Test public void oneBrokenTimerCannotLeakOtherWaitsOnShutdown() {
        var scope = new WindowCommands.Scope();
        var replies = new ArrayList<WindowCommands.Reply>();
        int[] released = {0};
        for (int i = 0; i < 4; i++) {
            scope.open((pkg, complete) -> WindowCommands.observe(replies::add, (ms, due) -> () -> {
                released[0]++;
                throw new IllegalStateException("timer unavailable");
            }, complete), "app", result -> fail("late result"));
        }
        scope.close();
        scope.close();
        replies.forEach(reply -> reply.complete(false, false, false, -1));
        assertEquals(4, released[0]);
    }

    @Test public void failedTimerCleanupCannotHideTheFinalDispatchVerdict() {
        var scope = new WindowCommands.Scope();
        var replies = new ArrayList<WindowCommands.Reply>();
        var results = new ArrayList<Result>();
        var alarms = new ArrayList<Runnable>();
        scope.open((pkg, complete) -> WindowCommands.observe(replies::add, (ms, due) -> {
            alarms.add(due);
            return () -> { throw new IllegalStateException("timer already gone"); };
        }, complete), "app", results::add);
        replies.get(0).complete(false, false, true, 45);
        alarms.get(0).run();
        replies.get(0).complete(false, false, false, -1);
        scope.close();
        assertEquals(java.util.List.of(new Result(Status.FAILED_AFTER_DISPATCH, 45)), results);
    }

    @Test public void lateRepliesCannotRetryAlreadyDispatchedNotifications() {
        var results = new ArrayList<Result>();
        WindowCommands.observe(reply -> {
            reply.complete(false, false, true, 42);
            reply.complete(false, false, false, -1);
        }, null, results::add);
        WindowCommands.observe(r -> r.complete(false, true, true, 42), null, results::add);
        WindowCommands.observe(r -> r.complete(true, false, true, 42), null, results::add);
        assertEquals(new Result(Status.FAILED_AFTER_DISPATCH, 42), results.get(0));
        assertEquals(new Result(Status.SUPERSEDED, -1), results.get(1));
        assertEquals(new Result(Status.HANDLED, -1), results.get(2));
        assertEquals(3, results.size());
    }

    @Test public void timeoutOrCancellationIsTerminal() {
        var results = new ArrayList<Result>();
        var deadlines = new ArrayList<Runnable>();
        var replies = new ArrayList<WindowCommands.Reply>();
        WindowCommands.Timeout timeout = (ms, due) -> {
            assertEquals(15000, ms);
            deadlines.add(due);
            return () -> deadlines.remove(due);
        };
        WindowCommands.observe(replies::add, timeout, results::add).close();
        assertTrue(deadlines.isEmpty());
        WindowCommands.observe(replies::add, timeout, results::add);
        deadlines.get(0).run();
        replies.forEach(r -> r.complete(true, false, true, 9));
        assertEquals(java.util.List.of(new Result(Status.TIMED_OUT, -1)), results);
        assertTrue(deadlines.isEmpty());
    }
}
