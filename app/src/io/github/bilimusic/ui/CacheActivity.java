package io.github.bilimusic.ui;

import android.app.AlertDialog;
import android.content.DialogInterface;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import io.github.bilimusic.api.BiliApi;
import io.github.bilimusic.cache.CacheEngine;
import io.github.bilimusic.cache.CacheStore;
import io.github.bilimusic.player.Track;
import io.github.bilimusic.util.Net;
import io.github.bilimusic.util.Prefs;

import java.util.ArrayList;
import java.util.List;

/**
 * 缓存管理界面。
 *
 * 功能（用户要求）：
 *   - 以收藏夹为单位批量缓存
 *   - 线程数可自定义（1~8）
 *   - 实时显示进度（x/y 首）与速度
 *   - 显示已缓存统计
 *   - 只增不删：本页不提供任何删除入口
 */
public class CacheActivity extends BaseActivity implements CacheEngine.Progress {

    private LinearLayout list;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private CacheStore store;
    private CacheEngine engine;
    private TextView statTv, progTv, speedTv, threadTv;
    private LinearLayout progressBox;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        BiliApi.cookie = Prefs.getCookie(this);
        store = CacheStore.get(this);
        engine = CacheEngine.get(this);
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
        t.setText("歌曲缓存");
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

        // ---- 线程数 ----
        LinearLayout thRow = new LinearLayout(this);
        thRow.setOrientation(LinearLayout.HORIZONTAL);
        thRow.setBackgroundColor(0xFF141414);
        thRow.setPadding(dp(10), dp(9), dp(10), dp(9));
        TextView thLabel = new TextView(this);
        thLabel.setText("线程数");
        thLabel.setTextColor(Color.WHITE);
        thLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        thRow.addView(thLabel, new LinearLayout.LayoutParams(0, -2, 1f));
        threadTv = new TextView(this);
        threadTv.setText(engine.threads() + " 线程 ▾");
        threadTv.setTextColor(0xFFFB7299);
        threadTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        thRow.addView(threadTv, new LinearLayout.LayoutParams(-2, -2));
        thRow.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { pickThreads(); }
        });
        LinearLayout.LayoutParams thlp = new LinearLayout.LayoutParams(-1, -2);
        thlp.bottomMargin = dp(7);
        list.addView(thRow, thlp);

        // ---- 进度区 ----
        progressBox = new LinearLayout(this);
        progressBox.setOrientation(LinearLayout.VERTICAL);
        progressBox.setBackgroundColor(0xFF141414);
        progressBox.setPadding(dp(10), dp(9), dp(10), dp(9));

        progTv = new TextView(this);
        progTv.setTextColor(Color.WHITE);
        progTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        progressBox.addView(progTv, new LinearLayout.LayoutParams(-1, -2));

        speedTv = new TextView(this);
        speedTv.setTextColor(0x99FFFFFF);
        speedTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 8);
        progressBox.addView(speedTv, new LinearLayout.LayoutParams(-1, -2));

        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(-1, -2);
        plp.bottomMargin = dp(9);
        list.addView(progressBox, plp);
        renderProgress();

        // ---- 停止按钮（运行中才显示）----
        if (engine.isRunning()) {
            TextView stop = new TextView(this);
            stop.setText("停止缓存");
            stop.setTextColor(Color.WHITE);
            stop.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
            stop.setGravity(Gravity.CENTER);
            stop.setBackgroundColor(0xFFB00020);
            stop.setPadding(dp(8), dp(9), dp(8), dp(9));
            stop.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    engine.stop();
                    Toast.makeText(CacheActivity.this, "已停止", Toast.LENGTH_SHORT).show();
                    build();
                }
            });
            LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(-1, -2);
            slp.bottomMargin = dp(9);
            list.addView(stop, slp);
        }

        // ---- 收藏夹列表 ----
        TextView h = new TextView(this);
        h.setText("按收藏夹缓存");
        h.setTextColor(0x99FFFFFF);
        h.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9);
        h.setPadding(0, dp(4), 0, dp(6));
        list.addView(h, new LinearLayout.LayoutParams(-1, -2));

        List<BiliApi.FavFolder> folders = store.loadFolders();
        if (folders == null || folders.isEmpty()) {
            TextView e = new TextView(this);
            e.setText(Net.online(this) ? "先在「歌单」里刷新一次收藏夹" : "离线且无收藏夹缓存");
            e.setTextColor(0x66FFFFFF);
            e.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9);
            e.setGravity(Gravity.CENTER);
            e.setPadding(0, dp(14), 0, 0);
            list.addView(e, new LinearLayout.LayoutParams(-1, -2));
            return;
        }

        for (final BiliApi.FavFolder f : folders) {
            LinearLayout box = new LinearLayout(this);
            box.setOrientation(LinearLayout.VERTICAL);
            box.setBackgroundColor(0xFF141414);
            box.setPadding(dp(12), dp(9), dp(12), dp(9));

            TextView n = new TextView(this);
            n.setText(f.name);
            n.setTextColor(Color.WHITE);
            n.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
            n.setMaxLines(1);
            n.setEllipsize(android.text.TextUtils.TruncateAt.END);
            box.addView(n, new LinearLayout.LayoutParams(-1, -2));

            // 该收藏夹已缓存多少
            List<BiliApi.VideoItem> items = store.loadFavItems(f.id);
            int cachedN = 0;
            if (items != null) {
                for (BiliApi.VideoItem v : items) if (store.hasAudio(v.bvid)) cachedN++;
            }
            TextView c = new TextView(this);
            c.setText(f.count + " 个视频" +
                    (items != null ? (" · 已缓存 " + cachedN + "/" + items.size()) : " · 未载入"));
            c.setTextColor(0x80FFFFFF);
            c.setTextSize(TypedValue.COMPLEX_UNIT_SP, 8);
            box.addView(c, new LinearLayout.LayoutParams(-1, -2));

            box.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { cacheFolder(f); }
            });

            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.bottomMargin = dp(7);
            list.addView(box, lp);
        }
    }

    /** 用引擎当前状态刷新进度区（进页面时立即显示，不必等下一次回调） */
    private void renderProgress() {
        if (progTv == null) return;
        int d = engine.done(), t = engine.total();
        if (t > 0) {
            progTv.setText("进度 " + d + " / " + t + "  (" + (d * 100 / t) + "%)");
            StringBuilder sb = new StringBuilder();
            sb.append("已下载 ").append(mb(engine.bytes()));
            sb.append("   ").append(mb(engine.speed())).append("/s");
            speedTv.setText(sb.toString());
        } else {
            progTv.setText(engine.isRunning() ? "准备中…" : "未开始");
            speedTv.setText("点下面收藏夹开始缓存");
        }
    }

    private void refreshStat() {
        if (statTv == null) return;
        int n = store.cachedAudioCount();
        long sz = store.totalAudioBytes();
        statTv.setText("已缓存 " + n + " 首 · " + mb(sz));
    }

    private String mb(long b) {
        if (b < 1024) return b + " B";
        if (b < 1024 * 1024) return String.format("%.0f KB", b / 1024f);
        if (b < 1024L * 1024 * 1024) return String.format("%.1f MB", b / 1048576f);
        return String.format("%.2f GB", b / 1073741824f);
    }

    private void pickThreads() {
        final String[] opts = {"1 线程", "2 线程", "3 线程", "4 线程", "6 线程", "8 线程"};
        final int[] vals = {1, 2, 3, 4, 6, 8};
        new AlertDialog.Builder(this)
                .setTitle("下载线程数")
                .setItems(opts, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        engine.setThreads(vals[w]);
                        threadTv.setText(vals[w] + " 线程 ▾");
                    }
                })
                .show();
    }

    private void cacheFolder(final BiliApi.FavFolder f) {
        if (!Net.online(this)) {
            Toast.makeText(this, "需要联网", Toast.LENGTH_SHORT).show();
            return;
        }
        if (engine.isRunning()) {
            Toast.makeText(this, "已有缓存任务在跑", Toast.LENGTH_SHORT).show();
            return;
        }
        Toast.makeText(this, "正在载入「" + f.name + "」…", Toast.LENGTH_SHORT).show();
        new Thread(new Runnable() {
            @Override public void run() {
                List<Track> tracks = new ArrayList<Track>();
                try {
                    List<BiliApi.VideoItem> cached = store.loadFavItems(f.id);
                    if (cached != null && !cached.isEmpty()) {
                        for (BiliApi.VideoItem v : cached) {
                            tracks.add(Track.of(CacheActivity.this, v.bvid, v.title, v.author, v.cover, v.duration));
                        }
                    }
                    // 联网时刷新一遍列表，确保拿到完整曲目
                    List<BiliApi.VideoItem> all = new ArrayList<BiliApi.VideoItem>();
                    for (int page = 1; page <= 200; page++) {
                        List<BiliApi.VideoItem> items = BiliApi.favItems(f.id, page);
                        if (items == null || items.isEmpty()) break;
                        all.addAll(items);
                        if (items.size() < 20) break;
                    }
                    if (!all.isEmpty()) {
                        store.saveFavItems(f.id, all);
                        tracks.clear();
                        for (BiliApi.VideoItem v : all) {
                            tracks.add(Track.of(CacheActivity.this, v.bvid, v.title, v.author, v.cover, v.duration));
                        }
                    }
                } catch (Exception ignored) {}
                final List<Track> ts = tracks;
                ui.post(new Runnable() {
                    @Override public void run() {
                        if (ts.isEmpty()) {
                            Toast.makeText(CacheActivity.this, "没有可缓存的曲目", Toast.LENGTH_SHORT).show();
                            return;
                        }
                        int pending = CacheEngine.countPending(store, ts);
                        if (pending == 0) {
                            Toast.makeText(CacheActivity.this, "该收藏夹已全部缓存", Toast.LENGTH_SHORT).show();
                            return;
                        }
                        engine.start(ts);
                        Toast.makeText(CacheActivity.this,
                                "开始缓存 " + pending + " 首（" + engine.threads() + " 线程）",
                                Toast.LENGTH_SHORT).show();
                        build();
                    }
                });
            }
        }).start();
    }

    // ---------------- CacheEngine.Progress ----------------

    @Override public void onProgress(final int done, final int total, final long bytes,
                                     final long totalBytes, final long speed, final String cur) {
        ui.post(new Runnable() {
            @Override public void run() {
                if (progTv != null) {
                    progTv.setText("进度 " + done + " / " + total +
                            (total > 0 ? ("  (" + (done * 100 / total) + "%)") : ""));
                }
                if (speedTv != null) {
                    StringBuilder sb = new StringBuilder();
                    sb.append("已下载 ").append(mb(bytes));
                    if (totalBytes > 0) sb.append(" / ").append(mb(totalBytes));
                    sb.append("   ").append(mb(speed)).append("/s");
                    if (cur != null && cur.length() > 0) {
                        String s = cur.length() > 18 ? cur.substring(0, 18) + "…" : cur;
                        sb.append("\n").append(s);
                    }
                    speedTv.setText(sb.toString());
                }
            }
        });
    }

    @Override public void onFinished(final int done, final int failed) {
        ui.post(new Runnable() {
            @Override public void run() {
                Toast.makeText(CacheActivity.this,
                        "缓存完成：成功 " + done + " 首" + (failed > 0 ? ("，失败 " + failed) : ""),
                        Toast.LENGTH_SHORT).show();
                refreshStat();
                build();
            }
        });
    }
}
