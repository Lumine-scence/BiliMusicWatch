package io.github.bilimusic.ui;

import android.app.AlertDialog;
import android.content.DialogInterface;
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
 * 「歌单」= B站账户收藏夹。
 *
 * 行为（用户要求）：
 *   - 联网进入：自动刷新收藏夹目录并写缓存
 *   - 未联网：直接读缓存目录
 *   - 长按收藏夹：把播放队列整体切换成该收藏夹（快速切队列）
 */
public class FavFolderActivity extends BaseActivity {

    private LinearLayout list;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private CacheStore cache;
    private TextView statusTv;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        BiliApi.cookie = Prefs.getCookie(this);
        cache = CacheStore.get(this);

        ScrollView sc = new ScrollView(this);
        sc.setBackgroundColor(Color.BLACK);
        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(dp(12), dp(14), dp(12), dp(12));
        sc.addView(list, new LinearLayout.LayoutParams(-1, -2));
        setContentView(sc);

        // 先秒显缓存，再联网刷新
        List<BiliApi.FavFolder> cached = cache.loadFolders();
        if (cached != null && !cached.isEmpty()) {
            render(cached);
        } else {
            renderLoading();
        }
        if (Net.online(this)) {
            refresh();
        } else {
            if (cached == null || cached.isEmpty()) renderEmpty("未联网且无缓存\n联网后再进一次");
            else setStatus("离线 · 使用缓存");
        }
    }

    private int dp(float v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                getResources().getDisplayMetrics());
    }

    private void setStatus(String s) {
        if (statusTv != null) statusTv.setText(s);
    }

    private void renderLoading() {
        list.removeAllViews();
        TextView t = new TextView(this);
        t.setText("我的收藏夹");
        t.setTextColor(Color.WHITE);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setGravity(Gravity.CENTER);
        list.addView(t, new LinearLayout.LayoutParams(-1, -2));

        statusTv = new TextView(this);
        statusTv.setText("加载中…");
        statusTv.setTextColor(0x80FFFFFF);
        statusTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 8);
        statusTv.setGravity(Gravity.CENTER);
        statusTv.setPadding(0, dp(6), 0, dp(8));
        list.addView(statusTv, new LinearLayout.LayoutParams(-1, -2));
    }

    private void refresh() {
        new Thread(new Runnable() {
            @Override public void run() {
                List<BiliApi.FavFolder> folders = null;
                final String[] errBox = new String[1];
                try {
                    long mid = Prefs.getMid(FavFolderActivity.this);
                    if (mid == 0) mid = BiliApi.getMid();
                    folders = BiliApi.favFolders(mid);
                    if (folders != null && !folders.isEmpty()) cache.saveFolders(folders);
                } catch (Exception e) {
                    errBox[0] = e.getMessage();
                }
                final List<BiliApi.FavFolder> f = folders;
                final String e2 = errBox[0];
                ui.post(new Runnable() {
                    @Override public void run() {
                        if (f != null && !f.isEmpty()) {
                            render(f);
                            setStatus("已刷新 · " + f.size() + " 个");
                        } else {
                            List<BiliApi.FavFolder> c = cache.loadFolders();
                            if (c != null && !c.isEmpty()) {
                                render(c);
                                setStatus("联网失败 · 使用缓存");
                            } else {
                                renderEmpty(e2 != null ? ("加载失败: " + e2) : "没有收藏夹\n（或需要重新登录）");
                            }
                        }
                    }
                });
            }
        }).start();
    }

    private void renderEmpty(String msg) {
        list.removeAllViews();
        TextView t = new TextView(this);
        t.setText("我的收藏夹");
        t.setTextColor(Color.WHITE);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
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

    private void render(final List<BiliApi.FavFolder> folders) {
        list.removeAllViews();
        TextView t = new TextView(this);
        t.setText("我的收藏夹");
        t.setTextColor(Color.WHITE);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setGravity(Gravity.CENTER);
        list.addView(t, new LinearLayout.LayoutParams(-1, -2));

        statusTv = new TextView(this);
        statusTv.setText(Net.online(this) ? "在线" : "离线 · 缓存");
        statusTv.setTextColor(0x66FFFFFF);
        statusTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 8);
        statusTv.setGravity(Gravity.CENTER);
        statusTv.setPadding(0, dp(2), 0, dp(4));
        list.addView(statusTv, new LinearLayout.LayoutParams(-1, -2));

        TextView hint = new TextView(this);
        hint.setText("点进查看 · 长按切换播放队列");
        hint.setTextColor(0x55FFFFFF);
        hint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 7);
        hint.setGravity(Gravity.CENTER);
        hint.setPadding(0, 0, 0, dp(8));
        list.addView(hint, new LinearLayout.LayoutParams(-1, -2));

        for (final BiliApi.FavFolder f : folders) {
            LinearLayout box = new LinearLayout(this);
            box.setOrientation(LinearLayout.VERTICAL);
            box.setGravity(Gravity.CENTER_VERTICAL);
            box.setMinimumHeight(dp(58));
            box.setPadding(dp(14), dp(11), dp(14), dp(11));
            box.setBackground(UiKit.card(0xFF171717, dp(13)));

            TextView n = new TextView(this);
            n.setText(f.name);
            n.setTextColor(Color.WHITE);
            n.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
            n.setTypeface(Typeface.DEFAULT_BOLD);
            n.setMaxLines(2);
            n.setEllipsize(android.text.TextUtils.TruncateAt.END);
            box.addView(n, new LinearLayout.LayoutParams(-1, -2));

            TextView c = new TextView(this);
            c.setText(f.count + " 首 · 长按切队列");
            c.setTextColor(0x80FFFFFF);
            c.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
            LinearLayout.LayoutParams clp2 = new LinearLayout.LayoutParams(-1, -2);
            clp2.topMargin = dp(3);
            box.addView(c, clp2);

            box.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    Intent i = new Intent(FavFolderActivity.this, FavItemsActivity.class);
                    i.putExtra("mediaId", f.id);
                    i.putExtra("title", f.name);
                    startActivity(i);
                }
            });
            box.setOnLongClickListener(new View.OnLongClickListener() {
                @Override public boolean onLongClick(View v) {
                    confirmSwitchQueue(f);
                    return true;
                }
            });

            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.bottomMargin = dp(7);
            list.addView(box, lp);
        }
    }

    /** 长按收藏夹：把播放队列换成这个收藏夹 */
    private void confirmSwitchQueue(final BiliApi.FavFolder f) {
        new AlertDialog.Builder(this)
                .setTitle("切换播放队列")
                .setMessage("把队列换成「" + f.name + "」？")
                .setPositiveButton("切换", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        switchQueueTo(f);
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void switchQueueTo(final BiliApi.FavFolder f) {
        Toast.makeText(this, "正在载入「" + f.name + "」…", Toast.LENGTH_SHORT).show();
        new Thread(new Runnable() {
            @Override public void run() {
                List<Track> tracks = new ArrayList<Track>();
                String err = null;
                try {
                    List<BiliApi.VideoItem> cachedItems = cache.loadFavItems(f.id);
                    if (cachedItems != null && !cachedItems.isEmpty()) {
                        for (BiliApi.VideoItem v : cachedItems) {
                            tracks.add(Track.of(FavFolderActivity.this, v.bvid, v.title, v.author, v.cover, v.duration));
                        }
                    }
                    if (Net.online(FavFolderActivity.this)) {
                        List<BiliApi.VideoItem> all = new ArrayList<BiliApi.VideoItem>();
                        for (int page = 1; page <= 200; page++) {
                            List<BiliApi.VideoItem> items = BiliApi.favItems(f.id, page);
                            if (items == null || items.isEmpty()) break;
                            all.addAll(items);
                            if (items.size() < 20) break;
                        }
                        if (!all.isEmpty()) {
                            cache.saveFavItems(f.id, all);
                            tracks.clear();
                            for (BiliApi.VideoItem v : all) {
                                tracks.add(Track.of(FavFolderActivity.this, v.bvid, v.title, v.author, v.cover, v.duration));
                            }
                        }
                    }
                } catch (Exception e) {
                    err = e.getMessage();
                }
                final List<Track> ts = tracks;
                final String e2 = err;
                ui.post(new Runnable() {
                    @Override public void run() {
                        if (ts.isEmpty()) {
                            Toast.makeText(FavFolderActivity.this,
                                    e2 != null ? ("载入失败: " + e2) : "该收藏夹为空",
                                    Toast.LENGTH_SHORT).show();
                            return;
                        }
                        PlaybackService.get().replaceQueue(ts, 0);
                        Toast.makeText(FavFolderActivity.this,
                                "队列已切换：" + ts.size() + " 首", Toast.LENGTH_SHORT).show();
                        startActivity(new Intent(FavFolderActivity.this, PlayerActivity.class));
                    }
                });
            }
        }).start();
    }
}
