package dev.local.sunwindowdemo;

import android.app.Activity;
import android.graphics.Rect;
import android.os.Bundle;
import android.view.View;
import android.widget.FrameLayout;
import dev.local.sunwindowdemo.core.HostSnapshot;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=35)
public class LockscreenDoubleTapTest {
    public static final class NativeStack extends FrameLayout {
        Object hit;
        public NativeStack(android.content.Context context) { super(context); }
        public Object getChildAtRawPosition(float x, float y) { return hit; }
    }

    public static final class LegacyBouncer {
        boolean showing;
        public boolean isBouncerShowing() { return showing; }
    }

    public static final class BouncerState {
        Object value;
        public Object getValue() { return value; }
    }

    private interface Interaction {}

    private interface Status {
        int getState();
        int getCurrentOrUpcomingState();
        boolean isDozing();
        boolean isDreaming();
    }

    public static final class AlternateBouncer {
        boolean visible;
        public boolean isVisibleState() { return visible; }
    }

    private static final class LosShade {
        private Interaction mInteractionEventHandler;
    }

    private static final class LosController implements Status {
        private final Status mStatusBarStateController = this;
        private final LegacyBouncer mPrimaryBouncerInteractor = new LegacyBouncer();
        private final AlternateBouncer mAlternateBouncerInteractor = new AlternateBouncer();
        private boolean mExpandAnimationRunning, mTouchCancelled;
        private int state = 1, next = 1;

        Interaction handler() {
            return new Interaction() {
                @Override public String toString() { return LosController.this.toString(); }
            };
        }

        @Override public int getState() { return state; }
        @Override public int getCurrentOrUpcomingState() { return next; }
        @Override public boolean isDozing() { return false; }
        @Override public boolean isDreaming() { return false; }

        // Right scope and field name, but not the controller type.
        private record WrongOwner(Object this$0) implements Interaction {}
    }

    private record ForeignHandler(LosController this$0) implements Interaction {}

    private static final class ConcreteController {
        private final ConcreteController mStatusBarStateController = this;
        private final LegacyBouncer mPrimaryBouncerInteractor = new LegacyBouncer();
        private final AlternateBouncer mAlternateBouncerInteractor = new AlternateBouncer();
        private boolean mExpandAnimationRunning;
        private int mUpcomingState = 1;

        public int getState() { return 1; }
        public boolean isDozing() { return false; }
        public boolean isDreaming() { return false; }

        final class Handler {
            @Override public String toString() { return ConcreteController.this.toString(); }
        }
    }

    private static final class ConcreteShade {
        private ConcreteController.Handler mInteractionEventHandler;
    }

    private final BouncerState showingFlow = new BouncerState();

    @Test public void losUsesStatusInterfaceAndKeepsBouncerAndAnimationGuards() throws Exception {
        var access = new LockscreenDoubleTap.KeyguardAccess(LosShade.class, LosController.class);
        var shade = new LosShade();
        var controller = new LosController();
        shade.mInteractionEventHandler = controller.handler();
        controller.mTouchCancelled = true; // Still set from the previous gesture.
        assertTrue(access.showing(shade));
        controller.next = 0;
        assertFalse(access.showing(shade));
        controller.next = 1;
        controller.state = 0;
        assertFalse(access.showing(shade));
        controller.state = 1;
        controller.mPrimaryBouncerInteractor.showing = true;
        assertFalse(access.showing(shade));
        controller.mPrimaryBouncerInteractor.showing = false;
        controller.mAlternateBouncerInteractor.visible = true;
        assertFalse(access.showing(shade));
        controller.mAlternateBouncerInteractor.visible = false;
        controller.mExpandAnimationRunning = true;
        assertFalse(access.showing(shade));
    }

    @Test public void losRejectsMissingAndUnverifiedOwnersWithoutReusingCachedOwner() throws Exception {
        var access = new LockscreenDoubleTap.KeyguardAccess(LosShade.class, LosController.class);
        var shade = new LosShade();
        var controller = new LosController();
        assertFalse(access.showing(shade));
        shade.mInteractionEventHandler = controller.handler();
        assertTrue(access.showing(shade));
        shade.mInteractionEventHandler = new ForeignHandler(controller);
        assertFalse(access.showing(shade));
        shade.mInteractionEventHandler = new LosController.WrongOwner(controller);
        assertFalse(access.showing(shade));
        assertFalse(access.showing(shade));
        shade.mInteractionEventHandler = controller.handler();
        assertTrue(access.showing(shade));
    }

    @Test public void upcomingStateFieldIsOnlyUsedForConcreteHandler() throws Exception {
        assertThrows(NoSuchMethodException.class,
                () -> new LockscreenDoubleTap.KeyguardAccess(LosShade.class, ConcreteController.class));
        var access = new LockscreenDoubleTap.KeyguardAccess(ConcreteShade.class, ConcreteController.class);
        var controller = new ConcreteController();
        var shade = new ConcreteShade();
        shade.mInteractionEventHandler = controller.new Handler();
        assertTrue(access.showing(shade));
        controller.mUpcomingState = 0;
        assertFalse(access.showing(shade));
    }

