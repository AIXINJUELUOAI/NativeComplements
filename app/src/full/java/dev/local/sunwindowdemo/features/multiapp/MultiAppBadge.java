package dev.local.sunwindowdemo.features.multiapp;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;

/** Independent corner layer; it never edits Launcher or PackageManager's cached bitmap. */
final class MultiAppBadge extends Drawable {
    private final int value;
    private final int background;
    private final int foreground;
    private final String number;
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);

    MultiAppBadge(int number, int background, int foreground) {
        value = number;
        this.background = background;
        this.foreground = foreground;
        this.number = Integer.toString(number);
        fill.setColor(background);
        text.setColor(foreground);
        text.setTextAlign(Paint.Align.CENTER);
        text.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
    }

    @Override public void draw(Canvas canvas) {
        var bounds = getBounds();
        float size = Math.min(bounds.width(), bounds.height());
        if (size <= 0) return;
        float x = bounds.exactCenterX(), y = bounds.exactCenterY();
        canvas.drawCircle(x, y, size * .47f, fill);
        text.setTextSize(size * .64f);
        float width = text.measureText(number);
        if (width > size * .76f) text.setTextSize(text.getTextSize() * size * .76f / width);
        canvas.drawText(number, x, y - (text.ascent() + text.descent()) / 2f, text);
    }

    @Override public void setAlpha(int alpha) {
        fill.setAlpha(alpha);
        text.setAlpha(alpha);
        invalidateSelf();
    }

    @Override public void setColorFilter(ColorFilter filter) {
        fill.setColorFilter(filter);
        text.setColorFilter(filter);
        invalidateSelf();
    }

    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }

    @Override public ConstantState getConstantState() {
        return new ConstantState() {
            @Override public Drawable newDrawable() { return new MultiAppBadge(value, background, foreground); }
            @Override public int getChangingConfigurations() { return 0; }
        };
    }
}
