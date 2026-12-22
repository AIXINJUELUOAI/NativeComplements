package dev.local.sunwindowdemo.features.darkaod;

import java.util.ArrayList;
import org.junit.Test;
import static org.junit.Assert.*;

public class DarkAodRuntimeTest {
    @Test public void failedSchedulingDoesNotLatchAnUnarmedDeadline() {
        int[] attempts = {0};
        var runtime = new DarkAodRuntime((at, due) -> {
            if (++attempts[0] == 1) throw new IllegalStateException();
            return () -> {};
        }, () -> 100, () -> fail("Unexpected transition"));
        runtime.configure(true, 1, 5);
        runtime.sample(0);
        assertThrows(IllegalStateException.class, runtime::schedule);
        runtime.schedule();
        runtime.schedule();
        assertEquals(2, attempts[0]);
        assertFalse(runtime.isDark());
    }

    @Test public void staleAlarmCannotActivateReplacement() {
        var callbacks = new ArrayList<Runnable>();
        long[] now = {100};
        int[] changes = {0};
        var runtime = new DarkAodRuntime((at, due) -> {
            assertEquals(now[0] + 10000, at);
            callbacks.add(due);
            return () -> {};
        }, () -> now[0], () -> changes[0]++);
        runtime.configure(true, 1, 5);
        runtime.sample(0);
        runtime.schedule();
        runtime.schedule();
        runtime.reset();
        now[0] = 300;
        runtime.sample(0);
        runtime.schedule();
        now[0] += 10000;
        callbacks.get(0).run();
        assertFalse(runtime.isDark());
        callbacks.get(1).run();
        callbacks.get(1).run();
        assertTrue(runtime.isDark());
        assertEquals(1, changes[0]);
    }
}
