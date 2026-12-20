package dev.local.sunwindowdemo.audio.internal;

import org.junit.Test;
import static org.junit.Assert.*;

public class GainStateTest {
    @Test public void previewDoesNotCommitAndReleaseHandsBackAllNativeWrites() {
        var state = new GainState();
        state.commitBase(.8f);
        assertEquals(.4f, state.gain(.5f), 0f);
        assertTrue(state.changeGain(.5f));
        assertEquals(.8f, state.mute(false), 0f);
        state.commitGain(.5f);
        state.commitMute(true);
        assertEquals(0f, state.external(.25f), 0f);
        state.commitBase(.25f);
        assertEquals(.125f, state.mute(false), 0f);
        state.release();
        assertFalse(state.changeGain(1f));
        assertFalse(state.changeMute(false));
        assertEquals(.3f, state.external(.3f), 0f);
    }
}
