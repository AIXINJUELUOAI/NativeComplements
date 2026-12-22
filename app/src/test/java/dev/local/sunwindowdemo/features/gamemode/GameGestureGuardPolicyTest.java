package dev.local.sunwindowdemo.features.gamemode;

import org.junit.Test;
import static org.junit.Assert.*;
import static dev.local.sunwindowdemo.features.gamemode.GameGestureGuardPolicy.*;

public class GameGestureGuardPolicyTest {
    private boolean swipe(GameGestureGuardPolicy policy, Edge edge, int device, long startTime,
                          float x0, float y0, float x1, float y1) {
        boolean downBlocked = policy.onTouch(edge, ACTION_DOWN, device, startTime, startTime, 1, true, x0, y0, 8f, 36f);
        boolean moveBlocked = policy.onTouch(edge, ACTION_MOVE, device, startTime, startTime + 80, 1, true, x1, y1, 8f, 36f);
        boolean upBlocked = policy.onTouch(edge, ACTION_UP, device, startTime, startTime + 120, 1, true, x1, y1, 8f, 36f);
        assertEquals(downBlocked, moveBlocked);
        assertEquals(downBlocked, upBlocked);
        return downBlocked;
    }

    @Test public void blocksFirstTwoSwipesAndAllowsThirdWithinWindow() {
        GameGestureGuardPolicy policy = new GameGestureGuardPolicy();
        assertTrue(swipe(policy, Edge.LEFT_BACK, 1, 1000, 5, 400, 80, 405));
        assertTrue(swipe(policy, Edge.LEFT_BACK, 1, 1800, 5, 400, 80, 405));
        assertFalse(swipe(policy, Edge.LEFT_BACK, 1, 2400, 5, 400, 80, 405));
        // Streak resets after the allowed 3rd swipe.
        assertTrue(swipe(policy, Edge.LEFT_BACK, 1, 3000, 5, 400, 80, 405));
    }

    @Test public void tapsLongPressesAndWrongDirectionsNeverIncrementCount() {
        GameGestureGuardPolicy policy = new GameGestureGuardPolicy();
        // Rhythm-game edge taps
        assertTrue(swipe(policy, Edge.LEFT_BACK, 1, 1000, 5, 400, 10, 402));
        assertTrue(swipe(policy, Edge.LEFT_BACK, 1, 1200, 5, 400, 8, 401));
        assertTrue(swipe(policy, Edge.LEFT_BACK, 1, 1400, 5, 400, 12, 400));
        // Vertical swipe along left edge
        assertTrue(swipe(policy, Edge.LEFT_BACK, 1, 1600, 5, 400, 10, 500));
        // Long press dragged past threshold after MAX_SWIPE_DURATION_MS
        assertTrue(policy.onTouch(Edge.LEFT_BACK, ACTION_DOWN, 1, 1800, 1800, 1, true, 5, 400, 8f, 36f));
        assertTrue(policy.onTouch(Edge.LEFT_BACK, ACTION_MOVE, 1, 1800, 3000, 1, true, 90, 400, 8f, 36f));
        assertTrue(policy.onTouch(Edge.LEFT_BACK, ACTION_UP, 1, 1800, 3100, 1, true, 90, 400, 8f, 36f));
        // Multi-touch gesture on edge
        assertTrue(policy.onTouch(Edge.LEFT_BACK, ACTION_DOWN, 1, 3200, 3200, 1, true, 5, 400, 8f, 36f));
        assertTrue(policy.onTouch(Edge.LEFT_BACK, ACTION_POINTER_DOWN, 1, 3200, 3220, 2, true, 5, 400, 8f, 36f));
        assertTrue(policy.onTouch(Edge.LEFT_BACK, ACTION_MOVE, 1, 3200, 3260, 1, true, 90, 400, 8f, 36f));
        assertTrue(policy.onTouch(Edge.LEFT_BACK, ACTION_UP, 1, 3200, 3280, 1, true, 90, 400, 8f, 36f));
        // First real qualifying swipe must still be blocked (#1).
        assertTrue(swipe(policy, Edge.LEFT_BACK, 1, 3400, 5, 400, 80, 400));
        assertTrue(swipe(policy, Edge.LEFT_BACK, 1, 3800, 5, 400, 80, 400));
        assertFalse(swipe(policy, Edge.LEFT_BACK, 1, 4200, 5, 400, 80, 400));
    }

