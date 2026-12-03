package io.github.bilimusic.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.text.TextPaint;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.widget.OverScroller;

import io.github.bilimusic.player.LyricLine;

import java.util.ArrayList;
import java.util.List;

/**
 * 歌词滚动视图（对应 cassette LyricsView）。
 *
 * 交互（用户要求）：
 *   - 中间有「判定线」，判定线所在的那一行就是"选中行"
 *   - 5 秒内没有滑动 → 实时跟随播放进度（选中行自动滚到判定线）
 *   - 滑动后进入手动浏览模式，不再跟随
 *   - 手动浏览时双击 → 把判定线那一行的时间点设成播放进度（跳转并同步歌词）
 */
public class LyricScrollView extends View {

    /** 判定线位置（占高度的比例）：0.5 = 正中 */
    private static final float JUDGE_RATIO = 0.5f;
    /** 无操作多久后恢复自动跟随（毫秒） */
    private static final long AUTO_FOLLOW_IDLE_MS = 5000;
    /** 双击判定间隔（毫秒） */
    private static final long DOUBLE_TAP_MS = 320;

    public interface Listener {
        /** 双击某一行：请求跳转到该行时间点 */
        void onSeekToLine(int index, long timeMs);
    }

    private final List<LyricLine> lines = new ArrayList<LyricLine>();
    /** 裁切后的文本缓存：index -> 已适配宽度的字符串 */
    private final java.util.HashMap<Integer, String> truncCache =
            new java.util.HashMap<Integer, String>();
    private int cachedWidth = 0;
    private final TextPaint paint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final Paint linePaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private int current = -1;            // 播放进度对应的行（自动跟随用）
    private float scrollY = 0f;          // 手动滚动偏移
    private float dragStartY = 0f;
    private float dragStartScroll = 0f;
    private long lastTouchTime = 0;
    private long lastTapTime = 0;
    private float lastTapY = 0;
    private boolean following = true;    // 是否自动跟随
    private String emptyHint = "";
    private Listener listener;

    // ---- 惯性滑动 ----
    private VelocityTracker velocity;
    private OverScroller scroller;
    private boolean flinging = false;
    /** 惯性最小触发速度（px/s），低于它视为普通松手 */
    private static final int FLING_MIN_VELOCITY = 250;
    /** 惯性最大速度（px/s），防止过快 */
    private static final int FLING_MAX_VELOCITY = 12000;
    /** 惯性减速系数：数值越大停得越快 */
    private static final float FLING_FRICTION = 1.6f;

    public LyricScrollView(Context c) { super(c); init(); }
    public LyricScrollView(Context c, AttributeSet a) { super(c, a); init(); }

    private void init() {
        paint.setTextAlign(Paint.Align.CENTER);
        paint.setColor(Color.WHITE);
        linePaint.setStyle(Paint.Style.FILL);
        linePaint.setColor(0x33FFFFFF);
        scroller = new OverScroller(getContext());
        setLayerType(LAYER_TYPE_HARDWARE, null);
    }

    public void setListener(Listener l) { listener = l; }

    public void setEmptyHint(String s) { emptyHint = s; invalidate(); }

    /**
     * 切歌时调用：轻量清空，不重建缓存，只标记"加载中"。
     * 比 setLines(null) 少一次 HashMap.clear + 一次 invalidate。
     */
    public void showLoadingHint() {
        if (lines.isEmpty() && emptyHint.length() > 0) return;
        lines.clear();
        emptyHint = "歌词加载中…";
        current = -1;
        scrollY = 0;
        following = true;
        flinging = false;
        if (scroller != null) scroller.forceFinished(true);
        invalidate();
    }

    public void setLines(List<LyricLine> l) {
        // 已经是空且传入也是空 → 无需任何处理
        if ((l == null || l.isEmpty()) && lines.isEmpty()) {
            return;
        }
        truncCache.clear();
        lines.clear();
        if (l != null) lines.addAll(l);
        current = -1;
        scrollY = 0;
        following = true;
        flinging = false;
        if (scroller != null) scroller.forceFinished(true);
        invalidate();
    }

    public void setCurrentIndex(int i) {
        if (i == current) return;
        current = i;
        // 5 秒内有过触摸 → 保持手动浏览；否则跟随
        following = (System.currentTimeMillis() - lastTouchTime) > AUTO_FOLLOW_IDLE_MS;
        if (following) scrollY = 0;
        invalidate();
    }