    @Test public void bouncerMustExplicitlyReportHidden() throws Exception {
        var old = new LegacyBouncer();
        var legacy = LockscreenDoubleTap.PrimaryBouncer.resolve(LegacyBouncer.class);
        assertTrue(legacy.hidden(old));
        old.showing = true;
        assertFalse(legacy.hidden(old));

        var field = getClass().getDeclaredField("showingFlow");
        field.setAccessible(true);
        var pixel = new LockscreenDoubleTap.PrimaryBouncer(field, BouncerState.class.getMethod("getValue"));
        assertFalse(pixel.hidden(this));
        showingFlow.value = "false";
        assertFalse(pixel.hidden(this));
        showingFlow.value = true;
        assertFalse(pixel.hidden(this));
        showingFlow.value = false;
        assertTrue(pixel.hidden(this));
    }

    @Test public void usesNativeNotificationHitInsteadOfMeasuredRowHeight() throws Exception {
        var type = LockscreenDoubleTap.class.getDeclaredField("notificationStack");
        var method = LockscreenDoubleTap.class.getDeclaredField("notificationAt");
        type.setAccessible(true);
        method.setAccessible(true);
        try (var activity = Robolectric.buildActivity(Activity.class).setup()) {
            NativeStack stack = new NativeStack(activity.get());
            View measuredRow = new View(activity.get());
            measuredRow.setClickable(true);
            stack.addView(measuredRow, new FrameLayout.LayoutParams(400,600));
            activity.get().setContentView(stack);
            stack.layout(0,0,400,600);
            measuredRow.layout(0,0,400,600);
            type.set(null, NativeStack.class);
            method.set(null, NativeStack.class.getMethod("getChildAtRawPosition", float.class, float.class));
            int[] location = new int[2];
            stack.getLocationOnScreen(location);
            assertTrue(LockscreenDoubleTap.blank(stack,location[0]+200,location[1]+300,true));
            stack.hit = measuredRow;
            assertFalse(LockscreenDoubleTap.blank(stack,location[0]+200,location[1]+300,true));
        } finally {
            type.set(null, null);
            method.set(null, null);
        }
    }

    @Test public void staleAndMissingSettingsNeverEnableSleep() {
        Bundle config = new Bundle();
        config.putBoolean("lockscreenDoubleTapSleep", true);
        assertFalse(LockscreenDoubleTap.configEnabled(null));
        assertFalse(LockscreenDoubleTap.configEnabled(new HostSnapshot.Result(config, false, false, "")));
        assertTrue(LockscreenDoubleTap.configEnabled(new HostSnapshot.Result(config, true, false, "")));
    }

    @Test public void fingerprintExclusionFollowsResolutionAndRotation() {
        Rect sensor = new Rect(400, 1600, 600, 1800);
        assertEquals(new Rect(200,800,300,900), LockscreenDoubleTap.fingerprintArea(sensor,.5f,500,1000,0));
        assertEquals(new Rect(800,200,900,300), LockscreenDoubleTap.fingerprintArea(sensor,.5f,500,1000,1));
        assertEquals(new Rect(200,100,300,200), LockscreenDoubleTap.fingerprintArea(sensor,.5f,500,1000,2));
        assertEquals(new Rect(100,200,200,300), LockscreenDoubleTap.fingerprintArea(sensor,.5f,500,1000,3));
    }

    @Test public void nativeInteractiveRegionsWinOverBlankTouches() {
        try (var activity = Robolectric.buildActivity(Activity.class).setup()) {
            FrameLayout root = new FrameLayout(activity.get());
            View button = new View(activity.get());
            button.setClickable(true);
            root.addView(button, new FrameLayout.LayoutParams(100,100));
            activity.get().setContentView(root);
            root.layout(0,0,400,600);
            button.layout(0,0,100,100);
            int[] location = new int[2];
            root.getLocationOnScreen(location);
            assertFalse(LockscreenDoubleTap.blank(root,location[0]+50,location[1]+50,true));
            assertTrue(LockscreenDoubleTap.blank(root,location[0]+200,location[1]+300,true));
            assertFalse(LockscreenDoubleTap.blank(root,location[0]+500,location[1]+300,true));
            View fullScreenFocusContainer = new View(activity.get());
            fullScreenFocusContainer.setFocusable(true);
            root.addView(fullScreenFocusContainer, new FrameLayout.LayoutParams(400,600));
            fullScreenFocusContainer.layout(0,0,400,600);
            assertTrue(LockscreenDoubleTap.blank(root,location[0]+200,location[1]+300,true));
        }
        assertTrue(LockscreenDoubleTap.protectedView("com.android.systemui.statusbar.notification.row.ExpandableNotificationRow"));
        assertTrue(LockscreenDoubleTap.protectedView("com.android.systemui.biometrics.UdfpsView"));
        assertTrue(LockscreenDoubleTap.protectedView("com.android.keyguard.KeyguardSecurityContainer"));
        assertFalse(LockscreenDoubleTap.protectedView("com.android.systemui.deviceentry.ui.view.UdfpsAccessibilityOverlayOverlappingTouchHandlingView"));
        assertTrue(LockscreenDoubleTap.blankReceiver("com.android.systemui.deviceentry.ui.view.UdfpsAccessibilityOverlayOverlappingTouchHandlingView"));
        assertFalse(LockscreenDoubleTap.blankReceiver("androidx.compose.ui.platform.AndroidComposeView"));
        assertTrue(LockscreenDoubleTap.decorativeView("com.android.systemui.scrim.ScrimView"));
        assertFalse(LockscreenDoubleTap.blankReceiver("com.android.systemui.scrim.ScrimView"));
    }
}
