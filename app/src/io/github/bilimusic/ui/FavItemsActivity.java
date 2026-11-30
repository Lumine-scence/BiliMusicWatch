package io.github.bilimusic.ui;

import android.content.Intent;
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
import io.github.bilimusic.cache.CacheStore;
import io.github.bilimusic.player.PlaybackService;
import io.github.bilimusic.player.Track;
import io.github.bilimusic.util.Net;
import io.github.bilimusic.util.Prefs;

import java.util.ArrayList;
import java.util.List;

/**
 * 收藏夹内容 = 歌单曲目。
 *
 * 行为（用户要求）：
 *   - 联网：拉最新并写缓存；离线：读缓存
 *   - 顶部「全部加入队列」一键把整个收藏夹塞进播放队列
 *   - 已缓存曲目显示 ✓ 标记
 *   - 点单曲：以该曲为起点播放（队列=整个收藏夹）
 */
public class FavItemsActivity extends BaseActivity {

    private LinearLayout list;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final List<Track> tracks = new ArrayList<Track>();
    private CacheStore cache;
    private long mediaId;
    private String folderTitle;
    private TextView statusTv;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        BiliApi.cookie = Prefs.getCookie(this);
        cache = CacheStore.get(this);
        mediaId = getIntent().getLongExtra("mediaId", 0);
        folderTitle = getIntent().getStringExtra("title");
        if (folderTitle == null) folderTitle = "收藏夹";

        ScrollView sc = new ScrollView(this);
        sc.setBackgroundColor(Color.BLACK);
        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(dp(12), dp(14), dp(12), dp(12));
        sc.addView(list, new LinearLayout.LayoutParams(-1, -2));
        setContentView(sc);

