package io.github.bilimusic.ui;

import android.graphics.drawable.GradientDrawable;

/** 统一的小尺寸圆角面板样式（避免每个页面各自处理圆角背景）。 */
public final class UiKit {

    private UiKit() {}

    public static GradientDrawable card(int color, float radiusPx) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(radiusPx);
        return d;
    }

    public static GradientDrawable pill(int color, float radiusPx, int strokeColor, int strokePx) {
        GradientDrawable d = card(color, radiusPx);
        if (strokePx > 0) d.setStroke(strokePx, strokeColor);
        return d;
    }
}
