package dev.local.sunwindowdemo.features.minusone;

import org.junit.Test;
import static org.junit.Assert.*;

public class MinusOneGesturesTest {
    @Test public void duplicateDownFromTheOtherInputPathDoesNotRestartTheStream() {
        var stream = new MinusOneGestures.PointerStream();
        assertFalse(stream.canResume(100));
        stream.begin(100);
        assertTrue(stream.isDuplicateDown(100));
        assertTrue(stream.isDuplicateDown(99));
        assertFalse(stream.isDuplicateDown(101));
        assertTrue(stream.canResume(101));
    }

    @Test public void wakeRecoveryOnlyTreatsInputStartedAfterSleepAsFresh() {
        var stream = new MinusOneGestures.PointerStream();
        stream.begin(100);
        assertFalse(stream.activeSince(200));
        stream.begin(210);
        stream.finish(100);
        assertTrue(stream.activeSince(200));
        stream.finish(210);
        assertFalse(stream.activeSince(200));
    }
}
