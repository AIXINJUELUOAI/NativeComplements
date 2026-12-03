package dev.local.sunwindowdemo.features.bluetooth;

import java.util.HexFormat;
import org.junit.Test;
import static org.junit.Assert.*;

public class AncCalibrationTest {
    private static final EarbudControl.NoiseSetting DEEP = new EarbudControl.NoiseSetting(EarbudControl.Mode.ANC, EarbudControl.Strength.DEEP);
    private static final EarbudControl.NoiseSetting OPEN = new EarbudControl.NoiseSetting(EarbudControl.Mode.TRANSPARENCY);
    private static byte[] bytes(String hex) { return HexFormat.of().parseHex(hex); }
    private static void change(AncCalibration state, EarbudControl.NoiseSetting from,
                               EarbudControl.NoiseSetting to, String message) {
        state.beginWrite();
        assertNull(state.event(0x0204, bytes(message)));
        state.finishWrite(from, to, true);
    }

    @Test public void air4RequiresReadbackAndReturnTripBeforeTrustingEachPayload() {
        var state = new AncCalibration();
        assertNull(state.event(0x0204, bytes("03010104")));
        change(state, DEEP, OPEN, "03010104");
        assertNull(state.event(0x0204, bytes("03010104")));
        change(state, OPEN, DEEP, "03010110");
        assertEquals("", state.save());
        change(state, DEEP, OPEN, "03010104");
        assertEquals(OPEN, state.event(0x0204, bytes("03010104")));
        assertTrue(state.needsRead()); // One mapped mode does not establish a complete notification channel.
        change(state, OPEN, DEEP, "03010110");
        assertEquals(DEEP, state.event(0x0204, bytes("03010110")));
        assertFalse(state.needsRead());
        assertNull(state.event(0x0204, bytes("03010140")));
        assertTrue(state.needsRead());
        var restored = new AncCalibration();
        restored.restore(state.save(), EarbudModel.OPPO_AIR4_PRO);
        assertTrue(restored.needsRead()); // Reconnect must read before relying on this channel.
        assertEquals(OPEN, restored.event(0x0204, bytes("03010104")));
        restored.disconnected();
        assertTrue(restored.needsRead());
    }

    @Test public void waitsForAnEventArrivingAfterTheWriteAcknowledgement() throws Exception {
        var state = new AncCalibration();
        var sender = java.util.concurrent.Executors.newSingleThreadScheduledExecutor();
        try {
            for (int i = 0; i < 2; i++) {
                state.beginWrite();
                sender.schedule(() -> state.event(0x0204, bytes("03010104")), 20,
                        java.util.concurrent.TimeUnit.MILLISECONDS);
                assertTrue(state.awaitNotification(2000));
                state.finishWrite(DEEP, OPEN, true);
                if (i == 0) change(state, OPEN, DEEP, "03010110");
            }
            assertEquals(OPEN, state.event(0x0204, bytes("03010104")));
            state.beginWrite();
            assertFalse(state.awaitNotification(1));
            state.finishWrite(OPEN, DEEP, true);
        } finally { sender.shutdownNow(); }
    }

    @Test public void unrelatedAmbiguousFailedAndUnchangedWritesDoNotTrain() {
        var state = new AncCalibration();
        assertNull(AncCalibration.key(0x8204, bytes("03010104")));
        assertNull(AncCalibration.key(0x0204, bytes("03020104")));
        assertNull(AncCalibration.key(0x0204, bytes("030101")));
        assertNull(AncCalibration.key(0x0204, bytes("0301010400000000")));
        for (int i=0; i<3; i++) {
            state.beginWrite(); state.event(0x0204, bytes("03010104"));
            state.finishWrite(DEEP, OPEN, false);
            state.beginWrite(); state.event(0x0204, bytes("03010110"));
            state.finishWrite(DEEP, DEEP, true);
            state.beginWrite(); state.event(0x0204, bytes("03010104")); state.event(0x0204, bytes("03010110"));
            state.finishWrite(DEEP, OPEN, true);
        }
        assertEquals("", state.save());
    }

    @Test public void contradictoryReadbackInvalidatesSavedMappings() {
        var state = new AncCalibration();
        change(state, DEEP, OPEN, "03010104");
        change(state, OPEN, DEEP, "03010110");
        change(state, DEEP, OPEN, "03010104");
        assertFalse(state.save().isEmpty());
        change(state, OPEN, DEEP, "03010104");
        assertEquals("", state.save());
        assertTrue(state.needsRead());
        state.restore("03010104=INVALID:", EarbudModel.OPPO_AIR4_PRO);
        assertEquals("", state.save());
        state.restore("malformed", EarbudModel.OPPO_AIR4_PRO);
        assertEquals("", state.save());
    }
}
