package dev.local.sunwindowdemo.features.appvolume;

import android.app.Dialog;
import android.content.Context;
import android.view.View;
import java.util.ArrayList;
import java.util.Collection;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=35)
public class MediaVolumeControlTest {
    @Test public void bothBindingsReachThePrivateNativeTouchableOwner() throws Exception {
        var legacy = MediaVolumeAccess.resolve(LosBinder.class, NativeDialog.class, Scope.class, Model.class);
        var qpr2 = MediaVolumeAccess.resolve(Qpr2Binder.class, NativeDialog.class, Scope.class, Model.class);
        var old = new LosBinder();
        var modern = new Qpr2Binder();
        assertEquals(3, legacy.bind().getParameterCount());
        assertEquals(4, qpr2.bind().getParameterCount());
        assertSame(old.viewModel.touchableBoundsViews, legacy.bounds(old));
        assertSame(modern.viewModel.touchableBoundsViews, qpr2.bounds(modern));
        assertThrows(NoSuchFieldException.class,
                () -> MediaVolumeAccess.resolve(IncompleteBinder.class, NativeDialog.class, Scope.class, Model.class));
    }

    @Test public void clickTogglesMixerAndLongClickUsesNativeSettings() {
        View button = new View(RuntimeEnvironment.getApplication());
        var enabled = new AtomicBoolean(true);
        var toggles = new AtomicInteger();
        var settings = new AtomicInteger();
        MediaVolumeModule.bindVolumeControl(button, view -> {
            assertSame(button, view);
            settings.incrementAndGet();
        }, () -> {
            if (!enabled.get()) return false;
            toggles.incrementAndGet();
            return true;
        });

        assertTrue(button.performClick());
        assertEquals(1, toggles.get());
        assertEquals(0, settings.get());
        assertTrue(button.performLongClick());
        assertEquals(1, toggles.get());
        assertEquals(1, settings.get());
        enabled.set(false);
        assertTrue(button.performClick());
        assertEquals(1, toggles.get());
        assertEquals(2, settings.get());
    }

    @Test public void preservesNativeLongClickAndDoesNotInventMissingSettingsAction() {
        View button = new View(RuntimeEnvironment.getApplication());
        button.setOnLongClickListener(view -> true);
        MediaVolumeModule.bindVolumeControl(button, view -> fail("native click"), () -> true);
        assertTrue(button.performLongClick());

        View noNativeClick = new View(button.getContext());
        MediaVolumeModule.bindVolumeControl(noNativeClick, null, () -> true);
        assertFalse(noNativeClick.hasOnLongClickListeners());
    }

    @Test public void detachingRestoresOnlyListenersOwnedByTheMixer() throws Exception {
        View button = new View(RuntimeEnvironment.getApplication());
        var nativeCalls = new AtomicInteger();
        View.OnClickListener original = view -> nativeCalls.incrementAndGet();
        button.setOnClickListener(original);
        var access = MediaVolumeModule.ControlAccess.resolve();
        var binding = MediaVolumeModule.bindVolumeControl(button, original, () -> true);
        binding.restore(button, access);
        assertFalse(button.hasOnLongClickListeners());
        assertTrue(button.performClick());
        assertEquals(1, nativeCalls.get());

        var replaced = MediaVolumeModule.bindVolumeControl(button, original, () -> true);
        var newerNativeCalls = new AtomicInteger();
        button.setOnClickListener(view -> newerNativeCalls.incrementAndGet());
        replaced.restore(button, access);
        assertTrue(button.performClick());
        assertEquals(1, nativeCalls.get());
        assertEquals(1, newerNativeCalls.get());
    }

    static final class Scope {}
    static final class Model { private final Collection<View> touchableBoundsViews = new ArrayList<>(); }
    static final class Visibility { private void resetDismissTimeout() {} }
    static final class NativeDialog extends Dialog {
        private final boolean isVolumeDialogVertical = true;
        private final Visibility visibilityInteractor = new Visibility();
        NativeDialog(Context context) { super(context); }
    }
    static final class LosBinder {
        private final Model viewModel = new Model();
        void bind(Scope scope, Dialog dialog, boolean vertical) {}
    }
    static final class Qpr2Binder {
        private final Model viewModel = new Model();
        void bind(Scope scope, Dialog dialog, boolean vertical, boolean animate) {}
    }
    static final class IncompleteBinder { void bind(Scope scope, Dialog dialog, boolean vertical) {} }
}
