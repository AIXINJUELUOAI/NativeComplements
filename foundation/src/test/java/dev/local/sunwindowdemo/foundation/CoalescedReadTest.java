package dev.local.sunwindowdemo.foundation;

import java.util.ArrayList;
import org.junit.Test;
import static org.junit.Assert.*;

public class CoalescedReadTest {
    @Test public void burstQueuesOnlyOneFollowUpAndCannotPublishAnOldResult() {
        var tickets = new ArrayList<CoalescedRead.Ticket>();
        var reads = new CoalescedRead(tickets::add);
        reads.request();
        var old = tickets.get(0);
        assertTrue(old.current());
        for (int i = 0; i < 1000; i++) reads.request();
        assertFalse(old.current());
        assertEquals(1, tickets.size());
        assertFalse(old.finish());
        assertFalse(old.finish());
        assertEquals(2, tickets.size());
        assertTrue(tickets.get(1).finish());
        assertFalse(tickets.get(1).finish());
        reads.request();
        reads.request();
        reads.close();
        reads.close();
        reads.request();
        assertFalse(tickets.get(2).finish());
        assertEquals(3, tickets.size());
    }

    @Test public void rejectedSubmissionDoesNotBlockSynchronousRetry() {
        int[] count = {0};
        var reads = new CoalescedRead(ticket -> {
            if (++count[0] == 1) throw new IllegalStateException();
            assertTrue(ticket.finish());
        });
        assertThrows(IllegalStateException.class, reads::request);
        reads.request();
        reads.request();
        assertEquals(3, count[0]);
    }
}
