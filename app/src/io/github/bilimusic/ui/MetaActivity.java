package io.github.bilimusic.ui;

import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.Intent;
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
import android.widget.Toast;

import io.github.bilimusic.api.BiliApi;
import io.github.bilimusic.cache.AiMeta;
import io.github.bilimusic.cache.CacheStore;
import io.github.bilimusic.cache.MetaEngine;
import io.github.bilimusic.player.PlaybackService;
import io.github.bilimusic.player.Track;
import io.github.bilimusic.util.Net;
import io.github.bilimusic.util.Prefs;

import java.util.ArrayList;
import java.util.List;

/**
 * AI 元数据识别 + 批量站外歌词搜索界面。
 *
 * 功能：
 *   - 配置 AI 模型（endpoint / key / model）
 *   - 对当前队列或某个收藏夹批量识别「歌名 + 歌手」
 *   - 置信度 < 0.80 不采纳（不改元数据）
 *   - 批量搜站外歌词：用「歌名 歌手」搜，搜不到回退 B站字幕
 *   - 结果全部持久化（按 bvid），重新导入歌单自动命中
 */
public class MetaActivity extends BaseActivity implements MetaEngine.Progress {

    private LinearLayout list;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private MetaEngine engine;
    private CacheStore store;
    private AiMeta aiMeta;
    private TextView progTv, detailTv, statTv;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        BiliApi.cookie = Prefs.getCookie(this);
        engine = MetaEngine.get(this);
        store = CacheStore.get(this);
        aiMeta = engine.aiMeta();
        engine.setListener(this);

        ScrollView sc = new ScrollView(this);
        sc.setBackgroundColor(Color.BLACK);
        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(dp(12), dp(14), dp(12), dp(12));
        sc.addView(list, new LinearLayout.LayoutParams(-1, -2));
        setContentView(sc);

