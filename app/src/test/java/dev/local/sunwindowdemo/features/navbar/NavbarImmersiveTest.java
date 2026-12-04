package dev.local.sunwindowdemo.features.navbar;

import android.app.Activity;
import android.content.Context;
import android.hardware.display.DisplayManager;
import android.graphics.Insets;
import android.graphics.Region;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.os.Binder;
import android.os.Looper;
import android.view.Display;
import android.view.WindowInsets;
import android.view.WindowManager;
import java.lang.reflect.Array;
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
public class NavbarImmersiveTest {
    private static Class<?> provider() throws Exception { return Class.forName("android.view.InsetsFrameProvider"); }

    private static Object source(int type, int bottom) throws Exception {
        Object source = provider().getConstructor(Object.class, int.class, int.class).newInstance(new Binder(), 0, type);
        provider().getMethod("setInsetsSize", Insets.class).invoke(source, Insets.of(0, 0, 0, bottom));
        return source;
    }

    private static Insets size(Object source) throws Exception {
        return (Insets) provider().getMethod("getInsetsSize").invoke(source);
    }

    private static WindowManager.LayoutParams params(Object... sources) throws Exception {
        WindowManager.LayoutParams params = new WindowManager.LayoutParams(1000, 80, 2019, 537133096, -3);
        Object array = Array.newInstance(provider(), sources.length);
        for (int i = 0; i < sources.length; i++) Array.set(array, i, sources[i]);
        WindowManager.LayoutParams.class.getField("providedInsets").set(params, array);
        return params;
    }

    public static class TransitionsBase { public Drawable mBarBackground = new ColorDrawable(); }
    public static class Transitions extends TransitionsBase {}
    public static class Bar {
        public Context mContext;
        public int mNavBarMode = 2;
        public Transitions mNavigationBarTransitions = new Transitions();
        NavbarHost host;
        WindowManager.LayoutParams latest;
        int updates;
        boolean mainThread;
        Bar(Context context) { mContext = context; }
        public void repositionNavigationBar(int rotation) throws Exception {
            updates++;
            mainThread = Looper.myLooper() == Looper.getMainLooper();
            latest = params(source(WindowInsets.Type.navigationBars(), 24));
            host.onLayout(this, latest, rotation);
        }
    }

    private Bar bar() {
        Activity activity = Robolectric.buildActivity(Activity.class).setup().get();
        Display display = activity.getSystemService(DisplayManager.class).getDisplay(Display.DEFAULT_DISPLAY);
        return new Bar(activity.createDisplayContext(display));
    }

    private NavbarHost host(Bar bar) throws Exception {
        return bar.host = new NavbarHost(Bar.class, provider());
    }

    @Test public void systemUiSecondaryHandleUsesItsNativeEdgeAndCenter() {
        var shape = new android.graphics.RectF();
        var bottom = new android.graphics.RectF(160, 25, 320, 30);
        NavbarHandleHost.orientedBounds(shape, bottom, 480, 40, 300, 6, android.view.Surface.ROTATION_0);
        assertEquals(new android.graphics.RectF(90, 34, 390, 40), shape);
        var side = new android.graphics.RectF(6, 120, 11, 280);
        NavbarHandleHost.orientedBounds(shape, side, 40, 480, 300, 6, android.view.Surface.ROTATION_90);
        assertEquals(new android.graphics.RectF(0, 50, 6, 350), shape);
        NavbarHandleHost.orientedBounds(shape, side, 40, 480, 300, 6, android.view.Surface.ROTATION_270);
        assertEquals(new android.graphics.RectF(34, 50, 40, 350), shape);
    }

