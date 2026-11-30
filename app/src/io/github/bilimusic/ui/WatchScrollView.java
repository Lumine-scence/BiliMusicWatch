package io.github.bilimusic.ui;

import android.content.Context;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.widget.FrameLayout;
import android.widget.OverScroller;

/**
 * 播放队列专用的滚动容器（完全自绘滚动，不继承 ScrollView）。
 *
 * 为什么不用 ScrollView：
 *   ScrollView 内部有自己的 OverScroller 和触摸状态机，我们再接管 onTouchEvent /
 *   computeScroll 就会形成两套滚动状态互相打架 —— 表现为「不跟手」和偶发跳位。
 *   这里直接继承 FrameLayout，滚动手感、惯性、回弹全部由自己掌控，
 *   与 LyricScrollView 使用同一套参数和算法。
 */
public class WatchScrollView extends FrameLayout {

    /** 惯性参数与 LyricScrollView 完全一致 */
    private static final int FLING_MIN = 250;
    private static final int FLING_MAX = 12000;

    private final OverScroller scroller;
    private final int touchSlop;
    private final int maxOverScroll;

    private VelocityTracker velocity;
    private float downY;
    private int startScroll;
    private boolean dragging;
    private boolean settling;
    private int scrollY;

    public WatchScrollView(Context c) {
        super(c);
        scroller = new OverScroller(c);
        touchSlop = ViewConfiguration.get(c).getScaledTouchSlop();
        maxOverScroll = dp(56);
        setClipChildren(true);
    }

    private int dp(float v) {
        return (int) (v * getResources().getDisplayMetrics().density);
    }

