package io.github.bilimusic.ui;

import android.app.AlertDialog;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import io.github.bilimusic.api.LyricApi;
import io.github.bilimusic.player.LyricLine;
import io.github.bilimusic.player.PlaybackService;
import io.github.bilimusic.player.Track;

import java.util.ArrayList;
import java.util.List;

/**
 * 网易云歌词搜索页 —— 用户要求的「特定的 UI 支持」：
 * 播放页长按歌词区进入，输入歌名 → 搜网易云 → 选中即替换当前歌词源。
 */
public class LyricSearchActivity extends BaseActivity {

    private LinearLayout list;
    private final Handler ui = new Handler(Looper.getMainLooper());

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        ScrollView sc = new ScrollView(this);
        sc.setBackgroundColor(Color.BLACK);
        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(dp(12), dp(14), dp(12), dp(12));
        sc.addView(list, new LinearLayout.LayoutParams(-1, -2));
        setContentView(sc);
        show();
    }

    private int dp(float v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                getResources().getDisplayMetrics());
    }

    private void show() {
        list.removeAllViews();
        TextView t = new TextView(this);
        t.setText("网易云歌词");
        t.setTextColor(Color.WHITE);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setGravity(Gravity.CENTER);
        list.addView(t, new LinearLayout.LayoutParams(-1, -2));

        Track cur = PlaybackService.get().current();
        TextView curTv = new TextView(this);
        curTv.setText(cur == null ? "当前无播放" : ("当前：" + cur.title));
        curTv.setTextColor(0x99FFFFFF);
        curTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 8);
        curTv.setGravity(Gravity.CENTER);
        curTv.setMaxLines(2);
        curTv.setPadding(0, dp(4), 0, dp(10));
        list.addView(curTv, new LinearLayout.LayoutParams(-1, -2));

        TextView btn = new TextView(this);
        btn.setText("搜索歌名");
        btn.setTextColor(Color.WHITE);
        btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        btn.setGravity(Gravity.CENTER);
        btn.setBackgroundColor(0xFFFB7299);
        btn.setPadding(dp(10), dp(10), dp(10), dp(10));
        btn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { ask(); }
        });
        list.addView(btn, new LinearLayout.LayoutParams(-1, -2));

        // 用当前曲目名直接搜
        if (cur != null) {
            TextView auto = new TextView(this);
            auto.setText("用当前歌名直接搜");
            auto.setTextColor(0xFFFB7299);
            auto.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9);
            auto.setGravity(Gravity.CENTER);
            auto.setPadding(0, dp(10), 0, 0);
            auto.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { fetch(sanitize(PlaybackService.get().current())); }
            });
            list.addView(auto, new LinearLayout.LayoutParams(-1, -2));
        }
    }

    /** B站标题常带【】MV 4K 等噪声，粗洗一下再搜 */
    private String sanitize(Track t) {
        if (t == null) return "";
        String s = t.title;
        s = s.replaceAll("【[^】]*】", " ");
        s = s.replaceAll("\\[[^\\]]*\\]", " ");
        s = s.replaceAll("(?i)(4k|8k|1080p|2160p|修复|高清|无损|完整版|官方|MV|现场|纯享)", " ");
        s = s.replaceAll("\\s+", " ").trim();
        return s.length() > 0 ? s : t.title;
    }

    private void ask() {
        final EditText et = new EditText(this);
        et.setInputType(InputType.TYPE_CLASS_TEXT);
        et.setHint("歌名");
        et.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        Track cur = PlaybackService.get().current();
        if (cur != null) et.setText(sanitize(cur));
        new AlertDialog.Builder(this)
                .setTitle("搜索网易云歌词")
                .setView(et)
                .setPositiveButton("搜索", new android.content.DialogInterface.OnClickListener() {
                    @Override public void onClick(android.content.DialogInterface d, int w) {
                        String k = et.getText().toString().trim();
                        if (k.length() > 0) fetch(k);
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void fetch(final String kw) {
        list.removeAllViews();
        TextView t = new TextView(this);
        t.setText("搜索: " + kw);
        t.setTextColor(Color.WHITE);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        t.setGravity(Gravity.CENTER);
        list.addView(t, new LinearLayout.LayoutParams(-1, -2));
        TextView loading = new TextView(this);
        loading.setText("查询中…");
        loading.setTextColor(0x80FFFFFF);
        loading.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9);
        loading.setGravity(Gravity.CENTER);
        loading.setPadding(0, dp(10), 0, 0);
        list.addView(loading, new LinearLayout.LayoutParams(-1, -2));

        new Thread(new Runnable() {
            @Override public void run() {
                List<LyricApi.Line> raw = LyricApi.fetch(kw);
                final List<LyricLine> lines = new ArrayList<LyricLine>();
                for (LyricApi.Line l : raw) lines.add(new LyricLine(l.timeMs, l.text));
                ui.post(new Runnable() {
                    @Override public void run() { render(lines); }
                });
            }
        }).start();
    }

    private void render(final List<LyricLine> lines) {
        list.removeAllViews();
        if (lines.isEmpty()) {
            TextView e = new TextView(this);
            e.setText("没找到歌词\n换个歌名再试");
            e.setTextColor(0x99FFFFFF);
            e.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
            e.setGravity(Gravity.CENTER);
            e.setPadding(0, dp(20), 0, dp(14));
            list.addView(e, new LinearLayout.LayoutParams(-1, -2));
            TextView back = new TextView(this);
            back.setText("重新搜索");
            back.setTextColor(0xFFFB7299);
            back.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
            back.setGravity(Gravity.CENTER);
            back.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { show(); }
            });
            list.addView(back, new LinearLayout.LayoutParams(-1, -2));
            return;
        }

        TextView t = new TextView(this);
        t.setText("找到 " + lines.size() + " 行 · 点此应用");
        t.setTextColor(Color.WHITE);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        t.setGravity(Gravity.CENTER);
        t.setBackgroundColor(0xFF00C853);
        t.setPadding(dp(8), dp(9), dp(8), dp(9));
        t.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                Track cur = PlaybackService.get().current();
                PlayerActivity.pendingNeteaseLyric = lines;
                PlayerActivity.pendingNeteaseBvid = cur == null ? null : cur.bvid;
                PlaybackService.get().setLyrics(lines);
                finish();
            }
        });
        list.addView(t, new LinearLayout.LayoutParams(-1, -2));

        // 预览前若干行
        int n = Math.min(lines.size(), 14);
        for (int i = 0; i < n; i++) {
            TextView lv = new TextView(this);
            lv.setText(lines.get(i).text);
            lv.setTextColor(0xAAFFFFFF);
            lv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 8);
            lv.setGravity(Gravity.CENTER);
            lv.setPadding(0, dp(3), 0, dp(3));
            list.addView(lv, new LinearLayout.LayoutParams(-1, -2));
        }
    }
}
