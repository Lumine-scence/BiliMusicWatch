package io.github.bilimusic.ui;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.util.AttributeSet;
import android.view.View;

/**
 * 全屏封面背景：等比放大铺满 + 压暗，对应 cassette 的 FadedAlbumArt。
 */
public class CoverBackgroundView extends View {

    private Bitmap cover;
    private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
    private final Rect src = new Rect();
    private final RectF dst = new RectF();

    public CoverBackgroundView(Context c) { super(c); init(); }
    public CoverBackgroundView(Context c, AttributeSet a) { super(c, a); init(); }

    private void init() {
        paint.setAlpha(180);   // ≈0.7 alpha，与 cassette 一致
        setLayerType(LAYER_TYPE_HARDWARE, null);
    }

    public void setCover(Bitmap b) {
        cover = b;
        invalidate();
    }

    @Override protected void onDraw(Canvas canvas) {
        canvas.drawColor(Color.BLACK);
        if (cover == null || cover.isRecycled()) return;
        int vw = getWidth(), vh = getHeight();
        int bw = cover.getWidth(), bh = cover.getHeight();
        float s = Math.max((float) vw / bw, (float) vh / bh);
        float w = bw * s, h = bh * s;
        float l = (vw - w) / 2f, t = (vh - h) / 2f;
        src.set(0, 0, bw, bh);
        dst.set(l, t, l + w, t + h);
        canvas.drawBitmap(cover, src, dst, paint);
    }
}
