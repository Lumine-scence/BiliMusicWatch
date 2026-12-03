package io.github.bilimusic.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.MotionEvent;
import android.view.View;

/**
 * 可拖动的进度条（对应样例里的红色圆点 + 灰轨道）。
 *
 * 拖动时只更新本地显示，松手才真正 seek，
 * 避免拖动过程中频繁 seek 造成卡顿。
 */
public class SeekBarView extends View {

    public interface Listener {
        /** 用户松手，请求 seek 到指定毫秒 */
        void onSeek(int ms);
    }

    private final Paint trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint progressPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint thumbPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private int durationMs = 0;
    private int positionMs = 0;
    private boolean dragging = false;
    private float dragRatio = 0f;
    private Listener listener;

    public SeekBarView(Context c) {
        super(c);
        trackPaint.setColor(0xFF444448);
        progressPaint.setColor(0xFFFF3B30);   // 样例里的红色
        thumbPaint.setColor(0xFFFF3B30);
        setLayerType(LAYER_TYPE_HARDWARE, null);
    }

    private float dp(float v) {
        return v * getResources().getDisplayMetrics().density;
    }

    public void setListener(Listener l) { listener = l; }

    /** 由播放进度驱动（拖动中忽略） */
    public void setProgress(int posMs, int durMs) {
        this.durationMs = durMs;
        if (!dragging) {
            this.positionMs = posMs;
            invalidate();
        }
    }

    private float ratio() {
        if (dragging) return dragRatio;
        if (durationMs <= 0) return 0f;
        return Math.max(0f, Math.min(1f, (float) positionMs / durationMs));
    }

    private float trackLeft() { return dp(6); }
    private float trackRight() { return getWidth() - dp(6); }

    @Override protected void onDraw(Canvas canvas) {
        float cy = getHeight() / 2f;
        float left = trackLeft(), right = trackRight();
        float h = dp(3);
        float thumbR = dp(7);
        // 轨道两端留出圆点半径，避免拖到头时圆点被裁
        float usableLeft = left + thumbR;
        float usableRight = right - thumbR;
        float r = ratio();
        float thumbX = usableLeft + (usableRight - usableLeft) * r;

        // 底轨
        canvas.drawRoundRect(left, cy - h / 2, right, cy + h / 2, h / 2, h / 2, trackPaint);
        // 已播放
        if (thumbX > left) {
            canvas.drawRoundRect(left, cy - h / 2, thumbX, cy + h / 2, h / 2, h / 2, progressPaint);
        }
        // 圆点
        canvas.drawCircle(thumbX, cy, thumbR, thumbPaint);
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
            case MotionEvent.ACTION_MOVE: {
                dragging = true;
                float left = trackLeft() + dp(7);
                float right = trackRight() - dp(7);
                float x = Math.max(left, Math.min(e.getX(), right));
                dragRatio = right > left ? (x - left) / (right - left) : 0f;
                invalidate();
                // 拖动时不要被父容器（播放页手势）抢走
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                return true;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL: {
                if (dragging) {
                    dragging = false;
                    int target = (int) (durationMs * dragRatio);
                    if (durationMs > 0) {
                        positionMs = target;
                        if (listener != null) listener.onSeek(target);
                    }
                    invalidate();
                }
                return true;
            }
        }
        return super.onTouchEvent(e);
    }
}