        List<BiliApi.VideoItem> cached = cache.loadFavItems(mediaId);
        if (cached != null && !cached.isEmpty()) {
            render(toTracks(cached));
        } else {
            renderLoading();
        }
        if (Net.online(this)) load();
        else if (cached == null || cached.isEmpty()) renderError("未联网且无缓存");
    }

    private int dp(float v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                getResources().getDisplayMetrics());
    }

    private List<Track> toTracks(List<BiliApi.VideoItem> items) {
        List<Track> out = new ArrayList<Track>();
        for (BiliApi.VideoItem v : items) {
            out.add(Track.of(FavItemsActivity.this, v.bvid, v.title, v.author, v.cover, v.duration));
        }
        return out;
    }

    private void renderLoading() {
        list.removeAllViews();
        TextView t = new TextView(this);
        t.setText(folderTitle);
        t.setTextColor(Color.WHITE);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setGravity(Gravity.CENTER);
        list.addView(t, new LinearLayout.LayoutParams(-1, -2));
        TextView l = new TextView(this);
        l.setText("加载中…");
        l.setTextColor(0x80FFFFFF);
        l.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9);
        l.setGravity(Gravity.CENTER);
        l.setPadding(0, dp(10), 0, 0);
        list.addView(l, new LinearLayout.LayoutParams(-1, -2));
    }

    private void renderError(String msg) {
        list.removeAllViews();
        TextView t = new TextView(this);
        t.setText(folderTitle);
        t.setTextColor(Color.WHITE);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setGravity(Gravity.CENTER);
        list.addView(t, new LinearLayout.LayoutParams(-1, -2));
        TextView e = new TextView(this);
        e.setText(msg);
        e.setTextColor(0x99FFFFFF);
        e.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9);
        e.setGravity(Gravity.CENTER);
        e.setPadding(0, dp(16), 0, 0);
        list.addView(e, new LinearLayout.LayoutParams(-1, -2));
    }

    private void load() {
        new Thread(new Runnable() {
            @Override public void run() {
                List<BiliApi.VideoItem> all = new ArrayList<BiliApi.VideoItem>();
                final String[] errBox = new String[1];
                try {
                    // 一直翻到取完为止（原来写死 5 页 = 最多 100 首，收藏夹大的会被截断）
                    for (int page = 1; page <= 200; page++) {
                        List<BiliApi.VideoItem> items = BiliApi.favItems(mediaId, page);
                        if (items == null || items.isEmpty()) break;
                        all.addAll(items);
                        if (items.size() < 20) break;
                    }
                    if (!all.isEmpty()) cache.saveFavItems(mediaId, all);
                } catch (Exception e) {
                    errBox[0] = e.getMessage();
                }
                final List<BiliApi.VideoItem> f = all;
                final String e2 = errBox[0];
                ui.post(new Runnable() {
                    @Override public void run() {
                        if (!f.isEmpty()) {
                            render(toTracks(f));
                        } else {
                            List<BiliApi.VideoItem> c = cache.loadFavItems(mediaId);
                            if (c != null && !c.isEmpty()) render(toTracks(c));
                            else renderError(e2 != null ? ("加载失败: " + e2) : "空收藏夹");
                        }
                    }
                });
            }
        }).start();
    }

    private void render(final List<Track> ts) {
        tracks.clear();
        tracks.addAll(ts);
        list.removeAllViews();

        TextView t = new TextView(this);
        t.setText(folderTitle);
        t.setTextColor(Color.WHITE);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setGravity(Gravity.CENTER);
        t.setMaxLines(1);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        list.addView(t, new LinearLayout.LayoutParams(-1, -2));

        statusTv = new TextView(this);
        statusTv.setText((Net.online(this) ? "在线" : "离线 · 缓存")
                + " · " + ts.size() + " 首");
        statusTv.setTextColor(0x88FFFFFF);
        statusTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        statusTv.setGravity(Gravity.CENTER);
        statusTv.setPadding(0, dp(2), 0, dp(8));
        list.addView(statusTv, new LinearLayout.LayoutParams(-1, -2));

        if (ts.isEmpty()) {
            TextView e = new TextView(this);
            e.setText("空收藏夹");
            e.setTextColor(0x99FFFFFF);
            e.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            e.setGravity(Gravity.CENTER);
            e.setPadding(0, dp(28), 0, dp(28));
            list.addView(e, new LinearLayout.LayoutParams(-1, -2));
            return;
        }

        // 主操作：一次性把整个收藏夹塞进队列（大手势区，手表上很容易点）
        TextView addAll = new TextView(this);
        addAll.setText("全部加入队列 · " + ts.size() + " 首");
        addAll.setTextColor(0xFF001318);
        addAll.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        addAll.setTypeface(Typeface.DEFAULT_BOLD);
        addAll.setGravity(Gravity.CENTER);
        addAll.setMinHeight(dp(50));
        addAll.setBackground(UiKit.card(0xFFFB7299, dp(14)));
        addAll.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                PlaybackService svc = PlaybackService.get();
                if (svc.current() == null) {
                    svc.setQueue(ts, 0);
                } else {
                    svc.addToQueue(ts);
                }
                Toast.makeText(FavItemsActivity.this,
                        "已加入队列 " + ts.size() + " 首", Toast.LENGTH_SHORT).show();
                startActivity(new Intent(FavItemsActivity.this, PlayerActivity.class));
            }
        });
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(-1, -2);
        alp.bottomMargin = dp(10);
        list.addView(addAll, alp);

        int cachedCount = 0;
        for (int i = 0; i < ts.size(); i++) {
            final int idx = i;
            final Track tr = ts.get(i);
            boolean has = cache.hasAudio(tr.bvid);
            if (has) cachedCount++;

            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.VERTICAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setMinimumHeight(dp(52));
            row.setPadding(dp(12), dp(9), dp(12), dp(9));
            row.setBackground(UiKit.card(i % 2 == 0 ? 0xFF171717 : 0xFF111111, dp(12)));

            LinearLayout top = new LinearLayout(this);
            top.setOrientation(LinearLayout.HORIZONTAL);
            top.setGravity(Gravity.CENTER_VERTICAL);

            TextView tv = new TextView(this);
            String title = tr.title == null || tr.title.length() == 0 ? "未知曲目" : tr.title;
            tv.setText((i + 1) + ". " + title);
            tv.setTextColor(0xF0FFFFFF);
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            tv.setMaxLines(2);
            tv.setEllipsize(android.text.TextUtils.TruncateAt.END);
            tv.setLineSpacing(0, 0.94f);
            top.addView(tv, new LinearLayout.LayoutParams(0, -2, 1f));

            if (has) {
                TextView badge = new TextView(this);
                badge.setText("✓");
                badge.setTextColor(0xFF00C853);
                badge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
                badge.setPadding(dp(7), 0, 0, 0);
                top.addView(badge, new LinearLayout.LayoutParams(-2, -2));
            }
            row.addView(top, new LinearLayout.LayoutParams(-1, -2));

            TextView meta = new TextView(this);
            String artist = tr.artist == null || tr.artist.length() == 0 ? "" : tr.artist;
            meta.setText(artist + (has ? "   已缓存" : ""));
            meta.setTextColor(0x77FFFFFF);
            meta.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
            meta.setMaxLines(1);
            meta.setEllipsize(android.text.TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(-1, -2);
            mlp.topMargin = dp(3);
            row.addView(meta, mlp);

            row.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    PlaybackService.get().setQueue(tracks, idx);
                    startActivity(new Intent(FavItemsActivity.this, PlayerActivity.class));
                }
            });

            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.bottomMargin = dp(5);
            list.addView(row, lp);
        }

        TextView foot = new TextView(this);
        foot.setText("已缓存 " + cachedCount + " / " + ts.size());
        foot.setTextColor(0x66FFFFFF);
        foot.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9);
        foot.setGravity(Gravity.CENTER);
        foot.setPadding(0, dp(10), 0, dp(6));
        list.addView(foot, new LinearLayout.LayoutParams(-1, -2));
    }}
