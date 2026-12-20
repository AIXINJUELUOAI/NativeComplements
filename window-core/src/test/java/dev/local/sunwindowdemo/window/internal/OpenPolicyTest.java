package dev.local.sunwindowdemo.window.internal;

import dev.local.sunwindowdemo.contracts.WindowLauncher.Status;
import org.junit.Test;
import static org.junit.Assert.*;

public class OpenPolicyTest {
    @Test public void onlyAnExplicitUndispatchedFailureAllowsResend() {
        for (int flags = 0; flags < 8; flags++) {
            var result = OpenPolicy.reply((flags & 1) != 0, (flags & 2) != 0, (flags & 4) != 0, 77);
            assertEquals(flags == 0, result.status() == Status.REJECTED);
            assertEquals((flags & 2) != 0, result.status() == Status.SUPERSEDED);
            assertEquals(flags == 4 ? 77 : -1, result.taskId());
        }
    }
}
