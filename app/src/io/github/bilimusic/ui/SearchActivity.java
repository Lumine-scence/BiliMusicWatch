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
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import io.github.bilimusic.api.BiliApi;
import io.github.bilimusic.player.PlaybackService;
import io.github.bilimusic.player.Track;
import io.github.bilimusic.util.Prefs;

import java.util.ArrayList;
import java.util.List;

/**
 * 搜索页。
 *
 * 交互（按需求）：
 *   - 进来直接是搜索栏，光标就绪，不用先点按钮
 *   - 搜索结果里点某一首 → 只把这一首加入播放队列（不替换整个队列）
 *   - 顶部常驻搜索栏，随时改关键词重搜
 */
public class SearchActivity extends BaseActivity {

    private LinearLayout resultBox;
    private EditText searchEt;
    private TextView statusTv;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final List<Track> tracks = new ArrayList<Track>();
    private int searchSeq = 0;
    private boolean lastFromCache = false;
    private io.github.bilimusic.cache.CacheStore cache;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        BiliApi.cookie = Prefs.getCookie(this);
        cache = io.github.bilimusic.cache.CacheStore.get(this);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.BLACK);

        // ---- 顶部：常驻搜索栏 ----
        LinearLayout searchBar = new LinearLayout(this);
        searchBar.setOrientation(LinearLayout.HORIZONTAL);
        searchBar.setGravity(Gravity.CENTER_VERTICAL);
        searchBar.setPadding(dp(10), dp(10), dp(10), dp(8));

        searchEt = new EditText(this);
        searchEt.setHint("搜索 B站音轨");
        searchEt.setHintTextColor(0x66FFFFFF);
        searchEt.setTextColor(Color.WHITE);
        searchEt.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        searchEt.setSingleLine(true);
        searchEt.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        searchEt.setInputType(android.text.InputType.TYPE_CLASS_TEXT);
        searchEt.setBackground(UiKit.card(0xFF1C1C1F, dp(12)));
        searchEt.setPadding(dp(12), dp(9), dp(12), dp(9));
        searchEt.setMinHeight(dp(46));
        searchBar.addView(searchEt, new LinearLayout.LayoutParams(0, -2, 1f));

        TextView goBtn = new TextView(this);
        goBtn.setText("搜索");
        goBtn.setTextColor(0xFF001318);
        goBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        goBtn.setTypeface(Typeface.DEFAULT_BOLD);
        goBtn.setGravity(Gravity.CENTER);
        goBtn.setMinWidth(dp(56));
        goBtn.setMinHeight(dp(46));
        goBtn.setBackground(UiKit.card(0xFFFB7299, dp(12)));
        LinearLayout.LayoutParams glp = new LinearLayout.LayoutParams(-2, -2);
        glp.leftMargin = dp(8);
        searchBar.addView(goBtn, glp);
        root.addView(searchBar, new LinearLayout.LayoutParams(-1, -2));

        statusTv = new TextView(this);
        statusTv.setTextColor(0x77FFFFFF);
        statusTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        statusTv.setGravity(Gravity.CENTER);
        statusTv.setPadding(0, 0, 0, dp(6));
        statusTv.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                // 点状态栏直接进播放页看队列
                if (!PlaybackService.get().queue().isEmpty()) {
                    startActivity(new Intent(SearchActivity.this, PlayerActivity.class));
                }
            }
        });
        root.addView(statusTv, new LinearLayout.LayoutParams(-1, -2));

        // ---- 结果区 ----
        ScrollView sc = new ScrollView(this);
        resultBox = new LinearLayout(this);
        resultBox.setOrientation(LinearLayout.VERTICAL);
        resultBox.setPadding(dp(10), 0, dp(10), dp(16));
        sc.addView(resultBox, new LinearLayout.LayoutParams(-1, -2));
        root.addView(sc, new LinearLayout.LayoutParams(-1, 0, 1f));

        setContentView(root);

        // 回车即搜索
        searchEt.setOnEditorActionListener(new TextView.OnEditorActionListener() {
            @Override public boolean onEditorAction(TextView v, int actionId, android.view.KeyEvent e) {
                if (actionId == EditorInfo.IME_ACTION_SEARCH
                        || (e != null && e.getKeyCode() == android.view.KeyEvent.KEYCODE_ENTER)) {
                    doSearch(searchEt.getText().toString().trim());
                    return true;
                }
                return false;
            }
        });
        goBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                doSearch(searchEt.getText().toString().trim());
            }
        });

        // 带关键词进来时自动搜；否则回填上次关键词并聚焦
        String kw = getIntent().getStringExtra("keyword");
        if (kw != null && kw.length() > 0) {
            searchEt.setText(kw);
            searchEt.setSelection(kw.length());
            doSearch(kw);
        } else {
            String last = Prefs.get(this, "last_search", "");
            if (last.length() > 0) {
                searchEt.setText(last);
                searchEt.setSelection(last.length());
            }
            showTip("输入关键词开始搜索");
            searchEt.requestFocus();
            ui.postDelayed(new Runnable() {
                @Override public void run() { showKeyboard(searchEt); }
            }, 260);
        }
    }

    private int dp(float v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                getResources().getDisplayMetrics());
    }

    private void showKeyboard(View v) {
        try {
            InputMethodManager im = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
            if (im != null) im.showSoftInput(v, InputMethodManager.SHOW_IMPLICIT);
        } catch (Exception ignored) {}
    }

    private void hideKeyboard() {
        try {
            InputMethodManager im = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
            if (im != null) im.hideSoftInputFromWindow(searchEt.getWindowToken(), 0);
        } catch (Exception ignored) {}
    }

    private void showTip(String s) {
        resultBox.removeAllViews();
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextColor(0x77FFFFFF);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        t.setGravity(Gravity.CENTER);
        t.setPadding(0, dp(30), 0, 0);
        resultBox.addView(t, new LinearLayout.LayoutParams(-1, -2));
    }

    private void doSearch(final String kw) {
        if (kw == null || kw.length() == 0) {
            showTip("请输入关键词");
            return;
        }
        Prefs.put(this, "last_search", kw);
        hideKeyboard();
        final int seq = ++searchSeq;
        resultBox.removeAllViews();

        final boolean online = io.github.bilimusic.util.Net.online(this);
        statusTv.setText(online ? "搜索中…" : "离线搜索本地缓存…");

        new Thread(new Runnable() {
            @Override public void run() {
                List<Track> out = new ArrayList<Track>();
                String err = null;
                boolean fromCache = false;

                // 1) 离线 → 直接搜本地缓存
                if (!online) {
                    try {
                        out = cache.searchCached(kw);
                        fromCache = true;
                    } catch (Exception e) {
                        err = e.getMessage();
                    }
                } else {
                    // 2) 在线 → 搜 B站
                    try {
                        List<BiliApi.VideoItem> items = BiliApi.search(kw, 1);
                        for (BiliApi.VideoItem v : items) {
                            out.add(Track.of(SearchActivity.this, v.bvid, v.title,
                                    v.author, v.cover, v.duration));
                        }
                    } catch (Exception e) {
                        err = e.getMessage();
                    }
                    // 3) 在线但搜不到/失败 → 回退本地缓存
                    if (out.isEmpty()) {
                        try {
                            List<Track> local = cache.searchCached(kw);
                            if (!local.isEmpty()) {
                                out = local;
                                fromCache = true;
                                err = null;
                            }
                        } catch (Exception ignored) {}
                    }
                }

                final List<Track> f = out;
                final String e2 = err;
                final boolean cached = fromCache;
                ui.post(new Runnable() {
                    @Override public void run() {
                        if (seq != searchSeq) return;
                        lastFromCache = cached;
                        render(f, e2, cached);
                    }
                });
            }
        }).start();
    }

    private void render(List<Track> ts, String err, boolean fromCache) {
        tracks.clear();
        tracks.addAll(ts);
        resultBox.removeAllViews();

        if (ts.isEmpty()) {
            statusTv.setText(err != null ? ("失败：" + err) : "无结果");
            String tip = err != null ? ("搜索失败\n" + err)
                    : (io.github.bilimusic.util.Net.online(this)
                        ? "没有找到相关音轨\n换个关键词试试"
                        : "本地缓存里没有匹配\n联网后再试");
            showTip(tip);
            return;
        }
        updateStatus(ts.size(), fromCache);

        for (int i = 0; i < ts.size(); i++) {
            final Track tr = ts.get(i);

            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.VERTICAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setMinimumHeight(dp(54));
            row.setPadding(dp(12), dp(9), dp(12), dp(9));
            row.setBackground(UiKit.card(i % 2 == 0 ? 0xFF171717 : 0xFF111111, dp(12)));

            TextView title = new TextView(this);
            String t = tr.title == null || tr.title.length() == 0 ? "未知曲目" : tr.title;
            title.setText(t);
            title.setTextColor(0xF0FFFFFF);
            title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            title.setMaxLines(2);
            title.setEllipsize(android.text.TextUtils.TruncateAt.END);
            title.setLineSpacing(0, 0.94f);
            row.addView(title, new LinearLayout.LayoutParams(-1, -2));

            TextView meta = new TextView(this);
            String artist = tr.artist == null ? "" : tr.artist;
            String dur = tr.durationSec > 0
                    ? String.format("%d:%02d", tr.durationSec / 60, tr.durationSec % 60) : "";
            meta.setText(artist + (dur.length() > 0 ? "   " + dur : ""));
            meta.setTextColor(0x77FFFFFF);
            meta.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
            meta.setMaxLines(1);
            meta.setEllipsize(android.text.TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(-1, -2);
            mlp.topMargin = dp(3);
            row.addView(meta, mlp);

            // 单击 = 加入队列末尾并立即播放（不替换原有队列）
            row.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { playOne(tr); }
            });
            // 长按 = 只加到末尾，不打断当前播放
            row.setOnLongClickListener(new View.OnLongClickListener() {
                @Override public boolean onLongClick(View v) { addOnly(tr); return true; }
            });

            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.bottomMargin = dp(6);
            resultBox.addView(row, lp);
        }
    }

    /** 状态栏：结果数 + 当前队列数（可点进播放页） */
    private void updateStatus(int resultCount) {
        updateStatus(resultCount, false);
    }

    private void updateStatus(int resultCount, boolean fromCache) {
        int qn = PlaybackService.get().queue().size();
        String src = fromCache ? "本地缓存" : "B站";
        String s = resultCount + " 个结果（" + src + "）· 单击插播 / 长按仅插入";
        if (qn > 0) s += "（队列 " + qn + " 首）";
        statusTv.setText(s);
    }

    /**
     * 单击：加入队列末尾 + 立即播放这一首。
     * 原有队列内容完全保留，只是把播放位置跳到新加的这首。
     */
    private void playOne(Track tr) {
        PlaybackService svc = PlaybackService.get();
        svc.attach(this);
        List<Track> one = new ArrayList<Track>();
        one.add(tr);
        // 插到当前播放曲目的下一首，并立刻播它
        int newIdx = svc.insertAfterCurrent(one);
        svc.playIndex(newIdx);
        Toast.makeText(this, "正在播放：" + shortTitle(tr.title), Toast.LENGTH_SHORT).show();
        updateStatus(tracks.size(), lastFromCache);
        startActivity(new Intent(this, PlayerActivity.class));
    }

    /**
     * 长按：只加入队列末尾，不打断当前播放。
     * 适合先攒一个播放列表再听。
     */
    private void addOnly(Track tr) {
        PlaybackService svc = PlaybackService.get();
        svc.attach(this);
        List<Track> one = new ArrayList<Track>();
        one.add(tr);
        svc.insertAfterCurrent(one);
        Toast.makeText(this,
                "已插入到当前播放之后（共 " + svc.queue().size() + " 首）",
                Toast.LENGTH_SHORT).show();
        updateStatus(tracks.size(), lastFromCache);
    }

    private String shortTitle(String s) {
        if (s == null) return "";
        return s.length() > 14 ? s.substring(0, 14) + "…" : s;
    }
}