    @Test public void landscapeKeepsOnePixelOnlyOnTheBottomNavigationEdge() throws Exception {
        Bar bar = bar();
        NavbarHost host = host(bar);
        host.applySettings(true, false, NavbarStore.DEFAULT_SIZE, NavbarStore.DEFAULT_OPACITY);
        Object nav = source(WindowInsets.Type.navigationBars(), 24);
        WindowManager.LayoutParams params = params(nav);
        params.gravity = android.view.Gravity.BOTTOM;
        Display display = bar.mContext.getDisplay();
        android.graphics.Point size = new android.graphics.Point();
        display.getRealSize(size);
        int current = display.getRotation();
        int landscape = size.x > size.y ? current : (current + 1) % 4;
        host.onLayout(bar, params, landscape);
        assertEquals(Insets.of(0, 0, 0, 1), size(nav));
        host.onLayout(bar, params, (landscape + 1) % 4);
        assertEquals(Insets.NONE, size(nav));
        params.gravity = android.view.Gravity.RIGHT;
        host.onLayout(bar, params, landscape);
        assertEquals(Insets.NONE, size(nav));
    }

    @Test public void changesOnlyNavigationSizeAndPreservesImeOverridesAndGeometry() throws Exception {
        NavbarHost host = host(bar());
        Object navigation = source(WindowInsets.Type.navigationBars(), 24);
        Object gestures = source(WindowInsets.Type.mandatorySystemGestures(), 32);
        Object tappable = source(WindowInsets.Type.tappableElement(), 0);
        Object sideGestures = source(WindowInsets.Type.systemGestures(), 18);
        Class<?> overrideType = Class.forName("android.view.InsetsFrameProvider$InsetsSizeOverride");
        Object override = overrideType.getConstructor(int.class, Insets.class).newInstance(2011, Insets.of(0, 0, 0, 48));
        Object overrides = Array.newInstance(overrideType, 1);
        Array.set(overrides, 0, override);
        provider().getMethod("setInsetsSizeOverrides", overrides.getClass()).invoke(navigation, overrides);
        WindowManager.LayoutParams params = params(navigation, gestures, tappable, sideGestures);
        Object array = WindowManager.LayoutParams.class.getField("providedInsets").get(params);
        Object nativeOverrides = provider().getMethod("getInsetsSizeOverrides").invoke(navigation);
        host.applyNavigationInset(params, Insets.NONE);
        assertEquals(Insets.NONE, size(navigation));
        assertEquals(Insets.of(0, 0, 0, 32), size(gestures));
        assertEquals(Insets.NONE, size(tappable));
        assertEquals(Insets.of(0, 0, 0, 18), size(sideGestures));
        assertSame(array, WindowManager.LayoutParams.class.getField("providedInsets").get(params));
        assertSame(nativeOverrides, provider().getMethod("getInsetsSizeOverrides").invoke(navigation));
        assertEquals(1000, params.width);
        assertEquals(80, params.height);
        assertEquals(537133096, params.flags);
        assertEquals(2019, params.type);
    }

    @Test public void updatesBothEdgesOnMainAndRestoresFreshNativeParams() throws Exception {
        Bar bar = bar();
        NavbarHost host = host(bar);
        WindowManager.LayoutParams original = params(source(WindowInsets.Type.navigationBars(), 24));
        host.onLayout(bar, original, 0);
        host.applySettings(true, false, NavbarStore.DEFAULT_SIZE, NavbarStore.DEFAULT_OPACITY);
        assertEquals(1, bar.updates);
        assertTrue(bar.mainThread);
        assertNotSame(original, bar.latest);
        assertEquals(Insets.NONE, size(Array.get(WindowManager.LayoutParams.class.getField("providedInsets").get(bar.latest), 0)));
        host.applySettings(false, false, NavbarStore.DEFAULT_SIZE, NavbarStore.DEFAULT_OPACITY);
        assertEquals(2, bar.updates);
        assertEquals(Insets.of(0, 0, 0, 24), size(Array.get(WindowManager.LayoutParams.class.getField("providedInsets").get(bar.latest), 0)));
        host.applySettings(false, false, NavbarStore.DEFAULT_SIZE, NavbarStore.DEFAULT_OPACITY);
        assertEquals(2, bar.updates);
    }

