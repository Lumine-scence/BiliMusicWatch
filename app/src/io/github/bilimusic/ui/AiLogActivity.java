package io.github.bilimusic.ui;

import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import io.github.bilimusic.cache.AiLog;

import java.util.List;

/**
 * AI 调用日志：查看每次调用的模型、输入、输出、耗时、错误。
 */
public class AiLogActivity extends BaseActivity {

    private LinearLayout list;
    private AiLog aiLog;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        aiLog = new AiLog(this);

        ScrollView sc = new ScrollView(this);
        sc.setBackgroundColor(Color.BLACK);
        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(dp(12), dp(14), dp(12), dp(12));
        sc.addView(list, new LinearLayout.LayoutParams(-1, -2));
        setContentView(sc);

        build();
    }

    private int dp(float v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                getResources().getDisplayMetrics());
    }

    private void build() {
        list.removeAllViews();
        List<AiLog.Entry> entries = aiLog.loadAll();

        TextView t = new TextView(this);
        t.setText("AI 调用日志");
        t.setTextColor(Color.WHITE);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setGravity(Gravity.CENTER);
        list.addView(t, new LinearLayout.LayoutParams(-1, -2));

        TextView sub = new TextView(this);
        sub.setText("共 " + entries.size() + " 条 · 点条目展开详情");
        sub.setTextColor(0x88FFFFFF);
        sub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 8);
        sub.setGravity(Gravity.CENTER);
        sub.setPadding(0, dp(3), 0, dp(10));
        list.addView(sub, new LinearLayout.LayoutParams(-1, -2));

        if (entries.isEmpty()) {
            TextView e = new TextView(this);
            e.setText("还没有调用记录\n去「AI 识别」跑一次就有了");
            e.setTextColor(0x66FFFFFF);
            e.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9);
            e.setGravity(Gravity.CENTER);
            e.setPadding(0, dp(20), 0, 0);
            list.addView(e, new LinearLayout.LayoutParams(-1, -2));
            return;
        }

        for (final AiLog.Entry en : entries) {
            LinearLayout box = new LinearLayout(this);
            box.setOrientation(LinearLayout.VERTICAL);
            box.setBackgroundColor(0xFF141414);
            box.setPadding(dp(10), dp(8), dp(10), dp(8));

            // 第一行：时间 + 状态
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);

            TextView time = new TextView(this);
            time.setText(en.timeText());
            time.setTextColor(0x99FFFFFF);
            time.setTextSize(TypedValue.COMPLEX_UNIT_SP, 8);
            row.addView(time, new LinearLayout.LayoutParams(0, -2, 1f));

            TextView badge = new TextView(this);
            badge.setText(en.ok ? "成功" : "失败");
            badge.setTextColor(en.ok ? 0xFF00C853 : 0xFFE53935);
            badge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 8);
            row.addView(badge, new LinearLayout.LayoutParams(-2, -2));
            box.addView(row, new LinearLayout.LayoutParams(-1, -2));

            // 第二行：模型 + 模式
            TextView model = new TextView(this);
            model.setText(en.model + " · " + en.summary());
            model.setTextColor(0xCCFFFFFF);
            model.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9);
            model.setMaxLines(1);
            model.setEllipsize(android.text.TextUtils.TruncateAt.END);
            box.addView(model, new LinearLayout.LayoutParams(-1, -2));

            // 折叠详情容器
            final LinearLayout detail = new LinearLayout(this);
            detail.setOrientation(LinearLayout.VERTICAL);
            detail.setVisibility(View.GONE);

            addDetail(detail, "端点", en.endpoint);
            addDetail(detail, "模式", "batch".equals(en.mode)
                    ? ("批量 " + en.itemCount + " 首（单次请求）") : "单曲");
            addDetail(detail, "耗时", en.elapsedMs + " ms");
            if (!en.ok && en.error != null && en.error.length() > 0) {
                addDetail(detail, "错误", en.error);
            }
            addDetail(detail, "输入", en.requestBody);
            addDetail(detail, "输出", en.responseBody);

            box.addView(detail, new LinearLayout.LayoutParams(-1, -2));

            box.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    detail.setVisibility(detail.getVisibility() == View.VISIBLE
                            ? View.GONE : View.VISIBLE);
                }
            });

            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.bottomMargin = dp(6);
            list.addView(box, lp);
        }
    }

    private void addDetail(LinearLayout parent, String label, String value) {
        if (value == null || value.length() == 0) return;

        TextView l = new TextView(this);
        l.setText(label);
        l.setTextColor(0xFFFB7299);
        l.setTextSize(TypedValue.COMPLEX_UNIT_SP, 7);
        l.setPadding(0, dp(6), 0, dp(2));
        parent.addView(l, new LinearLayout.LayoutParams(-1, -2));

        TextView v = new TextView(this);
        v.setText(value);
        v.setTextColor(0xAAFFFFFF);
        v.setTextSize(TypedValue.COMPLEX_UNIT_SP, 7);
        v.setTextIsSelectable(true);
        v.setPadding(dp(4), dp(4), dp(4), dp(4));
        v.setBackgroundColor(0xFF0A0A0A);
        parent.addView(v, new LinearLayout.LayoutParams(-1, -2));
    }
}
