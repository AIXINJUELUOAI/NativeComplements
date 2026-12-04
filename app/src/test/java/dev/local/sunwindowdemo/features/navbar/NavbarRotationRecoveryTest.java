package dev.local.sunwindowdemo.features.navbar;

import android.content.ContextWrapper;
import android.hardware.display.DisplayManager;
import android.view.Display;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35, manifest = Config.NONE)
public class NavbarRotationRecoveryTest {
    public static class Gesture { public static final Gesture DEFAULT_STATE = new Gesture(); }
    public static class Input { public Gesture gestureState = Gesture.DEFAULT_STATE; }
    public static class Repository {
        Object value;
        Repository(Object value) { this.value = value; }
        public Object get(int display) { return display == 0 ? value : null; }
    }
    public static class Container {
        boolean started;
        public boolean isStarted() { return started; }
    }
    public static class Observer {
        Container container = new Container();
        public Container getContainerInterface(int display) { return container; }
    }
    public static class Ready {
        Observer observer = new Observer();
        public Object getIfReady() { return observer; }
    }
    public static class Animation {
        public boolean mRecentsAnimationStartPending;
        boolean running;
        public boolean isRecentsAnimationRunning() { return running; }
    }
    public static class Transformer {
        int prioritized = 1;
        public int getQuickStepStartingRotation() { return prioritized; }
    }
    public static class Rotation {
        public int mDisplayId;
        public boolean mTaskListFrozen;
        int active = 1, display, exits;
        boolean multipleRegions = true;
        public Transformer mOrientationTouchTransformer = new Transformer();
        public final Runnable mExitOverviewRunnable = () -> {
            exits++;
            active = display;
            multipleRegions = false;
            mOrientationTouchTransformer.prioritized = -1;
        };
        public int getCurrentActiveRotation() { return active; }
        public int getDisplayRotation() { return display; }
    }
    public static class Host extends ContextWrapper {
        public Repository mRotationTouchHelperRepository = new Repository(new Rotation());
        public Repository mTaskAnimationManagerRepository = new Repository(new Animation());
        public Ready mOverviewComponentObserver = new Ready();
        Input input = new Input();
        Host() { super(RuntimeEnvironment.getApplication()); }
        public Input getInputResource(int display) { return input; }
    }

    @Test public void staleRotationUsesNativeCleanupButPreservesLiveGestureAndOverview() throws Exception {
        Host host = new Host();
        Display display = host.getSystemService(DisplayManager.class).getDisplay(0);
        Shadows.shadowOf(display).setState(Display.STATE_ON);
        var recovery = new NavbarRotationRecovery(Host.class, Rotation.class, Animation.class,
                Observer.class, Container.class, Gesture.class);
        Rotation rotation = (Rotation) host.mRotationTouchHelperRepository.value;
        Animation animation = (Animation) host.mTaskAnimationManagerRepository.value;
        Container container = host.mOverviewComponentObserver.observer.container;

        rotation.mOrientationTouchTransformer.prioritized = -1;
        assertFalse(recovery.recover(host)); // Inactive rotation defaults are not stale ownership.
        rotation.mOrientationTouchTransformer.prioritized = 1;

        var touch = NavbarRotationRecovery.class.getDeclaredField("touching");
        touch.setAccessible(true);
        touch.setBoolean(recovery, true);
        assertFalse(recovery.recover(host));
        touch.setBoolean(recovery, false);
        var keyguard = host.getSystemService(android.app.KeyguardManager.class);
        Shadows.shadowOf(keyguard).setKeyguardLocked(true);
        assertFalse(recovery.recover(host));
        Shadows.shadowOf(keyguard).setKeyguardLocked(false);
        container.started = true;
        assertFalse(recovery.recover(host));
        container.started = false;
        host.input.gestureState = new Gesture();
        assertFalse(recovery.recover(host));
        host.input.gestureState = Gesture.DEFAULT_STATE;
        animation.running = true;
        assertFalse(recovery.recover(host));
        animation.running = false;
        animation.mRecentsAnimationStartPending = true;
        assertFalse(recovery.recover(host));
        animation.mRecentsAnimationStartPending = false;
        rotation.mTaskListFrozen = true;
        assertFalse(recovery.recover(host));
        rotation.mTaskListFrozen = false;
        rotation.display = 1;
        assertFalse(recovery.recover(host)); // Display and helper have not finished configuration propagation.
        rotation.display = 0;
        rotation.mDisplayId = 1;
        assertFalse(recovery.recover(host));
        rotation.mDisplayId = 0;
        Shadows.shadowOf(display).setState(Display.STATE_OFF);
        assertFalse(recovery.recover(host));
        Shadows.shadowOf(display).setState(Display.STATE_ON);
        assertEquals(0, rotation.exits);

        assertTrue(recovery.recover(host));
        assertEquals(1, rotation.exits);
        assertEquals(0, rotation.active);
        assertEquals(-1, rotation.mOrientationTouchTransformer.prioritized);
        assertFalse(rotation.multipleRegions);
        assertFalse(recovery.recover(host));
        assertEquals(1, rotation.exits);
    }
}