    /** 只有 1 个子视图，占满宽度、高度自适应 */
    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        super.onMeasure(widthSpec, heightSpec);
        if (getChildCount() > 0) {
            View child = getChildAt(0);
            int w = MeasureSpec.makeMeasureSpec(
                    getMeasuredWidth() - getPaddingLeft() - getPaddingRight(),
                    MeasureSpec.EXACTLY);
            int h = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED);
            child.measure(w, h);
            int total = child.getMeasuredHeight() + getPaddingTop() + getPaddingBottom();
            setMeasuredDimension(getMeasuredWidth(),
                    MeasureSpec.getMode(heightSpec) == MeasureSpec.EXACTLY
                            ? getMeasuredHeight() : total);
        }
    }

    @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
        if (getChildCount() > 0) {
            View child = getChildAt(0);
            int top = getPaddingTop() - scrollY;
            child.layout(getPaddingLeft(), top,
                    getPaddingLeft() + child.getMeasuredWidth(),
                    top + child.getMeasuredHeight());
        }
    }

    /** 内容高度 - 可视高度；布局未完成时返回 0，调用方必须判空 */
    private int maxScrollY() {
        if (getChildCount() == 0) return 0;
        int content = getChildAt(0).getMeasuredHeight() + getPaddingTop() + getPaddingBottom();
        int view = getHeight();
        if (view <= 0) return 0;
        return Math.max(0, content - view);
    }

    /** 真正的滚动：只改子视图位置，不依赖父类 */
    private void scrollToY(int y) {
        int max = maxScrollY();
        // 允许过界做橡皮筋，但限制在 maxOverScroll 内
        int lower = -maxOverScroll;
        int upper = max + maxOverScroll;
        if (y < lower) y = lower;
        if (y > upper) y = upper;
        if (y == scrollY) return;
        scrollY = y;
        requestLayout();
        invalidate();
    }

    /**
     * 只有确认是拖动才拦截，否则把事件放行给子视图（保证条目点击/长按可用）。
     */
    @Override public boolean onInterceptTouchEvent(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downY = e.getY();
                startScroll = scrollY;
                dragging = false;
                settling = false;
                scroller.forceFinished(true);
                // 记录按下点，但先不拦截
                if (velocity == null) velocity = VelocityTracker.obtain();
                velocity.clear();
                velocity.addMovement(e);
                return false;
            case MotionEvent.ACTION_MOVE: {
                if (velocity != null) velocity.addMovement(e);
                float dy = downY - e.getY();
                if (Math.abs(dy) > touchSlop) {
                    dragging = true;
                    return true;   // 确认拖动 → 拦截，交给 onTouchEvent
                }
                return false;
            }
        }
        return false;
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        if (velocity == null) velocity = VelocityTracker.obtain();
        velocity.addMovement(e);

        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                // 正常不会走到这里（intercept 返回 false），保底处理
                downY = e.getY();
                startScroll = scrollY;
                dragging = false;
                settling = false;
                scroller.forceFinished(true);
                if (velocity == null) velocity = VelocityTracker.obtain();
                velocity.clear();
                velocity.addMovement(e);
                return true;

            case MotionEvent.ACTION_MOVE: {
                float dy = downY - e.getY();
                if (!dragging && Math.abs(dy) > touchSlop) dragging = true;
                if (!dragging) return true;
                // 连续跟随：以按下时的位置为基准，避免累积误差
                scrollToY((int) (startScroll + dy));
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                return true;
            }

            case MotionEvent.ACTION_UP: {
                if (!dragging) {
                    recycleVelocity();
                    // 没拖动 → 交给子视图处理点击
                    return false;
                }
                dragging = false;

                velocity.computeCurrentVelocity(1000, FLING_MAX);
                float vy = velocity.getYVelocity();
                recycleVelocity();

                int max = maxScrollY();
                if (max <= 0) { settleBack(); return true; }
                if (scrollY < 0 || scrollY > max) { settleBack(); return true; }

                int v = (int) -vy;
                if (Math.abs(v) < FLING_MIN) { settleBack(); return true; }

                scroller.forceFinished(true);
                scroller.fling(0, scrollY, 0, v, 0, 0, 0, max, 0, maxOverScroll);
                settling = true;
                postInvalidateOnAnimation();
                return true;
            }

            case MotionEvent.ACTION_CANCEL:
                if (dragging) settleBack();
                dragging = false;
                recycleVelocity();
                return true;
        }
        return super.onTouchEvent(e);
    }

    @Override public void computeScroll() {
        if (scroller.computeScrollOffset()) {
            scrollToY(scroller.getCurrY());
            postInvalidateOnAnimation();
            return;
        }
        if (settling) {
            settling = false;
            int target = clampTarget(scrollY);
            if (target != scrollY) scrollToY(target);
        }
    }

    private void settleBack() {
        int target = clampTarget(scrollY);
        if (target == scrollY) return;
        settling = true;
        scroller.forceFinished(true);
        scroller.startScroll(0, scrollY, 0, target - scrollY, 200);
        postInvalidateOnAnimation();
    }

    private int clampTarget(int y) {
        int max = maxScrollY();
        if (y < 0) return 0;
        if (y > max) return max;
        return y;
    }

    private void recycleVelocity() {
        if (velocity != null) {
            velocity.recycle();
            velocity = null;
        }
    }

    // ---------------------------------------------------------------- 对外接口

    /** 滚到指定位置（立即），布局未完成时忽略 */
    public void scrollToPosition(int y) {
        int max = maxScrollY();
        if (max <= 0) return;
        scrollToY(Math.max(0, Math.min(y, max)));
    }

    /** 平滑滚到指定位置；布局未完成时会自动延后一帧重试 */
    public void smoothScrollToPosition(final int y) {
        if (maxScrollY() <= 0) {
            post(new Runnable() {
                @Override public void run() { smoothScrollToPosition(y); }
            });
            return;
        }
        int target = clampTarget(y);
        scroller.forceFinished(true);
        scroller.startScroll(0, scrollY, 0, target - scrollY, 260);
        settling = true;
        postInvalidateOnAnimation();
    }

    public int currentScrollY() { return scrollY; }

    /** 内容是否已经完成测量（可以安全定位） */
    public boolean isReady() { return maxScrollY() > 0; }
}
