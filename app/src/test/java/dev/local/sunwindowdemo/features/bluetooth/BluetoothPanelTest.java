package dev.local.sunwindowdemo.features.bluetooth;

import android.app.AlertDialog;
import android.app.Dialog;
import android.view.Gravity;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.View;
import android.view.ViewGroup;
import androidx.compose.ui.platform.ComposeView;
import java.text.NumberFormat;
import java.util.List;
import java.util.Locale;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public final class BluetoothPanelTest {
    @Test
    public void arrivalUsesBottomSheetWithoutTakingFocus() {
        var dialog = new Dialog(RuntimeEnvironment.getApplication(), android.R.style.Theme_Material_Light);
        var panel = new BluetoothPanel(dialog, true, false, (device, mode) -> {}, selected -> {}, failure -> {
            throw new AssertionError(failure);
        });
        try {
            dialog.show();
            panel.onShown();
            assertTrue(hasComposeContent(dialog.getWindow().getDecorView()));
            var params = dialog.getWindow().getAttributes();
            assertEquals(Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL, params.gravity);
            assertEquals(WindowManager.LayoutParams.WRAP_CONTENT, params.height);
            assertTrue((params.flags & WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE) != 0);
            assertTrue((params.getFitInsetsTypes() & WindowInsets.Type.navigationBars()) != 0);
            assertTrue(params.isFitInsetsIgnoringVisibility());
            assertTrue(params.y > 0);
        } finally {
            dialog.dismiss();
            panel.close();
        }
    }

    @Test
    public void nativeAlertCreationRetainsBluetoothCenterContent() {
        var dialog = new AlertDialog.Builder(RuntimeEnvironment.getApplication(),
                android.R.style.Theme_Material_Light_Dialog_Alert).create();
        var panel = new BluetoothPanel(dialog, false, false, (device, mode) -> {}, selected -> {}, failure -> {
            throw new AssertionError(failure);
        });
        var charge = new BluetoothPanel.Charge(84, false);
        var headset = new BluetoothPanel.Device("OPPO Enco Air4 Pro", 84, charge, charge, charge, EarbudModel.OPPO_AIR4_PRO, true, true, false);
        panel.update(List.of(new BluetoothPanel.Row(null, headset, null, false, "")));

        dialog.show();
        try {
            View decor = dialog.getWindow().getDecorView();
            assertTrue(hasComposeContent(decor));
            // SystemUI's background can include transparent margins outside its visible card.
            decor.setBackground(new android.graphics.drawable.InsetDrawable(
                    new android.graphics.drawable.ColorDrawable(android.graphics.Color.WHITE), 17, 11, 19, 13));
            decor.setPadding(0, 0, 0, 0);
            panel.onShown();
            View compose = findComposeContent(decor);
            View outer = (View) compose.getParent().getParent();
            assertEquals(17, outer.getPaddingLeft());
            assertEquals(19, outer.getPaddingRight());
            assertEquals(11, outer.getPaddingTop());
            assertEquals(13, outer.getPaddingBottom());
            var background = decor.getBackground();
            decor.setBackground(null);
            ((View) outer.getParent()).setBackground(background);
            panel.onShown();
            assertEquals(17, outer.getPaddingLeft() + decor.getPaddingLeft());
            assertEquals(Math.max(13, decor.getPaddingBottom()), outer.getPaddingBottom() + decor.getPaddingBottom());
            decor.setPadding(17, 11, 19, 13);
            panel.onShown();
            assertEquals(0, outer.getPaddingLeft());
            assertEquals(0, outer.getPaddingBottom());
        } finally {
            dialog.dismiss();
            panel.close();
        }
    }

    @Test
    public void deviceCenterHeightIsCappedAtHalfTheSafeArea() {
        assertEquals(360, BluetoothPanel.centerHeightLimit(720));
        assertEquals(410, BluetoothPanel.centerHeightLimit(821));
        assertEquals(0, BluetoothPanel.centerHeightLimit(-1));
    }

    @Test
    public void footerShowsAllReportedBatteryParts() {
        var left = new BluetoothPanel.Charge(84, false);
        var right = new BluetoothPanel.Charge(71, false);
        var box = new BluetoothPanel.Charge(28, true);
        var headset = new BluetoothPanel.Device("OPPO Enco Air4 Pro", 100, left, null, null, EarbudModel.OPPO_AIR4_PRO, false, true, false);
        var complete = headset.withBattery(new EarbudControl.Battery(null, box, right));
        assertEquals("左84%\u2009右71%\u2009仓28%", complete.footerText(NumberFormat.getPercentInstance(Locale.US)));
    }

    @Test
    public void aMissingVendorReadingUsesOnlyTheCurrentSystemReading() {
        var device = new BluetoothPanel.Device("TWS", 60, new BluetoothPanel.Charge(60, false),
                null, null, EarbudModel.OPPO_AIR4_PRO, true, true, false);
        var format = NumberFormat.getPercentInstance(Locale.US);
        assertEquals("左60%\u2009仓28%", device.withBattery(new EarbudControl.Battery(
                null, new BluetoothPanel.Charge(28, false), null)).footerText(format));
        assertEquals("左60%", device.withBattery(new EarbudControl.Battery(null, null, null)).footerText(format));
        assertEquals("左60%", device.withBattery(null).footerText(format));
    }

    @Test
    public void footerPrefersActiveHeadsetAlongsideOtherAccessories() {
        var band = new BluetoothPanel.Device("Band", 48, null, null, null, EarbudModel.UNKNOWN, false, false, false);
        var active = new BluetoothPanel.Device("Active", 80, null, null, null, EarbudModel.OPPO_AIR4_PRO, true, true, true);
        var other = new BluetoothPanel.Device("Other", 90, null, null, null, EarbudModel.OPPO_AIR4_PRO, true, true, false);
        assertSame(active, BluetoothCenter.footerDevice(List.of(band, other, active)));
        assertSame(other, BluetoothCenter.footerDevice(List.of(band, other)));
    }

    private static View findComposeContent(View view) {
        if (view instanceof ComposeView) return view;
        if (view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                var found = findComposeContent(group.getChildAt(i));
                if (found != null) return found;
            }
        }
        return null;
    }

    private static boolean hasComposeContent(View view) {
        if (view instanceof ComposeView) return true;
        if (view instanceof ViewGroup group) {
            for (int index = 0; index < group.getChildCount(); index++) {
                if (hasComposeContent(group.getChildAt(index))) return true;
            }
        }
        return false;
    }
}
