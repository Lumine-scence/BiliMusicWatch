package io.github.bilimusic.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.util.AttributeSet;
import android.view.View;

/**
 * 屏幕边缘的局部圆弧进度条，对应 cassette 的 PartialCircularProgressIndicator：
 * startAngle=210°, sweep=120°, stroke=8dp，底轨 20% 透明。
 */
public class ArcProgressView extends View {

    private final Paint track = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint bar = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF oval = new RectF();
    private float progress = 0f;
    private int color = Color.WHITE;

    public ArcProgressView(Context c) { super(c); init(); }
    public ArcProgressView(Context c, AttributeSet a) { super(c, a); init(); }

    private void init() {
        float sw = getResources().getDisplayMetrics().density * 4f;  // 手表上 8dp 偏粗，用 4dp
        track.setStyle(Paint.Style.STROKE);
        track.setStrokeWidth(sw);
        track.setStrokeCap(Paint.Cap.ROUND);
        bar.setStyle(Paint.Style.STROKE);
        bar.setStrokeWidth(sw);
        bar.setStrokeCap(Paint.Cap.ROUND);
        setColor(color);
    }

    public void setColor(int c) {
        color = c;
        bar.setColor(c);
        track.setColor((c & 0x00FFFFFF) | 0x33000000);
        invalidate();
    }

    public void setProgress(float p) {
        progress = Math.max(0f, Math.min(1f, p));
        invalidate();
    }

    @Override protected void onDraw(Canvas canvas) {
        float inset = getResources().getDisplayMetrics().density * 6f;
        oval.set(inset, inset, getWidth() - inset, getHeight() - inset);
        canvas.drawArc(oval, 210f, 120f, false, track);
        canvas.drawArc(oval, 210f, 120f * progress, false, bar);
    }
}
