package dev.local.sunwindowdemo.foundation;

import org.junit.Test;
import static org.junit.Assert.*;

public class LatestOperationTest {
    @Test public void synchronousCompletionAndReentrantCancel() {
        var owner = new LatestOperation();
        int[] disposals = {0};
        var first = owner.begin();
        assertTrue(first.finish());
        first.attach(() -> disposals[0]++);
        var pending = owner.begin();
        pending.attach(() -> {
            disposals[0]++;
            assertFalse(pending.finish());
            owner.begin();
        });
        var replaced = owner.begin();
        assertFalse(replaced.current());
        assertFalse(pending.finish());
        assertTrue(owner.running());
        owner.close();
        owner.close();
        assertEquals(2, disposals[0]);
        assertFalse(owner.running());
    }
}
