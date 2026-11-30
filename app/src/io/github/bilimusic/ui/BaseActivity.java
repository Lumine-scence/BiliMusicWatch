package io.github.bilimusic.ui;

import android.app.Activity;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.MotionEvent;

/**
 * 所有页面的基类：统一实现「左侧屏幕边缘右划退出」。
 *
 * 手表没有系统返回手势，很多页面也放不下返回按钮，
 * 所以全App统一：从屏幕最左边缘（约 28dp 内）向右滑 → 返回上一页。
 *
 * 实现要点：
 *   - 只在 ACTION_DOWN 落在左边缘时接管，不影响页面内部正常点击/滚动
 *   - 位移阈值 40dp，时长 < 800ms，避免误触
 *   - 子类如需自定义返回行为，覆盖 onEdgeBack() 即可
 */
public class BaseActivity extends Activity {

    /** 触发手势的边缘宽度（dp） */
    private static final float EDGE_WIDTH_DP = 28f;
    /** 需要的最小水平位移（dp） */
    private static final float MIN_DX_DP = 40f;
    /** 手势最长时长（ms） */
    private static final long MAX_DURATION_MS = 800;

    private float downX, downY;
    private long downTime;
    private boolean edgeTracking = false;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
    }

    private int dp(float v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                getResources().getDisplayMetrics());
    }

    @Override public boolean dispatchTouchEvent(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                // 只有从最左边缘按下才开始跟踪，否则完全不干预
                edgeTracking = e.getX() <= dp(EDGE_WIDTH_DP);
                if (edgeTracking) {
                    downX = e.getX();
                    downY = e.getY();
                    downTime = System.currentTimeMillis();
                }
                break;

            case MotionEvent.ACTION_UP:
                if (edgeTracking) {
                    edgeTracking = false;
                    float dx = e.getX() - downX;
                    float dy = e.getY() - downY;
                    long dt = System.currentTimeMillis() - downTime;
                    boolean ok = dt < MAX_DURATION_MS
                            && dx >= dp(MIN_DX_DP)
                            && dx > Math.abs(dy);        // 主要是水平方向
                    if (ok) {
                        onEdgeBack();
                        return true;
                    }
                }
                break;

            case MotionEvent.ACTION_CANCEL:
                edgeTracking = false;
                break;
        }
        return super.dispatchTouchEvent(e);
    }

    /** 边缘右划触发：默认返回上一页；子类可覆盖 */
    protected void onEdgeBack() {
        onBackPressed();
    }
}
