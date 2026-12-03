package dev.local.sunwindowdemo.features.bluetooth;

import android.animation.ValueAnimator;
import android.app.AlertDialog;
import android.app.Dialog;
import android.bluetooth.BluetoothDevice;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.drawable.ColorDrawable;
import android.hardware.display.DisplayManager;
import android.view.Gravity;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.WindowMetrics;
import android.view.animation.AnimationUtils;
import android.widget.FrameLayout;
import android.widget.ScrollView;
import androidx.core.view.OneShotPreDrawListener;
import java.text.NumberFormat;
import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

final class BluetoothPanel implements AutoCloseable {
    record Charge(int level, boolean charging) {}

    record Device(String name, int battery, Charge left, Charge box, Charge right,
                  EarbudModel model, boolean splitCapable, boolean headset, boolean activeAudio, Bitmap icon) {
        Device(String name, int battery, Charge left, Charge box, Charge right,
               EarbudModel model, boolean splitCapable, boolean headset, boolean activeAudio) {
            this(name, battery, left, box, right, model, splitCapable, headset, activeAudio, null);
        }

        Device withBattery(EarbudControl.Battery value) {
            return value == null ? this : new Device(name, battery,
                    value.left() == null ? left : value.left(),
                    value.box() == null ? box : value.box(),
                    value.right() == null ? right : value.right(), model, splitCapable, headset, activeAudio, icon);
        }

        boolean splitBattery() {
            return model != EarbudModel.UNKNOWN || splitCapable || left != null || box != null || right != null;
        }

        boolean completeBattery() {
            return left != null && box != null && right != null;
        }

        boolean hasBatteryParts() {
            return left != null || box != null || right != null;
        }

        int earBattery() {
            if (left != null && right != null) return Math.min(left.level(), right.level());
            if (left != null) return left.level();
            if (right != null) return right.level();
            return battery;
        }

        String footerText(NumberFormat format) {
            var values = new java.util.ArrayList<String>();
            if (left != null) values.add("左" + format.format(left.level() / 100.0));
            if (right != null) values.add("右" + format.format(right.level() / 100.0));
            if (box != null) values.add("仓" + format.format(box.level() / 100.0));
            if (!values.isEmpty()) return String.join("\u2009", values);
            return battery < 0 ? "蓝牙设备" : format.format(battery / 100.0);
        }
    }

    record Row(BluetoothDevice key, Device device, EarbudControl.NoiseSetting noise, boolean changing, String error) {
        boolean canChangeNoise() {
            return EarbudControl.canChangeMode(noise, changing, error);
        }
    }

    private final Context context;
    private final Dialog dialog;
    private final boolean popup;
    private boolean closing;
    private volatile BluetoothDevice expanded;
    private final BluetoothPanelContent content;
    private final FrameLayout outer;

    static Dialog arrivalDialog(Context context, int displayId) {
        var display = context.getSystemService(DisplayManager.class).getDisplay(displayId);
        if (display == null) return null;
        // TYPE_STATUS_BAR_SUB_PANEL is the window type already used by the SystemUI window menu.
        int type = 2017;
        var windowContext = context.createWindowContext(display, type, null);
        var dialog = new Dialog(windowContext, android.R.style.Theme_DeviceDefault_DayNight);
        dialog.getWindow().setType(type);
        return dialog;
    }