    @Test public void edgeBucketsAreIndependentAndExpireAfterWindow() {
        GameGestureGuardPolicy policy = new GameGestureGuardPolicy();
        assertTrue(swipe(policy, Edge.LEFT_BACK, 1, 1000, 5, 400, 80, 400));
        assertTrue(swipe(policy, Edge.RIGHT_BACK, 1, 1200, 1000, 400, 920, 400));
        assertTrue(swipe(policy, Edge.TOP_BAR, 1, 1400, 500, 5, 500, 80));
        assertTrue(swipe(policy, Edge.LEFT_BACK, 1, 1600, 5, 400, 80, 400));
        // Left is armed for #3, while right is still at #1.
        assertTrue(swipe(policy, Edge.RIGHT_BACK, 1, 1800, 1000, 400, 920, 400));
        // Wait past WINDOW_MS for LEFT_BACK: must expire back to #1.
        assertTrue(swipe(policy, Edge.LEFT_BACK, 1, 4500, 5, 400, 80, 400));
        // RIGHT_BACK had #2 at 1800; wait past 1800 + 2500 = 4300 -> also expired.
        assertTrue(swipe(policy, Edge.RIGHT_BACK, 1, 4600, 1000, 400, 920, 400));
    }

    @Test public void bottomNavCountsUpwardAndHorizontalQuickSwitch() {
        GameGestureGuardPolicy policy = new GameGestureGuardPolicy();
        // #1: upward swipe
        assertTrue(swipe(policy, Edge.BOTTOM_NAV, 1, 1000, 500, 1000, 500, 920));
        // #2: horizontal quick switch swipe
        assertTrue(swipe(policy, Edge.BOTTOM_NAV, 1, 1500, 500, 1000, 620, 995));
        // #3: allowed natively
        assertFalse(swipe(policy, Edge.BOTTOM_NAV, 1, 2000, 500, 1000, 500, 920));
        // Post-unlock grace allows follow-up gesture.
        assertFalse(swipe(policy, Edge.BOTTOM_NAV, 1, 2800, 500, 1000, 500, 920));
        // After grace window expires, protection resumes.
        assertTrue(swipe(policy, Edge.BOTTOM_NAV, 1, 5600, 500, 1000, 500, 920));
    }

    @Test public void callbackModeAndGraceAndResetWork() {
        GameGestureGuardPolicy policy = new GameGestureGuardPolicy();
        assertTrue(policy.shouldBlockCallback(Edge.TOP_BAR, 1000));
        assertTrue(policy.shouldBlockCallback(Edge.TOP_BAR, 1500));
        assertFalse(policy.shouldBlockCallback(Edge.TOP_BAR, 2000));
        // Grace window keeps TOP_BAR unlocked briefly.
        assertFalse(policy.shouldBlockCallback(Edge.TOP_BAR, 3000));
        assertTrue(policy.shouldBlockCallback(Edge.TOP_BAR, 5000));
        // External grace from server unlocks shade immediately.
        policy.grantGrace(Edge.TOP_BAR, 5200);
        assertFalse(policy.shouldBlockCallback(Edge.TOP_BAR, 6000));
        // Reset clears all counts and grace windows immediately.
        policy.reset();
        assertTrue(policy.shouldBlockCallback(Edge.TOP_BAR, 6100));
        assertTrue(policy.shouldBlockCallback(Edge.LEFT_BACK, 6100));
    }
}