    public int lineCount() { return lines.size(); }
    public boolean isFollowing() { return following; }

    private float lineHeight() { return getHeight() * 0.16f; }

    /** 判定线的 Y 坐标 */
    private float judgeY() { return getHeight() * JUDGE_RATIO; }

    /** 手动/跟随共用的基准偏移：始终以 current 行对齐判定线 */
    private float baseOffset() {
        if (current >= 0 && current < lines.size()) return -current * lineHeight();
        return 0f;
    }

    /** 判定线当前对应第几行（手动浏览时用于双击跳转） */
    public int lineAtJudge() {
        if (lines.isEmpty()) return -1;
        float lh = lineHeight();
        // 某行 i 的 y = judgeY + baseOffset() + scrollY + i*lh
        // 令 y == judgeY → i = -(baseOffset + scrollY)/lh
        int idx = Math.round(-(baseOffset() + scrollY) / lh);
        if (idx < 0) idx = 0;
        if (idx >= lines.size()) idx = lines.size() - 1;
        return idx;
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        if (velocity == null) velocity = VelocityTracker.obtain();
        velocity.addMovement(e);

        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                dragStartY = e.getY();
                dragStartScroll = scrollY;
                lastTouchTime = System.currentTimeMillis();
                following = false;          // 一碰就退出跟随
                flinging = false;
                if (scroller != null && !scroller.isFinished()) scroller.forceFinished(true);
                return true;

            case MotionEvent.ACTION_MOVE: {
                float dy = e.getY() - dragStartY;
                if (Math.abs(dy) > 4) {
                    scrollY = dragStartScroll + dy;
                    clampScroll();
                }
                lastTouchTime = System.currentTimeMillis();
                invalidate();
                return true;
            }

            case MotionEvent.ACTION_UP: {
                lastTouchTime = System.currentTimeMillis();

                // 松手速度 → 惯性
                velocity.computeCurrentVelocity(1000, FLING_MAX_VELOCITY);
                float vy = velocity.getYVelocity();
                boolean moved = Math.abs(e.getY() - dragStartY) >= dp(12);

                if (moved && Math.abs(vy) > FLING_MIN_VELOCITY) {
                    startFling(vy);
                    recycleVelocity();
                    return true;
                }

                // 判断是否双击（只有几乎没移动才算点击）
                long now = System.currentTimeMillis();
                boolean tap = !moved;
                if (tap) {
                    if (now - lastTapTime < DOUBLE_TAP_MS
                            && Math.abs(e.getY() - lastTapY) < dp(40)) {
                        int idx = lineAtJudge();
                        if (idx >= 0 && idx < lines.size() && listener != null) {
                            listener.onSeekToLine(idx, lines.get(idx).timeMs);
                            following = true;
                            scrollY = 0;
                            current = idx;
                            invalidate();
                        }
                        lastTapTime = 0;
                    } else {
                        lastTapTime = now;
                        lastTapY = e.getY();
                    }
                }
                recycleVelocity();
                return true;
            }

            case MotionEvent.ACTION_CANCEL:
                lastTouchTime = System.currentTimeMillis();
                flinging = false;
                recycleVelocity();
                return true;
        }
        return super.onTouchEvent(e);
    }

    private void recycleVelocity() {
        if (velocity != null) {
            velocity.recycle();
            velocity = null;
        }
    }

    /** 启动惯性滑动：用 OverScroller 按摩擦减速 */
    private void startFling(float vy) {
        if (scroller == null) return;
        int max = maxScroll();
        // 只有一行（无可滚空间）时不启动惯性
        if (max <= 0) return;
        int startY = (int) scrollY;
        int minY = -max;   // 最上（最后一行在判定线）
        int maxY = 0;      // 最下（第一行在判定线）
        scroller.forceFinished(true);
        // 拖动时 scrollY = dragStartScroll + (手指Y位移)，即手指下滑(vy>0) → scrollY 增大。
        // 惯性必须同向：直接传 vy，取负会导致惯性反向。
        scroller.fling(0, startY, 0, (int) vy, 0, 0, minY, maxY, 0, (int) lineHeight());
        flinging = true;
        postInvalidateOnAnimation();
    }

    /** scrollY 的合法范围：0（第一行在判定线）到 -maxScroll（最后一行在判定线） */
    private int maxScroll() {
        if (lines.isEmpty()) return 0;
        return (int) ((lines.size() - 1) * lineHeight());
    }

    private void clampScroll() {
        int max = maxScroll();
        if (scrollY > 0) scrollY = 0;
        if (scrollY < -max) scrollY = -max;
    }

    private int dp(float v) {
        return (int) (v * getResources().getDisplayMetrics().density);
    }

    /** 由外部（播放进度回调）驱动重绘，保证 5 秒后能自动回到跟随 */
    public void tick() {
        // 惯性还没停就先不打断，等它自然停下再判定 5 秒
        if (flinging) return;
        if (!following && System.currentTimeMillis() - lastTouchTime > AUTO_FOLLOW_IDLE_MS) {
            following = true;
            scrollY = 0;
        }
        if (following) invalidate();
    }

    /** OverScroller 的驱动：每帧取当前位置写回 scrollY，未结束就继续请求下一帧 */
    @Override public void computeScroll() {
        if (scroller != null && scroller.computeScrollOffset()) {
            scrollY = scroller.getCurrY();
            clampScroll();
            invalidate();
        } else if (flinging) {
            flinging = false;
        }
    }

    @Override protected void onDraw(Canvas canvas) {
        if (lines.isEmpty()) {
            if (emptyHint.length() > 0) {
                paint.setTextSize(getHeight() * 0.075f);
                paint.setColor(0x80FFFFFF);
                paint.setFakeBoldText(false);
                String[] parts = emptyHint.split("\n");
                float lh = getHeight() * 0.1f;
                float startY = judgeY() - (parts.length - 1) * lh / 2f;
                for (int i = 0; i < parts.length; i++) {
                    canvas.drawText(parts[i], getWidth() / 2f, startY + i * lh, paint);
                }
            }
            drawJudgeLine(canvas);
            return;
        }

        float lh = lineHeight();
        // 基准始终以 current 对齐判定线；手动模式靠 scrollY 叠加
        float baseOffset = baseOffset();

        int first = Math.max(0, (int) ((-judgeY() - baseOffset - scrollY) / lh) - 1);
        int last = Math.min(lines.size() - 1,
                (int) ((getHeight() - judgeY() - baseOffset - scrollY) / lh) + 1);

        int judgeIdx = lineAtJudge();

        for (int i = first; i <= last; i++) {
            float y = judgeY() + baseOffset + scrollY + i * lh;
            float dist = Math.abs(y - judgeY()) / lh;
            float alpha = Math.max(0.18f, 1f - dist * 0.34f);
            boolean isJudge = (i == judgeIdx);
            float size = getHeight() * (isJudge ? 0.062f : 0.050f);
            paint.setTextSize(size);
            int c = isJudge ? Color.WHITE : 0x00FFFFFF;
            paint.setColor((c & 0x00FFFFFF) | (((int) (alpha * 255)) << 24));
            paint.setFakeBoldText(isJudge);
            String t = getTruncated(i, getWidth() * 0.86f);
            canvas.drawText(t, getWidth() / 2f, y + size * 0.35f, paint);
        }

        drawJudgeLine(canvas);
    }

    /** 取裁切后的文本（带缓存，宽度变化时失效） */
    private String getTruncated(int idx, float maxW) {
        int w = getWidth();
        if (w != cachedWidth) {
            truncCache.clear();
            cachedWidth = w;
        }
        String cached = truncCache.get(idx);
        if (cached != null) return cached;
        String t = lines.get(idx).text;
        if (t == null) t = "";
        if (paint.measureText(t) > maxW) {
            int n = t.length();
            while (n > 1 && paint.measureText(t.substring(0, n) + "…") > maxW) n--;
            t = t.substring(0, n) + "…";
        }
        truncCache.put(idx, t);
        return t;
    }

    /** 判定线：一条细横线 + 两端小点，提示"这一行" */
    private void drawJudgeLine(Canvas canvas) {
        float y = judgeY();
        float w = getWidth();
        float inset = w * 0.06f;
        linePaint.setColor(following ? 0x33FB7299 : 0x66FB7299);
        linePaint.setStrokeWidth(dp(1.5f));
        canvas.drawLine(inset, y, w - inset, y, linePaint);
        linePaint.setColor(following ? 0x88FB7299 : 0xCCFB7299);
        canvas.drawCircle(inset, y, dp(2.5f), linePaint);
        canvas.drawCircle(w - inset, y, dp(2.5f), linePaint);
    }
}
