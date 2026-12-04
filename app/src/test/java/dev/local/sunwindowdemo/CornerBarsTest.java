package dev.local.sunwindowdemo;

import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.LooperMode;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=35)
@LooperMode(LooperMode.Mode.PAUSED)
public class CornerBarsTest {
    @Test public void delayKeepsNativeUnlessTheSameStreamIsConfirmed(){
        CornerBars gate=new CornerBars();
        Handler handler=new Handler(Looper.getMainLooper());
        long down=SystemClock.uptimeMillis();
        AtomicInteger replay=new AtomicInteger();
        assertTrue(gate.defer(handler,new CornerBars.Stream(1,down),replay::incrementAndGet));
        assertTrue(gate.defer(handler,new CornerBars.Stream(2,down),replay::incrementAndGet));
        assertTrue(gate.defer(handler,new CornerBars.Stream(1,down-1),replay::incrementAndGet));
        assertEquals(0,replay.get());
        gate.confirm(1,down);
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(CornerBars.WAIT_MS));
        assertEquals(2,replay.get());
    }
}
