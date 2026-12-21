package dev.local.sunwindowdemo;

import dev.local.sunwindowdemo.features.desktop.DoubleTapGesture;
import org.junit.Test;
import static org.junit.Assert.*;
import static dev.local.sunwindowdemo.features.desktop.DoubleTapGesture.Action.*;

public class DesktopDoubleTapTest {
    private final DoubleTapGesture taps=new DoubleTapGesture();
    private boolean event(DoubleTapGesture.Action action,long time,float x,float y,boolean eligible){
        return taps.event(action,time,x,y,eligible,8,100,300,500);
    }
    private boolean tap(long time,float x){
        assertFalse(event(DOWN,time,x,100,true));
        return event(UP,time+40,x,100,true);
    }
    @Test public void actsOnlyOnSecondReleaseAndDoesNotChainThirdTap(){
        assertFalse(tap(100,100));
        assertFalse(event(DOWN,250,105,100,true));
        assertTrue(event(UP,290,105,100,true));
        assertFalse(event(UP,291,105,100,true));
        assertFalse(tap(400,105));
    }
    @Test public void rejectsLongPressMovementCancelMultiplePointersAndLostEligibility(){
        assertFalse(tap(100,100));
        event(DOWN,250,100,100,true);
        assertFalse(event(MOVE,280,120,100,true));
        assertFalse(event(UP,290,100,100,true));
        assertFalse(tap(400,100));
        event(DOWN,550,100,100,true);
        assertFalse(event(UP,1050,100,100,true));
        assertFalse(tap(1100,100));
        event(CANCEL,1200,100,100,true);
        assertFalse(tap(1250,100));
        taps.reset();assertFalse(tap(1500,100));
        event(DOWN,1600,100,100,false);
        assertFalse(event(UP,1640,100,100,true));
        assertFalse(tap(1700,100));
    }
    @Test public void rejectsFarApartSlowAndInvalidCoordinates(){
        assertFalse(tap(100,100));assertFalse(tap(250,250));
        assertFalse(tap(800,250));
        assertFalse(event(DOWN,900,Float.NaN,100,true));
        assertFalse(tap(950,250));
    }
}