    @Test public void defaultOffAndOnlyDefaultDisplayGesturesEligible() throws Exception {
        Bar bar = bar();
        NavbarHost host = host(bar);
        Object navigation = source(WindowInsets.Type.navigationBars(), 24);
        host.onLayout(bar, params(navigation), 0);
        assertEquals(Insets.of(0, 0, 0, 24), size(navigation));
        Display display = bar.mContext.getDisplay();
        assertNotNull(display);
        assertTrue(NavbarHost.eligible(true, display, 2));
        assertFalse(NavbarHost.eligible(false, display, 2));
        assertFalse(NavbarHost.eligible(true, null, 2));
        assertFalse(NavbarHost.eligible(true, display, 0));
        assertFalse(NavbarHost.eligible(true, display, 1));
        int second = ShadowDisplayManager.addDisplay("w720dp-h1280dp");
        Display secondary = bar.mContext.getSystemService(DisplayManager.class).getDisplay(second);
        assertNotNull(secondary);
        assertFalse(NavbarHost.eligible(true, secondary, 2));
    }

    @Test public void onlyOwnedBackgroundIsHiddenAndModeAndDisableRestoreIt() throws Exception {
        Bar bar = bar();
        NavbarHost host = host(bar);
        Drawable background = bar.mNavigationBarTransitions.mBarBackground;
        host.onLayout(bar, params(source(WindowInsets.Type.navigationBars(), 24)), 0);
        assertFalse(host.hideBackground(background));
        host.applySettings(true, false, NavbarStore.DEFAULT_SIZE, NavbarStore.DEFAULT_OPACITY);
        assertTrue(host.hideBackground(background));
        assertFalse(host.hideBackground(new ColorDrawable()));
        bar.mNavBarMode = 0;
        assertFalse(host.hideBackground(background));
        bar.mNavBarMode = 2;
        assertTrue(host.hideBackground(background));
        host.applySettings(false, false, NavbarStore.DEFAULT_SIZE, NavbarStore.DEFAULT_OPACITY);
        assertFalse(host.hideBackground(background));
    }

    @Test public void bottomStyleRequiresImmersionAndDoesNotRebuildInsets() throws Exception {
        Bar bar = bar();
        NavbarHost host = host(bar);
        host.onLayout(bar, params(source(WindowInsets.Type.navigationBars(), 24)), 0);
        host.applySettings(false, true, NavbarStore.DEFAULT_SIZE, NavbarStore.DEFAULT_OPACITY);
        assertFalse(host.bottomStyle());
        host.applySettings(true, true, NavbarStore.DEFAULT_SIZE, NavbarStore.DEFAULT_OPACITY);
        assertTrue(host.bottomStyle());
        host.applySettings(true, false, NavbarStore.DEFAULT_SIZE, NavbarStore.DEFAULT_OPACITY);
        assertFalse(host.bottomStyle());
        assertEquals(1, bar.updates);
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    public void handleTouchAddsOnlyItsBottomStripToTheNativeRegion() {
        Region region = new Region(8, 3, 20, 40);
        NavbarHandleHost.reserveStrip(region, 100, 2, 80, 32, 12);
        assertTrue(region.contains(10, 24));
        assertTrue(region.contains(100, 22));
        assertTrue(region.contains(179, 33));
        assertFalse(region.contains(140, 21));
        assertFalse(region.contains(140, 34));
        assertFalse(region.contains(99, 30));
        assertFalse(region.contains(180, 30));
    }

    @Test public void backgroundThreadCannotMutateNavigationLayout() throws Exception {
        Bar bar = bar();
        NavbarHost host = host(bar);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread thread = new Thread(() -> {
            try { host.applySettings(true, false, NavbarStore.DEFAULT_SIZE, NavbarStore.DEFAULT_OPACITY); } catch (Throwable error) { failure.set(error); }
        });
        thread.start();
        thread.join();
        assertTrue(failure.get() instanceof IllegalStateException);
        assertEquals(0, bar.updates);
    }
}