        build();
    }

    @Override protected void onDestroy() {
        engine.setListener(null);
        ui.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    private int dp(float v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                getResources().getDisplayMetrics());
    }

    private void build() {
        list.removeAllViews();

        TextView t = new TextView(this);
        t.setText("AI 元数据识别");
        t.setTextColor(Color.WHITE);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setGravity(Gravity.CENTER);
        list.addView(t, new LinearLayout.LayoutParams(-1, -2));

        statTv = new TextView(this);
        statTv.setTextColor(0x99FFFFFF);
        statTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 8);
        statTv.setGravity(Gravity.CENTER);
        statTv.setPadding(0, dp(4), 0, dp(8));
        list.addView(statTv, new LinearLayout.LayoutParams(-1, -2));
        refreshStat();

        // ---- 模型配置 ----
        String url = Prefs.get(this, "ai_url", "");
        String model = Prefs.get(this, "ai_model", "");
        String key = Prefs.get(this, "ai_key", "");
        boolean configured = url.length() > 0 && key.length() > 0;

        // 扫码配置（主入口）+ 手动配置（备用）
        addRow("扫码配置", configured
                        ? ("已配置 · " + (model.length() > 0 ? model : "默认")
                           + " · 思考" + Prefs.get(this, "ai_reasoning", "medium")
                           + "\n" + shorten(url, 26))
                        : "点此扫码，手机填 API 配置",
                configured ? 0xFF00C853 : 0xFFFB7299,
                new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        startActivity(new Intent(MetaActivity.this, ConfigQrActivity.class));
                    }
                });

        addRow("手动配置", "在本机直接输入（无 WiFi 时用）", 0x66FFFFFF,
                new View.OnClickListener() {
                    @Override public void onClick(View v) { configDialog(); }
                });

        addRow("置信度阈值", String.format("%.2f（低于此值不改元数据）", AiMeta.CONF_THRESHOLD),
                0x99FFFFFF, null);

        // 调用日志
        int logCount = new io.github.bilimusic.cache.AiLog(this).count();
        addRow("AI 调用日志", logCount > 0 ? (logCount + " 条记录 · 查看输入输出")
                        : "暂无记录",
                0xFFFB7299,
                new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        startActivity(new Intent(MetaActivity.this, AiLogActivity.class));
                    }
                });

        // ---- 进度区 ----
        LinearLayout progBox = new LinearLayout(this);
        progBox.setOrientation(LinearLayout.VERTICAL);
        progBox.setBackgroundColor(0xFF141414);
        progBox.setPadding(dp(10), dp(9), dp(10), dp(9));
        progTv = new TextView(this);
        progTv.setTextColor(Color.WHITE);
        progTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        progBox.addView(progTv, new LinearLayout.LayoutParams(-1, -2));
        detailTv = new TextView(this);
        detailTv.setTextColor(0x99FFFFFF);
        detailTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 8);
        progBox.addView(detailTv, new LinearLayout.LayoutParams(-1, -2));
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(-1, -2);
        plp.bottomMargin = dp(9);
        list.addView(progBox, plp);
        renderProgress();

        // ---- 停止 ----
        if (engine.isRunning()) {
            addRow("停止", "中断当前任务", 0xFFB00020, new View.OnClickListener() {
                @Override public void onClick(View v) {
                    engine.stop();
                    Toast.makeText(MetaActivity.this, "已停止", Toast.LENGTH_SHORT).show();
                    build();
                }
            });
        }

        // ---- 操作 ----
        TextView h = new TextView(this);
        h.setText("选择数据源");
        h.setTextColor(0x99FFFFFF);
        h.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9);
        h.setPadding(0, dp(6), 0, dp(6));
        list.addView(h, new LinearLayout.LayoutParams(-1, -2));

        addRow("当前队列", "对正在播放的队列批量处理", 0xFFFB7299,
                new View.OnClickListener() {
                    @Override public void onClick(View v) { pickAction(queueTracks()); }
                });

        List<BiliApi.FavFolder> folders = store.loadFolders();
        if (folders != null) {
            for (final BiliApi.FavFolder f : folders) {
                List<BiliApi.VideoItem> items = store.loadFavItems(f.id);
                int n = items == null ? 0 : items.size();
                int recognized = 0;
                if (items != null) {
                    for (BiliApi.VideoItem v : items) if (aiMeta.has(v.bvid)) recognized++;
                }
                addRow(f.name,
                        n + " 首 · 已识别 " + recognized + "/" + n,
                        0x99FFFFFF,
                        new View.OnClickListener() {
                            @Override public void onClick(View v) { pickAction(folderTracks(f.id)); }
                        });
            }
        }
    }

    private void refreshStat() {
        if (statTv == null) return;
        // 统计已识别数量（扫 meta 目录）
        statTv.setText("结果按 bvid 持久化，重新导入歌单自动命中");
    }

    private String shorten(String s, int n) {
        if (s == null) return "";
        return s.length() > n ? s.substring(0, n) + "…" : s;
    }

    private void addRow(String title, String sub, int subColor, View.OnClickListener l) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackgroundColor(0xFF141414);
        box.setPadding(dp(12), dp(9), dp(12), dp(9));
        if (l != null) box.setOnClickListener(l);

        TextView t = new TextView(this);
        t.setText(title);
        t.setTextColor(Color.WHITE);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setMaxLines(1);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        box.addView(t, new LinearLayout.LayoutParams(-1, -2));

        TextView s = new TextView(this);
        s.setText(sub);
        s.setTextColor(subColor);
        s.setTextSize(TypedValue.COMPLEX_UNIT_SP, 8);
        box.addView(s, new LinearLayout.LayoutParams(-1, -2));

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.bottomMargin = dp(7);
        list.addView(box, lp);
    }

    // ---------------------------------------------------------------- 配置

    private void configDialog() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(16), dp(8), dp(16), dp(8));

        final EditText etUrl = new EditText(this);
        etUrl.setHint("API 地址，如 https://api.openai.com");
        etUrl.setText(Prefs.get(this, "ai_url", ""));
        etUrl.setInputType(InputType.TYPE_TEXT_VARIATION_URI);
        etUrl.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        box.addView(etUrl);

        final EditText etKey = new EditText(this);
        etKey.setHint("API Key");
        etKey.setText(Prefs.get(this, "ai_key", ""));
        etKey.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        etKey.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        box.addView(etKey);

        final EditText etModel = new EditText(this);
        etModel.setHint("模型，如 gpt-4o-mini");
        etModel.setText(Prefs.get(this, "ai_model", ""));
        etModel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        box.addView(etModel);

        new AlertDialog.Builder(this)
                .setTitle("AI 模型配置")
                .setView(box)
                .setPositiveButton("保存", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        Prefs.put(MetaActivity.this, "ai_url", etUrl.getText().toString().trim());
                        Prefs.put(MetaActivity.this, "ai_key", etKey.getText().toString().trim());
                        Prefs.put(MetaActivity.this, "ai_model", etModel.getText().toString().trim());
                        Toast.makeText(MetaActivity.this, "已保存", Toast.LENGTH_SHORT).show();
                        build();
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    // ---------------------------------------------------------------- 动作

    private void pickAction(final List<Track> tracks) {
        if (tracks.isEmpty()) {
            Toast.makeText(this, "没有曲目", Toast.LENGTH_SHORT).show();
            return;
        }
        if (!Net.online(this)) {
            Toast.makeText(this, "需要联网", Toast.LENGTH_SHORT).show();
            return;
        }
        String[] opts = {"AI 识别元数据（" + tracks.size() + " 首）",
                         "批量搜站外歌词（" + tracks.size() + " 首）"};
        new AlertDialog.Builder(this)
                .setTitle("选择操作")
                .setItems(opts, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        if (w == 0) {
                            if (Prefs.get(MetaActivity.this, "ai_key", "").length() == 0) {
                                Toast.makeText(MetaActivity.this, "请先配置 AI 模型", Toast.LENGTH_SHORT).show();
                                configDialog();
                                return;
                            }
                            engine.recognizeAll(MetaActivity.this, tracks);
                        } else {
                            engine.fetchLyricsAll(tracks);
                        }
                        ui.postDelayed(new Runnable() {
                            @Override public void run() { build(); }
                        }, 400);
                    }
                })
                .show();
    }

    private List<Track> queueTracks() {
        List<Track> out = new ArrayList<Track>();
        List<Track> q = PlaybackService.get().queue();
        if (q != null) out.addAll(q);
        return out;
    }

    private List<Track> folderTracks(long mediaId) {
        List<Track> out = new ArrayList<Track>();
        List<BiliApi.VideoItem> items = store.loadFavItems(mediaId);
        if (items != null) {
            for (BiliApi.VideoItem v : items) {
                out.add(Track.of(MetaActivity.this, v.bvid, v.title, v.author, v.cover, v.duration));
            }
        }
        return out;
    }

    // ---------------------------------------------------------------- 回调

    @Override public void onProgress(final int d, final int t, final String cur, final String detail) {
        ui.post(new Runnable() {
            @Override public void run() {
                if (progTv != null) {
                    progTv.setText("进度 " + d + " / " + t
                            + (t > 0 ? "  (" + (d * 100 / t) + "%)" : ""));
                }
                if (detailTv != null) {
                    String c = cur == null ? "" : cur;
                    if (c.length() > 16) c = c.substring(0, 16) + "…";
                    detailTv.setText(c + "\n" + (detail == null ? "" : detail));
                }
            }
        });
    }

    @Override public void onFinished(final int ok, final int skipped, final int failed) {
        ui.post(new Runnable() {
            @Override public void run() {
                Toast.makeText(MetaActivity.this,
                        "完成：采纳 " + ok + "，跳过 " + skipped + "，失败 " + failed,
                        Toast.LENGTH_LONG).show();
                build();
            }
        });
    }

    private void renderProgress() {
        if (progTv == null) return;
        int d = engine.done(), t = engine.total();
        if (t > 0) {
            progTv.setText("进度 " + d + " / " + t + "  (" + (d * 100 / t) + "%)");
        } else {
            progTv.setText(engine.isRunning() ? "准备中…" : "未开始");
        }
        if (detailTv != null && !engine.isRunning()) {
            detailTv.setText("选下面数据源开始");
        }
    }
}
