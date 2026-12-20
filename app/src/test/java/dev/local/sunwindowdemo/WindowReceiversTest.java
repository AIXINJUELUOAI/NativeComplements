package dev.local.sunwindowdemo;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Handler;
import android.os.Looper;
import java.util.ArrayList;
import java.util.List;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public class WindowReceiversTest {
    private static final class Host extends ContextWrapper {
        final List<BroadcastReceiver> added = new ArrayList<>();
        final List<Integer> removed = new ArrayList<>();
        final Handler worker = new Handler(Looper.getMainLooper());

        Host() { super(RuntimeEnvironment.getApplication()); }
        @Override public Intent registerReceiver(BroadcastReceiver receiver, IntentFilter filter,
                String permission, Handler scheduler, int flags) {
            assertSame(worker, scheduler);
            assertEquals(Context.RECEIVER_EXPORTED, flags);
            if (added.size() == 2) throw new SecurityException("registration denied");
            added.add(receiver);
            return null;
        }
        @Override public void unregisterReceiver(BroadcastReceiver receiver) {
            int index = added.indexOf(receiver);
            removed.add(index);
            if (index == 1) throw new IllegalArgumentException("already removed");
        }
    }

    @Test public void registrationFailureRollsBackPreviousReceiversAndRejectsLateDelivery() {
        var host = new Host();
        var inputs = new WindowReceivers(host, host.worker);
        var filter = new IntentFilter("test.input");
        WindowReceivers.Input unexpected = (uid, intent) -> fail("event without a live worker");
        inputs.listen(filter, Context.RECEIVER_EXPORTED, unexpected);
        inputs.listen(filter, Context.RECEIVER_EXPORTED, unexpected);
        host.added.get(0).onReceive(host, new Intent("test.input"));
        assertThrows(SecurityException.class, () -> inputs.listen(filter, Context.RECEIVER_EXPORTED, unexpected));
        inputs.close();
        assertEquals(List.of(1, 0), host.removed);
        assertThrows(IllegalStateException.class, inputs::activate);
        host.added.get(0).onReceive(host, new Intent("test.input"));
    }

    @Test public void activationAllowsOnlyRegisteredActionsAndOneLifetime() {
        var host = new Host();
        var inputs = new WindowReceivers(host, host.worker);
        var actions = new ArrayList<String>();
        inputs.listen(new IntentFilter("test.input"), Context.RECEIVER_EXPORTED,
                (uid, intent) -> actions.add(intent.getAction()));
        inputs.activate();
        var receiver = host.added.get(0);
        receiver.onReceive(host, new Intent("other"));
        receiver.onReceive(host, new Intent("test.input"));
        inputs.close();
        receiver.onReceive(host, new Intent("test.input"));
        assertEquals(List.of("test.input"), actions);
        assertEquals(List.of(0), host.removed);
    }
}