    BluetoothPanel(Dialog dialog, boolean popup, boolean overEar,
                   BiConsumer<BluetoothDevice, EarbudControl.NoiseSetting> changeMode,
                   Consumer<BluetoothDevice> selectionChanged, Consumer<Throwable> failed) {
        this.dialog = dialog;
        this.popup = popup;
        context = dialog.getContext();
        var window = dialog.getWindow();
        window.clearFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED);
        var windows = context.getSystemService(WindowManager.class);
        var metrics = windows.getCurrentWindowMetrics();
        var bars = metrics.getWindowInsets().getInsetsIgnoringVisibility(
                WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
        int available = metrics.getBounds().height() - bars.top - bars.bottom;
        int arrivalHeight = Math.max(dp(64), Math.min(dp(394), available - dp(32)));
        int availableWidth = metrics.getBounds().width() - bars.left - bars.right;
        int sheetWidth = availableWidth <= dp(560) ? WindowManager.LayoutParams.MATCH_PARENT : dp(560);

        content = new BluetoothPanelContent(context, popup, overEar,
                arrivalHeight / context.getResources().getDisplayMetrics().density, changeMode, selected -> {
                    expanded = selected;
                    selectionChanged.accept(selected);
                }, this::dismiss, failed);
        outer = popup ? new FrameLayout(context) : new FrameLayout(context) {
            @Override protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
                int cap = centerHeight(windows.getCurrentWindowMetrics());
                if (MeasureSpec.getMode(heightMeasureSpec) != MeasureSpec.UNSPECIFIED) {
                    cap = Math.min(cap, MeasureSpec.getSize(heightMeasureSpec));
                }
                super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(cap, MeasureSpec.AT_MOST));
            }
        };
        try {
            View body = content.view();
            if (popup) {
                outer.addView(body, new FrameLayout.LayoutParams(-1, -2));
                window.requestFeature(Window.FEATURE_NO_TITLE);
                window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
                dialog.setContentView(outer);
                window.setLayout(sheetWidth, WindowManager.LayoutParams.WRAP_CONTENT);
                if (ValueAnimator.areAnimatorsEnabled()) outer.setAlpha(0f);
            } else {
                var scroll = new ScrollView(context);
                int gutter = dp(16);
                scroll.setPadding(gutter, 0, gutter, 0);
                scroll.setVerticalScrollBarEnabled(false);
                scroll.setOutlineProvider(new ViewOutlineProvider() {
                    @Override public void getOutline(View view, Outline outline) {
                        int right = view.getWidth() - gutter;
                        if (right > gutter && view.getHeight() > 0) {
                            outline.setRoundRect(gutter, 0, right, view.getHeight(), dp(22));
                        }
                    }
                });
                scroll.setClipToOutline(true);
                scroll.addView(body, new ScrollView.LayoutParams(-1, -2));
                var viewport = new FrameLayout.LayoutParams(-1, -2);
                viewport.topMargin = viewport.bottomMargin = gutter;
                outer.addView(scroll, viewport);
                // SystemUIDialog installs AlertController's content in onCreate.
                ((AlertDialog) dialog).setView(outer, 0, 0, 0, 0);
                window.setGravity(Gravity.CENTER);
            }
        } catch (RuntimeException | LinkageError failure) {
            content.close();
            throw failure;
        }
        if (popup) {
            window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            window.addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                    | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL);
            window.setGravity(Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
            var params = window.getAttributes();
            params.setFitInsetsTypes(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            params.setFitInsetsIgnoringVisibility(true);
            params.y = dp(8);
            window.setAttributes(params);
            window.setWindowAnimations(0);
        }
    }

    void onShown() {
        if (popup) {
            if (outer.getAlpha() == 0f) OneShotPreDrawListener.add(outer, () -> {
                if (closing) return;
                outer.setTranslationY(outer.getHeight());
                outer.setAlpha(1f);
                slideTo(0f, 260, android.R.interpolator.linear_out_slow_in).start();
            });
            return;
        }
        View decor = dialog.getWindow().getDecorView();
        var inset = new android.graphics.Rect();
        // The launch animator may move the native background from decor to a parent wrapper.
        for (android.view.ViewParent parent = outer.getParent(); parent instanceof android.view.ViewGroup group;
                parent = group.getParent()) {
            var background = group.getBackground();
            if (background != null) {
                var optical = background.getOpticalInsets();
                inset.left = Math.max(inset.left, optical.left);
                inset.top = Math.max(inset.top, optical.top);
                inset.right = Math.max(inset.right, optical.right);
                inset.bottom = Math.max(inset.bottom, optical.bottom);
            }
            if (group == decor) break;
            group.setPadding(0, 0, 0, 0);
        }
        // Preserve the native background's optical insets, separately from the scroll viewport spacing.
        outer.setPadding(Math.max(0, inset.left - decor.getPaddingLeft()),
                Math.max(0, inset.top - decor.getPaddingTop()),
                Math.max(0, inset.right - decor.getPaddingRight()),
                Math.max(0, inset.bottom - decor.getPaddingBottom()));
    }

    void update(List<Row> devices) {
        if (!closing) content.setRows(devices);
    }

    boolean isClosing() {
        return closing;
    }

    BluetoothDevice expanded() { return expanded; }

    void dismiss() {
        if (closing) return;
        closing = true;
        if (!popup || !outer.isLaidOut() || outer.getAlpha() == 0f || !ValueAnimator.areAnimatorsEnabled()) {
            dialog.dismiss();
            return;
        }
        int height = outer.getHeight();
        long duration = Math.max(90, Math.round(200 * (1f - outer.getTranslationY() / height)));
        slideTo(height, duration, android.R.interpolator.fast_out_linear_in)
                .withEndAction(dialog::dismiss).start();
    }

    private android.view.ViewPropertyAnimator slideTo(float translation, long duration, int interpolator) {
        outer.animate().cancel();
        return outer.animate().translationY(translation).withLayer().setDuration(duration)
                .setInterpolator(AnimationUtils.loadInterpolator(context, interpolator));
    }

    @Override public void close() {
        closing = true;
        outer.animate().cancel();
        content.close();
    }

    private static int centerHeight(WindowMetrics metrics) {
        var bars = metrics.getWindowInsets().getInsetsIgnoringVisibility(
                WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
        return centerHeightLimit(metrics.getBounds().height() - bars.top - bars.bottom);
    }

    static int centerHeightLimit(int availableHeight) {
        return Math.max(0, availableHeight) / 2;
    }

    private int dp(int value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }
}
