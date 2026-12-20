package dev.local.sunwindowdemo.audio.runtime;

import dev.local.sunwindowdemo.contracts.GainPort;
import java.util.ArrayList;
import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

public class PlayerGainTest {
    @Test public void failedWritesDoNotChangeEitherOwnersState() throws Throwable {
        var gain = new PlayerGain();
        var writes = new ArrayList<Float>();
        GainPort<Boolean> port = writes::add;
        gain.external(.8f, port);
        gain.mute(true, port);
        gain.gain(.5f, port);
        assertThrows(IllegalStateException.class, () ->
                gain.external(.6f, v -> { throw new IllegalStateException(); }));
        gain.mute(false, port);
        assertThrows(IllegalArgumentException.class, () -> gain.gain(Float.NaN, port));
        gain.release();
        gain.mute(true, port);
        gain.external(.3f, port);
        assertEquals(List.of(.8f, 0f, 0f, .4f, .3f), writes);
    }
}
