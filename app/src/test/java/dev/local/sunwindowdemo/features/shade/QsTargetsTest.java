package dev.local.sunwindowdemo.features.shade;

import org.junit.Test;
import static org.junit.Assert.*;

public class QsTargetsTest {
    static class Candidate {
        static void tile(int value) {}
        static void tile(long value) {}
    }
    @Test public void ambiguityCannotSelectAnArbitraryOverload() throws Exception {
        assertThrows(NoSuchMethodException.class, () -> QsTargets.unique(Candidate.class, m -> true));
        assertThrows(NoSuchMethodException.class, () -> QsTargets.unique(Candidate.class, m -> false));
        assertEquals(Candidate.class.getDeclaredMethod("tile", int.class),
                QsTargets.unique(Candidate.class, m -> m.getParameterTypes()[0] == int.class));
    }
    @Test public void disabledLayoutPreservesNativeSlotsAndUnits() {
        assertTrue(QsLayoutPolicy.nativeSlots(false, 0, 0));
        assertFalse(QsLayoutPolicy.nativeSlots(false, 0, 1));
        assertFalse(QsLayoutPolicy.compactBrightness(1, false));
        assertFalse(QsLayoutPolicy.bottom(1, 2));
        assertFalse(QsLayoutPolicy.slotBrightness(0, true, 1));
        assertTrue(QsLayoutPolicy.slotBrightness(0, true, 2));
        assertTrue(QsLayoutPolicy.slotBrightness(0, false, 1));
        assertTrue(QsLayoutPolicy.slotBrightness(1, true, 0));
        assertFalse(QsLayoutPolicy.slotBrightness(2, false, 2));
        long original = (2L << 32) | Float.floatToIntBits(10f);
        assertEquals((2L << 32) | Float.floatToIntBits(12f), QsLayoutPolicy.labelSize(original, 120));
        assertEquals(7L, QsLayoutPolicy.labelSize(7L, 120));
    }
}
