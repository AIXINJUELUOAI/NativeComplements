package dev.local.sunwindowdemo.features.minusone;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import android.graphics.Insets;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.ScrollView;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=35)
public class MinusOneActivityTest {
    @Test public void coldStartDoesNotReadInsetsBeforeDecorExists() {
        try (var controller = Robolectric.buildActivity(MinusOneActivity.class)) {
            var activity = controller.create().start().resume().visible().get();
            assertNotNull(activity.getWindow().peekDecorView());
            var content = (ViewGroup) activity.findViewById(android.R.id.content);
            var overlay = (ViewGroup) content.getChildAt(0);
            assertNull(overlay.getForeground());
            var root = (ViewGroup) overlay.getChildAt(0);
            var backdrop = (android.graphics.drawable.LayerDrawable) root.getBackground();
            var shadow = (android.graphics.drawable.GradientDrawable) backdrop.getDrawable(1);
            assertArrayEquals(new int[]{0x3d222222, 0x0a222222, 0x00222222}, shadow.getColors());
            assertEquals(Math.round(70 * activity.getResources().getDisplayMetrics().density), backdrop.getLayerHeight(1));
            assertEquals(android.view.Gravity.TOP | android.view.Gravity.FILL_HORIZONTAL, backdrop.getLayerGravity(1));
            var scroll = (ScrollView) root.getChildAt(1);
            root.dispatchApplyWindowInsets(new WindowInsets.Builder()
                    .setInsets(WindowInsets.Type.navigationBars(), Insets.of(0,0,0,50)).build());
            assertEquals(0, root.getPaddingBottom());
            assertEquals(50, scroll.getPaddingBottom());
            assertFalse(scroll.getClipToPadding());
        }
    }
}
