package io.github.bilimusic.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.drawable.GradientDrawable;
import android.view.MotionEvent;
import android.view.View;

/**
 * 代码绘制的图标按钮（免 drawable 资源、免 vector 兼容问题）。
 * type: 0=播放 1=暂停 2=上一首 3=下一首 4=返回 5=搜索 6=歌词 7=列表
 */
public class IconButton extends View {

    public static final int PLAY = 0, PAUSE = 1, PREV = 2, NEXT = 3,
            BACK = 4, SEARCH = 5, LYRIC = 6, LIST = 7, HOME = 8,
            ORDER_SEQ = 9, ORDER_RANDOM = 10, ORDER_SINGLE = 11;

    private int type = PLAY;
    private int tint = Color.WHITE;
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private boolean pressed = false;
    private boolean inside = false;
    private float downX, downY;

    public IconButton(Context c) { super(c); init(); }

    private void init() {
        fill.setStyle(Paint.Style.FILL);
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeCap(Paint.Cap.ROUND);
        stroke.setStrokeJoin(Paint.Join.ROUND);
        setClickable(true);
        // 角落按钮在手表上要有可见的圆形底，手指才知道点哪。
        setBackground(makeBg(false));
    }

    private GradientDrawable makeBg(boolean down) {
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.OVAL);
        d.setColor(down ? 0x66FFFFFF : 0x33FFFFFF);
        return d;
    }

    private boolean inBounds(float x, float y) {
        // 热区比控件本身再大一圈，方便手指点按
        int slop = (int) (getResources().getDisplayMetrics().density * 10);
        return x >= -slop && y >= -slop
                && x <= getWidth() + slop && y <= getHeight() + slop;
    }

    public void setType(int t) { type = t; invalidate(); }
    public int getType() { return type; }
    public void setTint(int c) { tint = c; invalidate(); }

    @Override public boolean onTouchEvent(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                pressed = true; inside = true;
                downX = e.getX(); downY = e.getY();
                break;
            case MotionEvent.ACTION_MOVE:
                inside = inBounds(e.getX(), e.getY());
                break;
            case MotionEvent.ACTION_UP:
                // 滑出按钮后松手不算点击，避免误触
                if (pressed && inside) performClick();
                pressed = false; inside = false;
                break;
            case MotionEvent.ACTION_CANCEL:
                pressed = false; inside = false;
                break;
            default:
                return super.onTouchEvent(e);
        }
        setBackground(makeBg(pressed && inside));
        invalidate();
        return true;
    }

    @Override public boolean performClick() {
        super.performClick();
        return true;
    }

    @Override protected void onDraw(Canvas canvas) {
        float w = getWidth(), h = getHeight();
        float cx = w / 2f, cy = h / 2f;
        float r = Math.min(w, h) / 2f;
        int alpha = pressed ? 140 : 255;
        fill.setColor((tint & 0x00FFFFFF) | (alpha << 24));
        stroke.setColor((tint & 0x00FFFFFF) | (alpha << 24));
        stroke.setStrokeWidth(r * 0.22f);

        path.reset();
        switch (type) {
            case PLAY: {
                path.moveTo(cx - r * 0.42f, cy - r * 0.62f);
                path.lineTo(cx + r * 0.66f, cy);
                path.lineTo(cx - r * 0.42f, cy + r * 0.62f);
                path.close();
                canvas.drawPath(path, fill);
                break;
            }
            case PAUSE: {
                float bw = r * 0.24f, gap = r * 0.20f, hh = r * 0.62f;
                RectF a = new RectF(cx - gap - bw, cy - hh, cx - gap, cy + hh);
                RectF b = new RectF(cx + gap, cy - hh, cx + gap + bw, cy + hh);
                canvas.drawRoundRect(a, bw * 0.4f, bw * 0.4f, fill);
                canvas.drawRoundRect(b, bw * 0.4f, bw * 0.4f, fill);
                break;
            }
            case PREV:
            case NEXT: {
                // 标准图标：上一首 = |◀（竖条在左，三角朝左）
                //          下一首 = ▶|（三角朝右，竖条在右）
                boolean prev = type == PREV;
                float dir = prev ? -1f : 1f;
                // 三角底边（竖边）在远离指向的一侧，顶点在指向的一侧
                float baseX = cx - dir * r * 0.42f;
                float apexX = cx + dir * r * 0.30f;
                path.moveTo(baseX, cy - r * 0.55f);
                path.lineTo(apexX, cy);
                path.lineTo(baseX, cy + r * 0.55f);
                path.close();
                canvas.drawPath(path, fill);
                // 竖条在顶点同侧的最外侧
                float bx = cx + dir * r * 0.55f;
                canvas.drawRoundRect(new RectF(bx - r * 0.09f, cy - r * 0.55f,
                        bx + r * 0.09f, cy + r * 0.55f), r * 0.06f, r * 0.06f, fill);
                break;
            }
            case ORDER_SEQ: {
                // 顺序播放：三条横线 + 向下箭头（列表顺序往下走）
                stroke.setStrokeWidth(r * 0.16f);
                for (int i = -1; i <= 1; i++) {
                    float y = cy - r * 0.42f + i * r * 0.36f;
                    canvas.drawLine(cx - r * 0.62f, y, cx + r * 0.20f, y, stroke);
                }
                // 向下小箭头
                float ax = cx + r * 0.48f, ay = cy + r * 0.10f;
                path.reset();
                path.moveTo(ax - r * 0.20f, ay - r * 0.20f);
                path.lineTo(ax, ay + r * 0.12f);
                path.lineTo(ax + r * 0.20f, ay - r * 0.20f);
                canvas.drawPath(path, stroke);
                break;
            }
            case ORDER_RANDOM: {
                // 随机播放：两条交叉箭头
                stroke.setStrokeWidth(r * 0.16f);
                path.reset();
                // 上弧
                path.moveTo(cx - r * 0.60f, cy - r * 0.38f);
                path.lineTo(cx + r * 0.30f, cy - r * 0.38f);
                path.lineTo(cx + r * 0.60f, cy - r * 0.08f);
                canvas.drawPath(path, stroke);
                // 下弧
                path.reset();
                path.moveTo(cx - r * 0.60f, cy + r * 0.38f);
                path.lineTo(cx + r * 0.30f, cy + r * 0.38f);
                path.lineTo(cx + r * 0.60f, cy + r * 0.08f);
                canvas.drawPath(path, stroke);
                // 右侧箭头
                path.reset();
                path.moveTo(cx + r * 0.34f, cy - r * 0.30f);
                path.lineTo(cx + r * 0.66f, cy + r * 0.02f);
                path.lineTo(cx + r * 0.34f, cy + r * 0.30f);
                canvas.drawPath(path, stroke);
                break;
            }
            case ORDER_SINGLE: {
                // 单曲循环：一个圈 + 数字 1
                stroke.setStrokeWidth(r * 0.16f);
                canvas.drawCircle(cx, cy, r * 0.58f, stroke);
                // 数字 1
                stroke.setStrokeWidth(r * 0.18f);
                canvas.drawLine(cx, cy - r * 0.30f, cx, cy + r * 0.30f, stroke);
                canvas.drawLine(cx - r * 0.16f, cy - r * 0.14f, cx, cy - r * 0.30f, stroke);
                break;
            }
            case BACK: {
                path.moveTo(cx + r * 0.25f, cy - r * 0.55f);
                path.lineTo(cx - r * 0.35f, cy);
                path.lineTo(cx + r * 0.25f, cy + r * 0.55f);
                canvas.drawPath(path, stroke);
                break;
            }
            case SEARCH: {
                canvas.drawCircle(cx - r * 0.12f, cy - r * 0.12f, r * 0.42f, stroke);
                canvas.drawLine(cx + r * 0.20f, cy + r * 0.20f,
                        cx + r * 0.55f, cy + r * 0.55f, stroke);
                break;
            }
            case LYRIC: {
                for (int i = -1; i <= 1; i++) {
                    float y = cy + i * r * 0.42f;
                    float half = r * (i == 0 ? 0.62f : 0.48f);
                    canvas.drawLine(cx - half, y, cx + half, y, stroke);
                }
                break;
            }
            case HOME: {
                // 屋顶
                path.moveTo(cx - r * 0.62f, cy - r * 0.05f);
                path.lineTo(cx, cy - r * 0.62f);
                path.lineTo(cx + r * 0.62f, cy - r * 0.05f);
                canvas.drawPath(path, stroke);
                // 屋身
                canvas.drawRect(cx - r * 0.42f, cy - r * 0.02f,
                        cx + r * 0.42f, cy + r * 0.55f, stroke);
                break;
            }
            case LIST: {
                for (int i = -1; i <= 1; i++) {
                    float y = cy + i * r * 0.40f;
                    canvas.drawCircle(cx - r * 0.52f, y, r * 0.10f, fill);
                    canvas.drawLine(cx - r * 0.28f, y, cx + r * 0.55f, y, stroke);
                }
                break;
            }
        }
    }
}
