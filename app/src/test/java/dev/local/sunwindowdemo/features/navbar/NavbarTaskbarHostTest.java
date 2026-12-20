package dev.local.sunwindowdemo.features.navbar;

import android.app.Activity;
import android.content.Context;
import android.content.ContextWrapper;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Insets;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.hardware.display.DisplayManager;
import android.os.Binder;
import android.os.Looper;
import android.view.Display;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowManager;
import java.lang.reflect.Array;
import java.lang.reflect.Proxy;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.shadows.ShadowDisplayManager;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35, manifest = Config.NONE)
public class NavbarTaskbarHostTest {
    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    public void gestureSuppressionSurvivesNativeClipChangesAndPanelDismissal() throws Exception {
        var owner = owner();
        // The real taskbar retains its controller. The host intentionally tracks it weakly.
        var controller = controller(owner);
        var host = controller.host;
        host.applySettings(true, true, NavbarStore.DEFAULT_SIZE, NavbarStore.DEFAULT_OPACITY);
        owner.getResources().getConfiguration().orientation = android.content.res.Configuration.ORIENTATION_LANDSCAPE;
        var view = owner.mDragLayer;
        view.setBackground(new ColorDrawable(Color.BLACK));
        view.setClipToOutline(false);
        owner.mControllers.stashedHandleViewController.mStashedHandleView = view;
        var constructor = NavbarTaskbarHandleHost.class.getDeclaredConstructor(dev.local.sunwindowdemo.hook.bridge.Hooks.class,
                NavbarTaskbarHost.class, Class.class, Class.class, Class.class, Class.class);
        constructor.setAccessible(true);
        var handles = constructor.newInstance(null, host, Layer.class, Owner.class, Controllers.class, TouchInfo.class);
        var swipe = NavbarTaskbarHost.class.getDeclaredMethod("updateSwipe", Object.class, boolean.class, boolean.class);
        swipe.setAccessible(true);
        Object gesture = new Object();
        swipe.invoke(host, gesture, true, false);
        handles.setSwipeHandleReplaced(view, true);
        handles.setSwipeHandleReplaced(view, false);
        var outline = NavbarTaskbarHandleHost.class.getDeclaredMethod("applyOutline", View.class, android.graphics.Outline.class);
        outline.setAccessible(true);
        outline.invoke(handles, view, new android.graphics.Outline());
        var bitmap = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888);
        view.getBackground().setBounds(0, 0, 1, 1);
        view.getBackground().draw(new Canvas(bitmap));
        assertEquals(Color.TRANSPARENT, bitmap.getPixel(0, 0));
        swipe.invoke(host, gesture, false, false);
        outline.invoke(handles, view, new android.graphics.Outline());
        view.getBackground().draw(new Canvas(bitmap));
        assertEquals(Color.BLACK, bitmap.getPixel(0, 0));
        java.lang.ref.Reference.reachabilityFence(controller);
    }

    @Test public void confirmedSwipeHidesUntilCancelledOrLauncherActuallyStops() throws Exception {
        var host = controller(owner()).host;
        host.applySettings(true, true, NavbarStore.DEFAULT_SIZE, NavbarStore.DEFAULT_OPACITY);
        var flags = NavbarTaskbarHost.class.getDeclaredField("visualFlags");
        flags.setAccessible(true);
        flags.setLong(host, 2);
        assertTrue(host.wantsRestingHandle());
        var swipe = NavbarTaskbarHost.class.getDeclaredMethod("updateSwipe", Object.class, boolean.class, boolean.class);
        swipe.setAccessible(true);
        Object gesture = new Object();
        swipe.invoke(host, gesture, true, false);
        assertFalse(host.wantsRestingHandle());
        assertTrue(host.suppressLandscapeHandle());
        swipe.invoke(host, new Object(), false, false);
        assertTrue(host.suppressLandscapeHandle());
        swipe.invoke(host, gesture, false, false);
        assertTrue(host.wantsRestingHandle());
        swipe.invoke(host, gesture, true, false);
        host.updateLauncherVisibility(true);
        swipe.invoke(host, gesture, false, true);
        for (long value : new long[]{0, 2, 0, 2}) {
            flags.setLong(host, value);
            assertFalse(host.wantsRestingHandle());
            assertTrue(host.suppressLandscapeHandle());
        }
        host.updateLauncherVisibility(false);
        assertTrue(host.wantsRestingHandle());
        assertFalse(host.suppressLandscapeHandle());
    }

    @Test public void displayRecoveryRemainsArmedWithoutAnExistingPanel() throws Exception {
        var owner = owner();
        var host = controller(owner).host;
        var swipe = new NavbarTaskbarSwipe(null, host, getClass().getClassLoader());
        swipe.connect(owner);
        swipe.dismiss();
        swipe.onDisplayChanged(Display.DEFAULT_DISPLAY);
        var mainField = NavbarTaskbarSwipe.class.getDeclaredField("main");
        var syncField = NavbarTaskbarSwipe.class.getDeclaredField("sync");
        mainField.setAccessible(true);
        syncField.setAccessible(true);
        var handler = (android.os.Handler) mainField.get(swipe);
        assertTrue(handler.hasCallbacks((Runnable) syncField.get(swipe)));
        handler.removeCallbacksAndMessages(null);
        owner.getSystemService(DisplayManager.class).unregisterDisplayListener(swipe);
    }

    @Test public void drawingPanelGetsItsOwnWindowTypeAndDisplay() throws Exception {
        Activity activity = Robolectric.buildActivity(Activity.class).setup().get();
        Display display = activity.getSystemService(DisplayManager.class).getDisplay(Display.DEFAULT_DISPLAY);
        Context navigation = activity.createWindowContext(display, 2019, null);
        Context panel = NavbarTaskbarSwipe.panelContext(navigation, display);
        assertNotSame(navigation, panel);
        assertEquals(2019, navigation.getClass().getMethod("getWindowType").invoke(navigation));
        assertEquals(2024, panel.getClass().getMethod("getWindowType").invoke(panel));
        assertEquals(display.getDisplayId(), panel.getDisplay().getDisplayId());
        assertNotSame(navigation.getSystemService(WindowManager.class), panel.getSystemService(WindowManager.class));
    }

    @Test public void bottomStyleUsesDisplayWidthAndPhysicalDensityWithoutChangingNativeBounds() {
        var nativeOutline = new android.graphics.Rect(435, 55, 765, 66);
        var bottom = NavbarTaskbarHandleHost.bottomBounds(nativeOutline, 1200, 73, 1200, 2670, 3.055f, NavbarStore.DEFAULT_SIZE);
        assertEquals(new android.graphics.Rect(390, 55, 810, 73), bottom);
        assertEquals(new android.graphics.Rect(435, 55, 765, 66), nativeOutline);

        var landscapeOutline = new android.graphics.Rect(1170, 55, 1500, 66);
        assertEquals(new android.graphics.Rect(1107, 55, 1563, 73),
                NavbarTaskbarHandleHost.bottomBounds(landscapeOutline, 2670, 73, 2670, 1200, 3.055f, NavbarStore.DEFAULT_SIZE));
        assertEquals(new android.graphics.Rect(1170, 55, 1500, 66), landscapeOutline);
    }

    @Test public void restingPanelFollowsHiddenOrTransientNavigationWithoutCoveringShadeOrKeyguard() {
        assertFalse(NavbarTaskbarHost.showRestingHandle(0, false));
        assertTrue(NavbarTaskbarHost.showRestingHandle(2, false));
        assertTrue(NavbarTaskbarHost.showRestingHandle(0, true));
        assertFalse(NavbarTaskbarHost.showRestingHandle(2 | 1L << 6, false));
        assertFalse(NavbarTaskbarHost.showRestingHandle(1L << 30, true));

    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    public void bottomStylePreservesNativeColorChangesAndRestoresFullOpacity() {
        var drawable = new ColorDrawable(Color.BLACK);
        drawable.setBounds(0, 0, 1, 1);
        var bitmap = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888);
        var canvas = new Canvas(bitmap);

        assertTrue(NavbarTaskbarHandleHost.setBottomOpacity(drawable, true, true));
        drawable.draw(canvas);
        assertEquals(Color.argb(77, 0, 0, 0), bitmap.getPixel(0, 0));

        bitmap.eraseColor(Color.TRANSPARENT);
        drawable.setColor(Color.WHITE);
        assertTrue(NavbarTaskbarHandleHost.setBottomOpacity(drawable, true, false));
        drawable.draw(canvas);
        assertEquals(Color.argb(166, 255, 255, 255), bitmap.getPixel(0, 0));

        bitmap.eraseColor(Color.TRANSPARENT);
        assertTrue(NavbarTaskbarHandleHost.setBottomOpacity(drawable, false, false));
        drawable.draw(canvas);
        assertEquals(Color.WHITE, bitmap.getPixel(0, 0));
    }

    public static class LegacySetter { public void setProviderInsets(Object provider, int content, int tappable) {} }
    public static class Qpr2Setter { public void setProviderInsets(Object provider, int content, int tappable, int gravity, int rotation) {} }
    public static class UnknownSetter { public void setProviderInsets(Object provider, int content, int tappable, int gravity) {} }
    @Test public void resolvesOnlyArchivedThreeAndFiveArgumentSetterAbis() throws Exception {
        assertArrayEquals(new Class<?>[]{Object.class, int.class, int.class},
                NavbarTaskbarHost.providerSetter(LegacySetter.class, Object.class).getParameterTypes());
        assertArrayEquals(new Class<?>[]{Object.class, int.class, int.class, int.class, int.class},
                NavbarTaskbarHost.providerSetter(Qpr2Setter.class, Object.class).getParameterTypes());
        assertThrows(NoSuchMethodException.class, () -> NavbarTaskbarHost.providerSetter(UnknownSetter.class, Object.class));
        assertThrows(NoSuchMethodException.class, () -> NavbarTaskbarHost.providerSetter(Qpr2Setter.class, String.class));
    }
    private static Class<?> provider() throws Exception { return Class.forName("android.view.InsetsFrameProvider"); }
    private static Object source(int type, int bottom) throws Exception {
        Object result = provider().getConstructor(Object.class, int.class, int.class).newInstance(new Binder(), 0, type);
        provider().getMethod("setInsetsSize", Insets.class).invoke(result, Insets.of(0, 0, 0, bottom));
        return result;
    }
    private static Insets size(Object source) throws Exception { return (Insets) provider().getMethod("getInsetsSize").invoke(source); }
    private static Object[] sources(WindowManager.LayoutParams params) throws Exception {
        return (Object[]) WindowManager.LayoutParams.class.getField("providedInsets").get(params);
    }
    private static void sources(WindowManager.LayoutParams params, Object... providers) throws Exception {
        Object array = Array.newInstance(provider(), providers.length);
        for (int i = 0; i < providers.length; i++) Array.set(array, i, providers[i]);
        WindowManager.LayoutParams.class.getField("providedInsets").set(params, array);
    }
    private static WindowManager.LayoutParams[] rotations(WindowManager.LayoutParams params) throws Exception {
        return (WindowManager.LayoutParams[]) WindowManager.LayoutParams.class.getField("paramsForRotation").get(params);
    }
    public static class Background { }
    public static class Layer extends View {
        public Object mTaskbarInsetsComputer;
        public Background mBackgroundRenderer = new Background();
        boolean attached = true;
        Layer(Context context) { super(context); }
        @Override public boolean isAttachedToWindow() { return attached; }
    }
    public static class TransitionsBase { public Drawable mBarBackground = new ColorDrawable(); }
    public static class Transitions extends TransitionsBase { }
    public static class Buttons { public Transitions mTaskbarTransitions = new Transitions(); }
    public static class TouchInfo {
        public int mTouchableInsets;
        public android.graphics.Region touchableRegion = new android.graphics.Region();
    }
    public static class Stashed {
        public View mStashedHandleView;
        public android.graphics.Rect mStashedHandleBounds = new android.graphics.Rect();
    }
    public static class Controllers {
        public Buttons navbarButtonsViewController = new Buttons();
        public Stashed stashedHandleViewController = new Stashed();
    }
    public static class Owner extends ContextWrapper {
        public boolean mIsDestroyed;
        boolean gesture = true;
        public Layer mDragLayer;
        public Controllers mControllers = new Controllers();
        public WindowManager mWindowManager;
        public WindowManager.LayoutParams mWindowLayoutParams = new WindowManager.LayoutParams(1000, 73, 2019, 0, -3);
        int submits;
        Owner(Context context) throws Exception {
            super(context);
            mDragLayer = new Layer(this);
            WindowManager.LayoutParams[] rotations = new WindowManager.LayoutParams[4];
            WindowManager.LayoutParams.class.getField("paramsForRotation").set(mWindowLayoutParams, rotations);
            initialize(mWindowLayoutParams);
            for (int i = 0; i < 4; i++) {
                rotations[i] = new WindowManager.LayoutParams(1000, 73, 2019, 0, -3);
                initialize(rotations[i]);
            }
            mWindowManager = (WindowManager) Proxy.newProxyInstance(WindowManager.class.getClassLoader(),
                    new Class<?>[]{WindowManager.class}, (proxy, method, args) -> {
                        assertEquals("updateViewLayout", method.getName());
                        assertSame(mDragLayer.getRootView(), args[0]);
                        assertSame(mWindowLayoutParams, args[1]);
                        assertEquals(Looper.getMainLooper(), Looper.myLooper());
                        submits++;
                        return null;
                    });
        }
        public boolean isGestureNav() { return gesture; }
        public boolean isPhoneGestureNavMode() { return gesture; }
        private void initialize(WindowManager.LayoutParams params) throws Exception {
            sources(params, source(WindowInsets.Type.navigationBars(), 73),
                    source(WindowInsets.Type.mandatorySystemGestures(), 98), source(WindowInsets.Type.tappableElement(), 0),
                    source(WindowInsets.Type.systemGestures(), 55));
        }
    }
    public static class Controller {
        public Owner context;
        NavbarTaskbarHost host;
        int nativeRefreshes, nativeSubmits;
        Object[] shallowLastProviders;
        Controller(Owner owner) throws Exception { context = owner; shallowLastProviders = sources(owner.mWindowLayoutParams); }
        public void onTaskbarOrBubblebarWindowHeightOrInsetsChanged() throws Exception {
            nativeRefreshes++;
            update(context.mWindowLayoutParams);
            for (WindowManager.LayoutParams rotation : rotations(context.mWindowLayoutParams)) update(rotation);
            // Reproduce the verified native comparison: references shared with the last submitted snapshot.
            if (!java.util.Arrays.equals(shallowLastProviders, sources(context.mWindowLayoutParams))) nativeSubmits++;
        }
        private void update(WindowManager.LayoutParams params) throws Exception {
            for (Object source : sources(params)) {
                int type = (Integer) provider().getMethod("getType").invoke(source);
                provider().getMethod("setInsetsSize", Insets.class).invoke(source,
                        Insets.of(0, 0, 0, type == WindowInsets.Type.navigationBars() ? 73
                                : type == WindowInsets.Type.mandatorySystemGestures() ? 98
                                : type == WindowInsets.Type.systemGestures() ? 55 : 0));
                host.onProvider(this, source, params.gravity, context.getDisplay().getRotation());
            }
        }
    }
    private Owner owner() throws Exception {
        Activity activity = Robolectric.buildActivity(Activity.class).setup().get();
        Display display = activity.getSystemService(DisplayManager.class).getDisplay(Display.DEFAULT_DISPLAY);
        return new Owner(activity.createDisplayContext(display));
    }
    private Controller controller(Owner owner) throws Exception {
        Controller result = new Controller(owner);
        result.host = new NavbarTaskbarHost(Controller.class, provider());
        result.host.onProvider(result, sources(owner.mWindowLayoutParams)[0], owner.mWindowLayoutParams.gravity, 0);
        return result;
    }
    @Test public void enableAndDisableSubmitRecomputedMainAndFourRotationsDespiteShallowCache() throws Exception {
        Owner owner = owner();
        Controller controller = controller(owner);
        controller.host.applySettings(true, false, NavbarStore.DEFAULT_SIZE, NavbarStore.DEFAULT_OPACITY);
        assertEquals(0, controller.nativeSubmits);
        assertEquals(1, owner.submits);
        assertSizes(owner.mWindowLayoutParams, 0);
        controller.host.applySettings(false, false, NavbarStore.DEFAULT_SIZE, NavbarStore.DEFAULT_OPACITY);
        assertEquals(0, controller.nativeSubmits);
        assertEquals(2, owner.submits);
        assertEquals(2, controller.nativeRefreshes);
        assertSizes(owner.mWindowLayoutParams, 73);
    }
    private void assertSizes(WindowManager.LayoutParams params, int nav) throws Exception {
        assertEquals(Insets.of(0, 0, 0, nav), size(sources(params)[0]));
        assertEquals(Insets.of(0, 0, 0, 98), size(sources(params)[1]));
        assertEquals(Insets.NONE, size(sources(params)[2]));
        assertEquals(Insets.of(0, 0, 0, 55), size(sources(params)[3]));
        assertEquals(73, params.height);
        if (rotations(params) != null) for (WindowManager.LayoutParams rotation : rotations(params)) assertSizes(rotation, nav);
    }
    @Test public void preservesOverridesAndOnlyExactOwnedBackgroundsWhileEligible() throws Exception {
        Owner owner = owner();
        Controller controller = controller(owner);
        Object nav = sources(owner.mWindowLayoutParams)[0];
        Class<?> overrideType = Class.forName("android.view.InsetsFrameProvider$InsetsSizeOverride");
        Object overrides = Array.newInstance(overrideType, 1);
        Array.set(overrides, 0, overrideType.getConstructor(int.class, Insets.class).newInstance(2011, Insets.of(0, 0, 0, 40)));
        provider().getMethod("setInsetsSizeOverrides", overrides.getClass()).invoke(nav, overrides);
        Object original = provider().getMethod("getInsetsSizeOverrides").invoke(nav);
        controller.host.applySettings(true, false, NavbarStore.DEFAULT_SIZE, NavbarStore.DEFAULT_OPACITY);
        assertSame(original, provider().getMethod("getInsetsSizeOverrides").invoke(nav));
        owner.mWindowLayoutParams.gravity = android.view.Gravity.BOTTOM;
        Display display = owner.getDisplay();
        var dimensions = new android.graphics.Point();
        display.getRealSize(dimensions);
        int landscape = dimensions.x > dimensions.y ? display.getRotation() : (display.getRotation() + 1) % 4;
        controller.host.onProvider(controller, nav, owner.mWindowLayoutParams.gravity, landscape);
        assertEquals(Insets.of(0, 0, 0, 1), size(nav));
        assertTrue(controller.host.hideBackground(owner.mDragLayer.mBackgroundRenderer));
        assertTrue(controller.host.hideBackground(owner.mControllers.navbarButtonsViewController.mTaskbarTransitions.mBarBackground));
        assertFalse(controller.host.hideBackground(new Background()));
        owner.gesture = false;
        assertFalse(controller.host.eligible(owner));
        assertFalse(controller.host.hideBackground(owner.mDragLayer.mBackgroundRenderer));
        owner.gesture = true;
        owner.mIsDestroyed = true;
        assertFalse(controller.host.eligible(owner));
        int count = owner.submits;
        controller.host.applySettings(false, false, NavbarStore.DEFAULT_SIZE, NavbarStore.DEFAULT_OPACITY);
        assertEquals(count, owner.submits);
    }
    @Test public void secondaryDisplayAndDetachedWindowAreNotSubmittedAndBackgroundThreadRejected() throws Exception {
        Owner owner = owner();
        Controller controller = controller(owner);
        owner.mDragLayer.attached = false;
        controller.host.applySettings(true, false, NavbarStore.DEFAULT_SIZE, NavbarStore.DEFAULT_OPACITY);
        assertEquals(0, owner.submits);
        int second = ShadowDisplayManager.addDisplay("w720dp-h1280dp");
        Display display = owner.getSystemService(DisplayManager.class).getDisplay(second);
        Owner secondary = new Owner(owner.createDisplayContext(display));
        assertFalse(controller.host.eligible(secondary));
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread thread = new Thread(() -> {
            try { controller.host.applySettings(false, false, NavbarStore.DEFAULT_SIZE, NavbarStore.DEFAULT_OPACITY); } catch (Throwable error) { failure.set(error); }
        });
        thread.start(); thread.join();
        assertTrue(failure.get() instanceof IllegalStateException);
    }
}
