package dev.local.sunwindowdemo.features.navbar;

import org.junit.Test;
import static org.junit.Assert.*;

public class NavbarColorTransitionTest {
    @Test public void ignoresShortFlashesAndReversesFromTheDisplayedColor() {
        var color = new NavbarColorTransition(0xff000000);
        color.offer(0xffffffff, 0);
        assertEquals(0xff000000, color.value(80));
        color.offer(0xff000000, 100);
        assertEquals(0xff000000, color.value(300));
        assertFalse(color.isRunning());

        color.offer(0xffffffff, 400);
        assertEquals(0xff000000, color.value(550));
        int midway = color.value(640);
        assertEquals(0xff808080, midway);
        color.offer(0xff000000, 640);
        assertEquals(midway, color.value(640));
        assertEquals(0xffffffff, color.value(790));
        assertEquals(0xff808080, color.value(880));
        assertEquals(0xff000000, color.value(970));
        assertFalse(color.isRunning());
    }
}
