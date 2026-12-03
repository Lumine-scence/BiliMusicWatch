package io.github.bilimusic.ui;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Shader;
import android.view.View;

/**
 * 圆形封面（对应样例里的圆盘封面）。
 *
 * 用 BitmapShader 做圆形裁剪，比 Canvas.clipPath 快，
 * 且自带抗锯齿。外面加一圈淡色描边，和样例视觉一致。
 */
public class CircleCoverView extends View {

    private final Paint imgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ringPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private Bitmap cover;

    public CircleCoverView(Context c) {
        super(c);
        ringPaint.setStyle(Paint.Style.STROKE);
        ringPaint.setStrokeWidth(dp(2));
        ringPaint.setColor(0x33FFFFFF);
        bgPaint.setColor(0xFF1A1A1A);
        setLayerType(LAYER_TYPE_HARDWARE, null);
    }

    private float dp(float v) {
        return v * getResources().getDisplayMetrics().density;
    }

    public void setCover(Bitmap b) {
        cover = b;
        if (b != null) {
            // 居中裁切铺满圆
            Matrix m = new Matrix();
            float bw = b.getWidth(), bh = b.getHeight();
            float size = Math.min(bw, bh);
            float scale = 1f;
            m.postScale(scale, scale);
            BitmapShader shader = new BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
            // 用 matrix 把图片中心对准圆心
            Matrix s = new Matrix();
            float r = getWidth() > 0 ? Math.min(getWidth(), getHeight()) / 2f : dp(48);
            float sc = (r * 2) / size;
            s.postScale(sc, sc);
            s.postTranslate(-(bw - size) / 2f * sc, -(bh - size) / 2f * sc);
            shader.setLocalMatrix(s);
            imgPaint.setShader(shader);
        } else {
            imgPaint.setShader(null);
        }
        invalidate();
    }

    @Override protected void onDraw(Canvas canvas) {
        float cx = getWidth() / 2f, cy = getHeight() / 2f;
        float r = Math.min(getWidth(), getHeight()) / 2f - dp(1);
        if (r <= 0) return;

        if (cover == null || cover.isRecycled() || imgPaint.getShader() == null) {
            canvas.drawCircle(cx, cy, r, bgPaint);
        } else {
            canvas.drawCircle(cx, cy, r, imgPaint);
        }
        canvas.drawCircle(cx, cy, r, ringPaint);
    }
}
