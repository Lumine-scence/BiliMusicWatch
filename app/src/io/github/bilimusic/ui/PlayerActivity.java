package io.github.bilimusic.ui;

import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import io.github.bilimusic.api.BiliApi;
import io.github.bilimusic.api.LyricApi;
import io.github.bilimusic.player.LyricLine;
import io.github.bilimusic.player.PlaybackService;
import io.github.bilimusic.player.Track;
import io.github.bilimusic.util.Prefs;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;

/**
 * 播放页 —— 壳来自 cassette（Wear OS 播放器）的设计语言：
 *   全屏封面背景 + 边缘圆弧进度 + 中央播放控件 + 底部单行歌词
 *   上滑 → 歌词页；左滑 → 队列页；点封面 → 播放/暂停
 * 歌词双源：默认 B站CC字幕，可切网易云歌词（带搜索入口）。
 */
public class PlayerActivity extends BaseActivity
        implements PlaybackService.Listener, PlaybackService.QueueListener {

    private static final int MODE_MAIN = 0, MODE_LYRIC = 1, MODE_QUEUE = 2;

    private PlaybackService svc;
    private final Handler ui = new Handler(Looper.getMainLooper());

    private FrameLayout root;
    private CoverBackgroundView coverBg;
    private ArcProgressView arc;
    private LinearLayout mainPane, queuePane;
    private WatchScrollView queueScroll;
    private View lyricBg;
    private LyricScrollView lyricScroll;
    private TextView titleTv, artistTv, lyricLineTv, timeTv, queueEmptyTv, queueCountTv, queueHintTv, queueBackCurrentTv;
    private IconButton playBtn, prevBtn, nextBtn, homeBtn, queueBtn, orderBtn, backBtn;
    private TextView headsetTv;
    private TextView neteaseBtn;
    private io.github.bilimusic.cache.CacheStore cache;
    private int pendingDeleteIdx = -1;
    private boolean edgeStart = false;
    /** 本次触摸是否落在进度条上（是则不做切页判定） */
    private boolean onSeekBar = false;
    /** 队列内容变了但面板未显示，标记待刷新 */
    private boolean queueDirty = false;
    private String lastSavedBvid = "";
    private int mode = MODE_MAIN;
    private float downX, downY;
    private long downTime;
    private Bitmap coverBitmap;
    private String coverLoadingUrl;
    private List<LyricLine> ccLyrics;
    private boolean usingNetease;
    private final java.util.LinkedHashMap<String, Bitmap> coverCache =
            new java.util.LinkedHashMap<String, Bitmap>(16, 0.75f, true) {
        @Override protected boolean removeEldestEntry(java.util.Map.Entry<String, Bitmap> eldest) {
            return size() > 12;
        }
    };
    private int lyricRequestId = 0;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        svc = PlaybackService.get();
        svc.attach(this);
        cache = io.github.bilimusic.cache.CacheStore.get(this);
        theme = PlayerTheme.clamp((int) io.github.bilimusic.util.Prefs
                .getLong(this, PlayerTheme.PREF_KEY, PlayerTheme.CLASSIC));
        buildUi();
        svc.addListener(this);
        onTrackChanged(svc.current());
        onStateChanged(svc.isPlaying(), svc.isPreparing());
        loadLyricsFor(svc.current());
        refreshQueue();
        refreshHeadsetHint();
    }

    @Override protected void onDestroy() {
        svc.removeListener(this);
        ui.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    private int dp(float v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                getResources().getDisplayMetrics());
    }

    // ------------------------------------------------------------ UI 构建

    private void buildUi() {
        root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);

        coverBg = new CoverBackgroundView(this);
        root.addView(coverBg, new FrameLayout.LayoutParams(-1, -1));

        arc = new ArcProgressView(this);
        arc.setColor(0xFFFB7299);
        root.addView(arc, new FrameLayout.LayoutParams(-1, -1));

        // ---- 主面板：按样例重排 ----
        // 布局：左上歌名歌手 → 中央圆形封面（两侧上一首/下一首）→ 可拖进度条 → 单句歌词
        mainPane = new LinearLayout(this);
        mainPane.setOrientation(LinearLayout.VERTICAL);
        mainPane.setGravity(Gravity.CENTER_HORIZONTAL);
        mainPane.setPadding(dp(14), dp(14), dp(14), dp(56));

        // ---- 左上角：歌名 + 歌手（左对齐，和样例一致）----
        LinearLayout titleBox = new LinearLayout(this);
        titleBox.setOrientation(LinearLayout.VERTICAL);
        titleBox.setGravity(Gravity.START);

        titleTv = new TextView(this);
        titleTv.setTextColor(Color.WHITE);
        titleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        titleTv.setTypeface(Typeface.DEFAULT_BOLD);
        titleTv.setGravity(Gravity.START);
        titleTv.setMaxLines(1);
        titleTv.setEllipsize(android.text.TextUtils.TruncateAt.END);
        titleTv.setPadding(dp(42), 0, dp(42), 0);   // 避开左上返回 / 右上主页
        titleBox.addView(titleTv, new LinearLayout.LayoutParams(-1, -2));

        artistTv = new TextView(this);
        artistTv.setTextColor(0x99FFFFFF);
        artistTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        artistTv.setGravity(Gravity.START);
        artistTv.setMaxLines(1);
        artistTv.setEllipsize(android.text.TextUtils.TruncateAt.END);
        artistTv.setPadding(dp(42), 0, dp(42), 0);
        LinearLayout.LayoutParams ap = new LinearLayout.LayoutParams(-1, -2);
        ap.topMargin = dp(2);
        titleBox.addView(artistTv, ap);

        mainPane.addView(titleBox, new LinearLayout.LayoutParams(-1, -2));

        // ---- 中央：上一首 | 圆形封面（内含播放/暂停） | 下一首 ----
        centerRow = new LinearLayout(this);
        centerRow.setOrientation(LinearLayout.HORIZONTAL);
        centerRow.setGravity(Gravity.CENTER);

        prevBtn = new IconButton(this);
        prevBtn.setType(IconButton.PREV);
        prevBtn.setContentDescription("上一首");
        centerRow.addView(prevBtn, new LinearLayout.LayoutParams(dp(48), dp(48)));

        // 圆形封面容器：封面 + 中间播放按钮叠加
        coverWrap = new FrameLayout(this);
        circleCover = new CircleCoverView(this);
        coverWrap.addView(circleCover, new FrameLayout.LayoutParams(-1, -1));

        playBtn = new IconButton(this);
        playBtn.setType(IconButton.PLAY);
        playBtn.setContentDescription("播放或暂停");
        FrameLayout.LayoutParams playLp = new FrameLayout.LayoutParams(dp(40), dp(40));
        playLp.gravity = Gravity.CENTER;
        coverWrap.addView(playBtn, playLp);

        LinearLayout.LayoutParams coverLp = new LinearLayout.LayoutParams(dp(104), dp(104));
        coverLp.leftMargin = dp(10);
        coverLp.rightMargin = dp(10);
        centerRow.addView(coverWrap, coverLp);

        nextBtn = new IconButton(this);
        nextBtn.setType(IconButton.NEXT);
        nextBtn.setContentDescription("下一首");
        centerRow.addView(nextBtn, new LinearLayout.LayoutParams(dp(48), dp(48)));

        LinearLayout.LayoutParams centerLp = new LinearLayout.LayoutParams(-1, -2);
        centerLp.topMargin = dp(10);
        mainPane.addView(centerRow, centerLp);

        // ---- 可拖动进度条 ----
        seekBar = new SeekBarView(this);
        seekBar.setListener(new SeekBarView.Listener() {
            @Override public void onSeek(int ms) { svc.seek(ms); }
        });
        LinearLayout.LayoutParams seekLp = new LinearLayout.LayoutParams(-1, dp(30));
        seekLp.topMargin = dp(14);
        seekLp.leftMargin = dp(4);
        seekLp.rightMargin = dp(4);
        mainPane.addView(seekBar, seekLp);

        // 时间：进度条下方一行小字
        timeTv = new TextView(this);
        timeTv.setTextColor(0x77FFFFFF);
        timeTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9);
        timeTv.setGravity(Gravity.CENTER);
        timeTv.setText("00:00 / 00:00");
        mainPane.addView(timeTv, new LinearLayout.LayoutParams(-1, -2));

        // 耳机状态提示
        headsetTv = new TextView(this);
        headsetTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        headsetTv.setGravity(Gravity.CENTER);
        headsetTv.setPadding(dp(10), dp(3), dp(10), dp(3));
        headsetTv.setVisibility(View.GONE);
        LinearLayout.LayoutParams hlp2 = new LinearLayout.LayoutParams(-1, -2);
        hlp2.topMargin = dp(4);
        mainPane.addView(headsetTv, hlp2);

        // ---- 单句歌词（保留原有功能）----
        lyricLineTv = new TextView(this);
        lyricLineTv.setTextColor(0xE6FFFFFF);
        lyricLineTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        lyricLineTv.setGravity(Gravity.CENTER);
        lyricLineTv.setMaxLines(2);
        lyricLineTv.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(-1, -2);
        llp.topMargin = dp(8);
        llp.leftMargin = dp(8);
        llp.rightMargin = dp(8);
        mainPane.addView(lyricLineTv, llp);

        root.addView(mainPane, new FrameLayout.LayoutParams(-1, -1));

        // ---- 歌词面板（底层加遮罩，避免封面太亮看不清字）----
        lyricBg = new View(this);
        lyricBg.setBackgroundColor(0xCC000000);
        lyricBg.setVisibility(View.GONE);
        root.addView(lyricBg, new FrameLayout.LayoutParams(-1, -1));

        lyricScroll = new LyricScrollView(this);
        lyricScroll.setListener(new LyricScrollView.Listener() {
            @Override public void onSeekToLine(int index, long timeMs) {
                svc.seek((int) timeMs);
                Toast.makeText(PlayerActivity.this,
                        "已跳转到第 " + (index + 1) + " 行", Toast.LENGTH_SHORT).show();
            }
        });
        lyricScroll.setVisibility(View.GONE);
        root.addView(lyricScroll, new FrameLayout.LayoutParams(-1, -1));

        // 歌词源切换按钮（贴在歌词面板底部）
        neteaseBtn = new TextView(this);
        neteaseBtn.setText("搜网易云歌词");
        neteaseBtn.setTextColor(0xFFFB7299);
        neteaseBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9);
        neteaseBtn.setGravity(Gravity.CENTER);
        neteaseBtn.setPadding(dp(8), dp(7), dp(8), dp(7));
        neteaseBtn.setVisibility(View.GONE);
        neteaseBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                startActivity(new Intent(PlayerActivity.this, LyricSearchActivity.class));
            }
        });
        FrameLayout.LayoutParams nlp = new FrameLayout.LayoutParams(-1, dp(30));
        nlp.gravity = Gravity.BOTTOM;
        nlp.bottomMargin = dp(40);
        root.addView(neteaseBtn, nlp);

        // ---- 队列面板：大字号卡片 + 惯性滚动，长队列也能单手操作 ----
        queuePane = new LinearLayout(this);
        queuePane.setOrientation(LinearLayout.VERTICAL);
        queuePane.setPadding(dp(10), dp(12), dp(10), dp(18));

        TextView qh = new TextView(this);
        qh.setText("播放队列");
        qh.setTextColor(Color.WHITE);
        qh.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        qh.setTypeface(Typeface.DEFAULT_BOLD);
        qh.setGravity(Gravity.CENTER);
        queuePane.addView(qh, new LinearLayout.LayoutParams(-1, -2));

        queueCountTv = new TextView(this);
        queueCountTv.setTextColor(0x99FFFFFF);
        queueCountTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        queueCountTv.setGravity(Gravity.CENTER);
        queueCountTv.setPadding(0, dp(2), 0, dp(6));
        queuePane.addView(queueCountTv, new LinearLayout.LayoutParams(-1, -2));

        queueHintTv = new TextView(this);
        queueHintTv.setText("单击播放 · 长按两次移出");
        queueHintTv.setTextColor(0x66FFFFFF);
        queueHintTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9);
        queueHintTv.setGravity(Gravity.CENTER);
        queueHintTv.setPadding(0, 0, 0, dp(8));
        queuePane.addView(queueHintTv, new LinearLayout.LayoutParams(-1, -2));

        queueBackCurrentTv = new TextView(this);
        queueBackCurrentTv.setText("回到当前播放");
        queueBackCurrentTv.setTextColor(0xFFFB7299);
        queueBackCurrentTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        queueBackCurrentTv.setGravity(Gravity.CENTER);
        queueBackCurrentTv.setPadding(dp(8), dp(8), dp(8), dp(8));
        queueBackCurrentTv.setBackground(UiKit.card(0xFF2B171E, dp(12)));
        queueBackCurrentTv.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { scrollQueueToCurrent(true); }
        });
        queueBackCurrentTv.setVisibility(View.GONE);
        LinearLayout.LayoutParams backLp = new LinearLayout.LayoutParams(-1, -2);
        backLp.bottomMargin = dp(7);
        queuePane.addView(queueBackCurrentTv, backLp);

        queueEmptyTv = new TextView(this);
        queueEmptyTv.setTextColor(0x80FFFFFF);
        queueEmptyTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        queueEmptyTv.setGravity(Gravity.CENTER);
        queueEmptyTv.setText("队列为空");
        queueEmptyTv.setPadding(0, dp(28), 0, dp(28));
        queuePane.addView(queueEmptyTv, new LinearLayout.LayoutParams(-1, -2));

        queueScroll = new WatchScrollView(this);
        queueScroll.setBackgroundColor(0xF2000000);
        queueScroll.setVisibility(View.GONE);
        queueScroll.addView(queuePane, new FrameLayout.LayoutParams(-1, -2));
        root.addView(queueScroll, new FrameLayout.LayoutParams(-1, -1));

        // ---- 左上角：返回（替代难做的边缘手势） ----
        backBtn = new IconButton(this);
        backBtn.setType(IconButton.BACK);
        backBtn.setContentDescription("返回");
        FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(dp(36), dp(36));
        blp.gravity = Gravity.TOP | Gravity.START;
        blp.topMargin = dp(8);
        blp.leftMargin = dp(10);
        root.addView(backBtn, blp);

        // ---- 右上角：主页（进主页面/开屏菜单） ----
        homeBtn = new IconButton(this);
        homeBtn.setType(IconButton.HOME);
        homeBtn.setContentDescription("主页");
        FrameLayout.LayoutParams hlp = new FrameLayout.LayoutParams(dp(36), dp(36));
        hlp.gravity = Gravity.TOP | Gravity.END;
        hlp.topMargin = dp(8);
        hlp.rightMargin = dp(10);
        root.addView(homeBtn, hlp);

        // ---- 左下角：播放顺序 ----
        orderBtn = new IconButton(this);
        orderBtn.setType(IconButton.ORDER_SEQ);
        orderBtn.setContentDescription("切换播放顺序");
        FrameLayout.LayoutParams olp = new FrameLayout.LayoutParams(dp(36), dp(36));
        olp.gravity = Gravity.BOTTOM | Gravity.START;
        olp.bottomMargin = dp(12);   // 贴近屏幕下缘，远离中央播放键
        olp.leftMargin = dp(10);
        root.addView(orderBtn, olp);

        // ---- 右下角：播放队列 ----
        queueBtn = new IconButton(this);
        queueBtn.setType(IconButton.LIST);
        queueBtn.setContentDescription("播放队列");
        FrameLayout.LayoutParams qlp = new FrameLayout.LayoutParams(dp(36), dp(36));
        qlp.gravity = Gravity.BOTTOM | Gravity.END;
        qlp.bottomMargin = dp(12);   // 同左
        qlp.rightMargin = dp(10);
        root.addView(queueBtn, qlp);

        applyTheme();
        fitToScreen();

        setContentView(root);

        // ---- 事件 ----
        backBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                // 与边缘手势一致：面板内先回主界面，主界面才退出
                if (mode != MODE_MAIN) setMode(MODE_MAIN);
                else finish();
            }
        });
        homeBtn.setOnLongClickListener(new View.OnLongClickListener() {
            @Override public boolean onLongClick(View v) { switchTheme(); return true; }
        });
        homeBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                // 回到主页面（即开屏那个菜单页）
                startActivity(new Intent(PlayerActivity.this, HomeActivity.class));
            }
        });
        playBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { svc.toggle(); }
        });
        prevBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { svc.prev(); }
        });
        nextBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { svc.next(); }
        });
        queueBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                setMode(mode == MODE_QUEUE ? MODE_MAIN : MODE_QUEUE);
            }
        });
        orderBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                int m = svc.cyclePlayMode();
                syncOrderIcon();
                Toast.makeText(PlayerActivity.this, modeName(m), Toast.LENGTH_SHORT).show();
            }
        });
        syncOrderIcon();
    }

    /**
     * 按当前风格调整视觉参数。
     *
     * 三套风格共用同一套控件树，只改：
     *   - 封面是否显示、透明度
     *   - 圆弧是否显示
     *   - 主面板排版密度（间距、字号）
     *   - 歌词区高度
     * 这样切换时不用重建 Activity，状态不丢。
     */
    private void applyTheme() {
        boolean showCover = theme != PlayerTheme.MINIMAL;
        boolean showArc = theme == PlayerTheme.CLASSIC;

        if (coverBg != null) coverBg.setVisibility(showCover ? View.VISIBLE : View.GONE);
        if (circleCover != null) circleCover.setVisibility(showCover ? View.VISIBLE : View.GONE);
        // 已改为可拖动进度条，圆弧不再需要（保留代码但不显示）
        if (arc != null) arc.setVisibility(View.GONE);

        switch (theme) {
            case PlayerTheme.MINIMAL:
                if (mainPane != null) mainPane.setPadding(dp(20), dp(18), dp(20), dp(54));
                if (titleTv != null) titleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
                if (lyricLineTv != null) lyricLineTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
                break;
            case PlayerTheme.CARD:
                if (coverBg != null) coverBg.setAlpha(0.45f);
                if (mainPane != null) mainPane.setPadding(dp(12), dp(12), dp(12), dp(54));
                if (titleTv != null) titleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
                if (lyricLineTv != null) lyricLineTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
                break;
            case PlayerTheme.CLASSIC:
            default:
                if (coverBg != null) coverBg.setAlpha(1f);
                if (mainPane != null) mainPane.setPadding(dp(14), dp(14), dp(14), dp(56));
                if (titleTv != null) titleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
                if (lyricLineTv != null) lyricLineTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
                break;
        }
    }

    /**
     * 按屏幕高度自适应压缩。
     * 小屏（≤300dp）缩封面、歌词收成 1 行，保证不溢出。
     */
    private void fitToScreen() {
        android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
        int hdp = (int) (dm.heightPixels / dm.density);
        int wdp = (int) (dm.widthPixels / dm.density);
        int shortSide = Math.min(hdp, wdp);

        // ---- 按短边分档，圆屏方屏都适用 ----
        int coverDp, lyricLines, bottomPad, titleSp, artistSp, lyricSp, seekH;
        if (shortSide <= 280) {
            coverDp = 74;  lyricLines = 1; bottomPad = 44;
            titleSp = 15;  artistSp = 10; lyricSp = 11; seekH = 26;
        } else if (shortSide <= 310) {
            coverDp = 84;  lyricLines = 1; bottomPad = 46;
            titleSp = 16;  artistSp = 11; lyricSp = 12; seekH = 28;
        } else if (shortSide <= 340) {
            coverDp = 94;  lyricLines = 2; bottomPad = 50;
            titleSp = 17;  artistSp = 12; lyricSp = 12; seekH = 30;
        } else if (shortSide <= 380) {
            coverDp = 106; lyricLines = 2; bottomPad = 54;
            titleSp = 18;  artistSp = 12; lyricSp = 13; seekH = 32;
        } else {
            coverDp = 120; lyricLines = 2; bottomPad = 58;
            titleSp = 19;  artistSp = 13; lyricSp = 14; seekH = 34;
        }

        // 横向：中央行 = 上一首 + 封面 + 下一首，必须放得下
        int sideBtnDp = Math.max(40, Math.min(52, coverDp / 2 + 4));
        int rowWidth = sideBtnDp * 2 + coverDp + 20;   // 20 = 封面左右边距
        int availWidth = wdp - 28;                     // 主面板左右 padding
        if (rowWidth > availWidth) {
            // 压缩封面保证不溢出
            coverDp = Math.max(64, availWidth - sideBtnDp * 2 - 20);
        }

        // 应用
        if (coverWrap != null) {
            LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) coverWrap.getLayoutParams();
            lp.width = dp(coverDp);
            lp.height = dp(coverDp);
            coverWrap.setLayoutParams(lp);
        }
        if (prevBtn != null) {
            LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) prevBtn.getLayoutParams();
            lp.width = dp(sideBtnDp);
            lp.height = dp(sideBtnDp);
            prevBtn.setLayoutParams(lp);
        }
        if (nextBtn != null) {
            LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) nextBtn.getLayoutParams();
            lp.width = dp(sideBtnDp);
            lp.height = dp(sideBtnDp);
            nextBtn.setLayoutParams(lp);
        }
        if (seekBar != null) {
            LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) seekBar.getLayoutParams();
            lp.height = dp(seekH);
            seekBar.setLayoutParams(lp);
        }
        if (lyricLineTv != null) {
            lyricLineTv.setMaxLines(lyricLines);
            lyricLineTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, lyricSp);
        }
        if (titleTv != null) titleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, titleSp);
        if (artistTv != null) artistTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, artistSp);
        if (mainPane != null) {
            mainPane.setPadding(dp(14), dp(12), dp(14), dp(bottomPad));
        }
        // 进度条左右也留一点，圆点不被裁
        if (seekBar != null) {
            LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) seekBar.getLayoutParams();
            lp.leftMargin = dp(2);
            lp.rightMargin = dp(2);
        }
    }

    /** 切换播放页风格（设置页或长按主页图标触发） */
    public void switchTheme() {
        theme = PlayerTheme.next(theme);
        io.github.bilimusic.util.Prefs.putLong(this, PlayerTheme.PREF_KEY, theme);
        applyTheme();
        Toast.makeText(this, "播放页样式：" + PlayerTheme.name(theme), Toast.LENGTH_SHORT).show();
    }

    /** 手势：右划→完整歌词页；左划→队列；下滑/再右划→回主界面 */
    @Override public boolean dispatchTouchEvent(MotionEvent e) {
        // 左边缘右划 = 退出（交给 BaseActivity），不参与左右切页
        if (e.getActionMasked() == MotionEvent.ACTION_DOWN) {
            edgeStart = e.getX() <= dp(28);
        }
        if (edgeStart) {
            boolean handled = super.dispatchTouchEvent(e);
            if (e.getActionMasked() == MotionEvent.ACTION_UP
                    || e.getActionMasked() == MotionEvent.ACTION_CANCEL) {
                edgeStart = false;
            }
            return handled;
        }
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = e.getX(); downY = e.getY();
                downTime = System.currentTimeMillis();
                onSeekBar = hitSeekBar(e.getX(), e.getY());
                return super.dispatchTouchEvent(e);
            case MotionEvent.ACTION_UP: {
                if (onSeekBar) {
                    onSeekBar = false;
                    break;      // 进度条拖动/点击，不参与切页
                }
                float dx = e.getX() - downX, dy = e.getY() - downY;
                long dt = System.currentTimeMillis() - downTime;
                int th = dp(22);
                boolean swipe = dt < 1200 && (Math.abs(dy) > th || Math.abs(dx) > th);
                if (!swipe) break;
                boolean vertical = Math.abs(dy) > Math.abs(dx);
                // 队列/歌词页内竖滑都交给各自的滚动视图（含惯性），不要被切页手势吃掉。
                // 斜向滑动也算滚动：手指在长列表上很难划出纯水平线。
                if ((mode == MODE_QUEUE || mode == MODE_LYRIC)
                        && (vertical || Math.abs(dy) > dp(18))) break;
                if (vertical) {
                    if (dy > 0 && mode != MODE_MAIN) { setMode(MODE_MAIN); return true; }
                    break;
                }
                // 按 ViewPager 语义：手指往左滑 = 翻到右边那页
                // 页序：[队列页] [播放页] [歌词页]
                // 手指左滑(dx<0) → 歌词页；手指右滑(dx>0) → 队列页
                android.util.Log.i("BiliMusic", "swipe dx=" + (int) dx + " mode=" + mode);
                if (dx < 0) {
                    if (mode == MODE_MAIN) { setMode(MODE_LYRIC); return true; }
                    if (mode == MODE_QUEUE) { setMode(MODE_MAIN); return true; }
                } else {
                    if (mode == MODE_MAIN) { setMode(MODE_QUEUE); return true; }
                    if (mode == MODE_LYRIC) { setMode(MODE_MAIN); return true; }
                    if (mode == MODE_QUEUE) { setMode(MODE_MAIN); return true; }
                }
                break;
            }
        }
        return super.dispatchTouchEvent(e);
    }


    private void setMode(int m) {
        mode = m;
        mainPane.setVisibility(m == MODE_MAIN ? View.VISIBLE : View.GONE);
        lyricScroll.setVisibility(m == MODE_LYRIC ? View.VISIBLE : View.GONE);
        if (lyricBg != null) lyricBg.setVisibility(m == MODE_LYRIC ? View.VISIBLE : View.GONE);
        if (queueScroll != null) queueScroll.setVisibility(m == MODE_QUEUE ? View.VISIBLE : View.GONE);
        // 圆弧已废弃（改用可拖动进度条）
        if (arc != null) arc.setVisibility(View.GONE);
        if (neteaseBtn != null) neteaseBtn.setVisibility(m == MODE_LYRIC ? View.VISIBLE : View.GONE);
        if (m == MODE_LYRIC) {
            lyricScroll.setCurrentIndex(svc.lyricIndex());
            if (lyricScroll.lineCount() == 0) {
                lyricScroll.setEmptyHint(usingNetease
                        ? "网易云未找到歌词\n长按搜索" : "无站字幕\n长按搜索网易云歌词");
            }
        }
        if (m == MODE_QUEUE) {
            if (queueDirty) refreshQueue();
            scrollQueueToCurrent(true);
        }
    }

    /** 左边缘右划：面板内先回主界面，主界面再退出 */
    @Override protected void onEdgeBack() {
        if (mode != MODE_MAIN) { setMode(MODE_MAIN); return; }
        super.onEdgeBack();
    }

    @Override public void onBackPressed() {
        if (mode != MODE_MAIN) { setMode(MODE_MAIN); return; }
        super.onBackPressed();
    }

    // ------------------------------------------------------------ 队列渲染

    private void refreshQueue() {
        if (queuePane == null) return;
        queueDirty = false;
        // 标题、计数、提示、回当前、空提示共 5 个固定子视图。
        while (queuePane.getChildCount() > 5) queuePane.removeViewAt(5);
        List<Track> q = svc.snapshot();
        int cur = svc.index();
        if (queueCountTv != null) {
            queueCountTv.setText(q.isEmpty() ? "" : (q.size() + " 首 · 第 " + (cur + 1) + " 首"));
        }
        queueEmptyTv.setVisibility(q.isEmpty() ? View.VISIBLE : View.GONE);
        if (queueBackCurrentTv != null) {
            queueBackCurrentTv.setVisibility(cur >= 0 && q.size() > 5 ? View.VISIBLE : View.GONE);
        }
        for (int i = 0; i < q.size(); i++) {
            final int idx = i;
            final Track tr = q.get(i);
            boolean active = i == cur;
            boolean pending = i == pendingDeleteIdx;

            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.VERTICAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(12), dp(9), dp(10), dp(9));
            row.setMinimumHeight(dp(50));
            row.setBackground(UiKit.card(
                    pending ? 0xFF54212A : (active ? 0xFF2B171E : (i % 2 == 0 ? 0xFF171717 : 0xFF101010)),
                    dp(12)));
            row.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    if (pendingDeleteIdx == idx) {
                        pendingDeleteIdx = -1;
                        refreshQueue();
                        return;   // 取消删除，不误切歌
                    }
                    pendingDeleteIdx = -1;
                    svc.playIndex(idx);
                    setMode(MODE_MAIN);
                }
            });
            row.setOnLongClickListener(new View.OnLongClickListener() {
                @Override public boolean onLongClick(View v) {
                    if (pendingDeleteIdx == idx) {
                        pendingDeleteIdx = -1;
                        doRemoveFromQueue(idx);
                    } else {
                        pendingDeleteIdx = idx;
                        queueHintTv.setText("已选中待删除 · 再长按一次确认");
                        queueHintTv.setTextColor(0xFFFFB3BE);
                        refreshQueue();
                    }
                    return true;
                }
            });

            LinearLayout titleRow = new LinearLayout(this);
            titleRow.setOrientation(LinearLayout.HORIZONTAL);
            titleRow.setGravity(Gravity.CENTER_VERTICAL);
            TextView tv = new TextView(this);
            String title = tr.title == null || tr.title.length() == 0 ? "未知曲目" : tr.title;
            tv.setText((active ? "▶ " : "") + title);
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            tv.setTypeface(active ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
            tv.setTextColor(active ? 0xFFFB7299 : 0xEFFFFFFF);
            tv.setMaxLines(2);
            tv.setEllipsize(android.text.TextUtils.TruncateAt.END);
            tv.setLineSpacing(0, 0.94f);
            titleRow.addView(tv, new LinearLayout.LayoutParams(0, -2, 1f));

            if (cache != null && cache.hasAudio(tr.bvid)) {
                TextView b = new TextView(this);
                b.setText("✓");
                b.setTextColor(0xFF00C853);
                b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
                b.setPadding(dp(7), 0, 0, 0);
                titleRow.addView(b, new LinearLayout.LayoutParams(-2, -2));
            }
            row.addView(titleRow, new LinearLayout.LayoutParams(-1, -2));

            TextView meta = new TextView(this);
            String artist = tr.artist == null || tr.artist.length() == 0 ? "未知UP主" : tr.artist;
            meta.setText(pending ? "再长按一次移出（缓存保留）" : (artist + "   " + fmtTime(tr.durationSec)));
            meta.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
            meta.setTextColor(pending ? 0xFFFFB3BE : 0x80FFFFFF);
            meta.setMaxLines(1);
            meta.setEllipsize(android.text.TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(-1, -2);
            mlp.topMargin = dp(3);
            row.addView(meta, mlp);

            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.bottomMargin = dp(6);
            queuePane.addView(row, lp);
        }
        if (pendingDeleteIdx < 0 && queueHintTv != null) {
            queueHintTv.setText("单击播放 · 长按两次移出");
            queueHintTv.setTextColor(0x66FFFFFF);
        }
    }

    /** 打开队列或点「回到当前播放」时，让当前项落在屏幕中间，不必从头翻。 */
    private void scrollQueueToCurrent(final boolean smooth) {
        if (queueScroll == null || queueScroll.getVisibility() != View.VISIBLE) return;
        final int idx = svc.index();
        if (idx < 0) return;
        // 队列重建后布局要下一帧才完成，等它 ready 再算位置
        ui.post(new Runnable() {
            @Override public void run() {
                if (!queueScroll.isReady()) {
                    ui.postDelayed(this, 60);
                    return;
                }
                int childIdx = 5 + idx;   // 5 个固定头视图
                if (queuePane.getChildCount() <= childIdx) return;
                View target = queuePane.getChildAt(childIdx);
                // 用「目标行上方所有子视图高度之和」算偏移，不依赖 getTop()
                int offset = 0;
                for (int i = 0; i < childIdx; i++) {
                    offset += queuePane.getChildAt(i).getHeight();
                }
                int rowH = target.getHeight();
                int viewH = queueScroll.getHeight();
                int y = offset - (viewH - rowH) / 2;   // 居中
                if (smooth) queueScroll.smoothScrollToPosition(y);
                else queueScroll.scrollToPosition(y);
            }
        });
    }

    private String fmtTime(long seconds) {
        if (seconds <= 0) return "";
        return String.format("%d:%02d", seconds / 60, seconds % 60);
    }

    /** 队列内容变化（加歌/删歌）：只刷队列列表，不碰播放状态 */
    @Override public void onQueueChanged() {
        runOnUiThread(new Runnable() {
            @Override public void run() {
                queueDirty = true;
                if (mode == MODE_QUEUE) refreshQueue();
            }
        });
    }

    /** 刷新耳机状态提示条 */
    private void refreshHeadsetHint() {
        if (headsetTv == null || svc == null) return;
        // 开关关闭时不显示提示
        if (!svc.isHeadsetGateEnabled()) {
            headsetTv.setVisibility(View.GONE);
            return;
        }
        boolean has = svc.hasHeadset();
        if (has) {
            headsetTv.setVisibility(View.GONE);
        } else {
            headsetTv.setVisibility(View.VISIBLE);
            headsetTv.setText("未连接蓝牙耳机 · 播放已禁用");
            headsetTv.setTextColor(0xFFFFB3BE);
            headsetTv.setBackground(UiKit.card(0xFF3A1A20, dp(10)));
        }
    }

    /** 按当前播放模式同步右下角图标 */
    private void syncOrderIcon() {
        if (orderBtn == null || svc == null) return;
        int m = svc.playMode();
        if (m == PlaybackService.MODE_RANDOM) orderBtn.setType(IconButton.ORDER_RANDOM);
        else if (m == PlaybackService.MODE_SINGLE) orderBtn.setType(IconButton.ORDER_SINGLE);
        else orderBtn.setType(IconButton.ORDER_SEQ);
    }

    private String modeName(int m) {
        if (m == PlaybackService.MODE_RANDOM) return "随机播放";
        if (m == PlaybackService.MODE_SINGLE) return "单曲循环";
        return "顺序播放";
    }

    /** 从队列删除（不删缓存文件） */
    private void doRemoveFromQueue(int idx) {
        Track t = idx >= 0 && idx < svc.queue().size() ? svc.queue().get(idx) : null;
        svc.removeAt(idx);
        refreshQueue();
        Toast.makeText(this,
                "已移出队列" + (t != null ? "：" + t.title : "") + "（缓存保留）",
                Toast.LENGTH_SHORT).show();
    }

    // ------------------------------------------------------------ 播放回调

    @Override public void onTrackChanged(final Track t) {
        runOnUiThread(new Runnable() {
            @Override public void run() {
                if (isFinishing()) return;
                Track cur = svc.current();
                // 只接受当前曲目的回调；已切走的曲目回调和元数据通知不重置歌词。
                boolean same = (t == null && cur == null)
                        || (t != null && cur != null && t.bvid != null && t.bvid.equals(cur.bvid));
                if (!same) return;

                if (cur == null) {
                    titleTv.setText("暂无播放");
                    artistTv.setText("去首页选一首歌");
                    lyricLineTv.setText("");
                    timeTv.setText("00:00 / 00:00");
                    arc.setProgress(0f);
                    coverBg.setCover(null);
                    coverLoadingUrl = "";
                    lyricScroll.setLines(null);
                    lyricScroll.setEmptyHint("暂无歌词");
                    queueDirty = true;
                    if (mode == MODE_QUEUE) refreshQueue();
                    return;
                }
                titleTv.setText(cur.title == null ? "" : cur.title);
                artistTv.setText(cur.artist == null ? "" : cur.artist);
                // 仅在切到不同曲目时重置歌词与封面；AI 改标题时保留正在滚动的歌词。
                boolean trackChanged = coverLoadingUrl == null || !cur.bvid.equals(currentBvid);
                if (trackChanged) {
                    currentBvid = cur.bvid;
                    lyricLineTv.setText("");
                    loadCover(cur);
                    loadLyricsFor(cur);
                    // 队列面板未显示时不重建列表，切歌更流畅
                    queueDirty = true;
                } else if (cache != null && cache.hasSub(cur.bvid) && !svc.hasLyrics()) {
                    // 冷启动恢复：同一曲目但歌词还没加载
                    loadLyricsFor(cur);
                }
                // 队列面板可见时才刷新列表，否则只打标记
                if (mode == MODE_QUEUE) refreshQueue();
                else queueDirty = true;

                // last_bvid 只用于恢复，异步写，避免主线程 IO
                final String bvid = cur.bvid;
                if (!bvid.equals(lastSavedBvid)) {
                    lastSavedBvid = bvid;
                    new Thread(new Runnable() {
                        @Override public void run() {
                            Prefs.put(PlayerActivity.this, "last_bvid", bvid);
                        }
                    }, "save-last").start();
                }
            }
        });
    }

    @Override public void onStateChanged(final boolean playing, final boolean preparing) {
        runOnUiThread(new Runnable() {
            @Override public void run() {
                playBtn.setType(preparing ? IconButton.PAUSE : (playing ? IconButton.PAUSE : IconButton.PLAY));
                playBtn.setAlpha(preparing ? 0.5f : 1f);
                refreshHeadsetHint();
            }
        });
    }

    private int lastShownSec = -1;

    @Override public void onProgress(final int pos, final int dur) {
        // 主界面不可见时完全跳过 UI 更新（省电）
        if (mode != MODE_MAIN && mode != MODE_LYRIC) return;
        // 同一秒内不重复刷新文字，只更新进度条
        final int sec = pos / 1000;
        final boolean textChanged = sec != lastShownSec;
        lastShownSec = sec;

        if (textChanged) {
            runOnUiThread(new Runnable() {
                @Override public void run() {
                    timeTv.setText(fmt(pos) + " / " + fmt(dur));
                }
            });
        }
        if (seekBar != null) seekBar.setProgress(pos, dur);
        if (mode == MODE_LYRIC && lyricScroll != null) lyricScroll.tick();
    }

    @Override public void onError(final String msg) {
        runOnUiThread(new Runnable() {
            @Override public void run() { Toast.makeText(PlayerActivity.this, msg, Toast.LENGTH_SHORT).show(); }
        });
    }

    @Override public void onLyricLine(final int index) {
        runOnUiThread(new Runnable() {
            @Override public void run() {
                List<LyricLine> ls = svc.lyrics();
                if (ls != null && index >= 0 && index < ls.size()) {
                    lyricLineTv.setText(ls.get(index).text);
                    lyricScroll.setCurrentIndex(index);
                    if (mode == MODE_LYRIC) lyricScroll.tick();
                }
            }
        });
    }

    private String fmt(int ms) {
        int s = ms / 1000;
        return String.format("%02d:%02d", s / 60, s % 60);
    }

    // ------------------------------------------------------------ 封面 / 歌词

    private String currentBvid;
    private int theme = PlayerTheme.CLASSIC;
    private CircleCoverView circleCover;
    private SeekBarView seekBar;
    private FrameLayout coverWrap;
    private LinearLayout centerRow;

    private void loadCover(final Track t) {
        if (t == null || t.bvid == null) { setCoverToViews(null); return; }
        final String bvid = t.bvid;

        // 1) 内存缓存
        Bitmap hit = coverCache.get(bvid);
        if (hit != null) { setCoverToViews(hit); coverLoadingUrl = t.cover; return; }

        // 2) 磁盘缓存（离线可用）
        if (cache != null) {
            Bitmap disk = cache.loadCover(bvid, dp(240));
            if (disk != null) {
                synchronized (coverCache) { coverCache.put(bvid, disk); }
                setCoverToViews(disk);
                coverLoadingUrl = t.cover;
                return;
            }
        }

        if (t.cover == null || t.cover.length() == 0) {
            setCoverToViews(null);
            coverLoadingUrl = "";
            return;
        }

        coverLoadingUrl = t.cover;
        final String url = t.cover.startsWith("//") ? "https:" + t.cover : t.cover;
        new Thread(new Runnable() {
            @Override public void run() {
                Bitmap bm = null;
                try {
                    HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
                    c.setConnectTimeout(10000);
                    c.setReadTimeout(10000);
                    c.setRequestProperty("User-Agent", BiliApi.UA);
                    c.setRequestProperty("Referer", "https://www.bilibili.com/");
                    InputStream in = c.getInputStream();
                    // 按显示尺寸采样解码，避免加载 1080p 原图浪费内存
                    BitmapFactory.Options opts = new BitmapFactory.Options();
                    opts.inJustDecodeBounds = true;
                    BitmapFactory.decodeStream(in, null, opts);
                    in.close();

                    int target = dp(240);   // 最大显示尺寸
                    int sample = 1;
                    int maxDim = Math.max(opts.outWidth, opts.outHeight);
                    while (maxDim / sample > target * 2) sample *= 2;

                    java.net.HttpURLConnection c2 = (java.net.HttpURLConnection)
                            new URL(url).openConnection();
                    c2.setConnectTimeout(10000);
                    c2.setReadTimeout(10000);
                    c2.setRequestProperty("User-Agent", BiliApi.UA);
                    c2.setRequestProperty("Referer", "https://www.bilibili.com/");
                    InputStream in2 = c2.getInputStream();
                    BitmapFactory.Options opts2 = new BitmapFactory.Options();
                    opts2.inSampleSize = sample;
                    opts2.inPreferredConfig = Bitmap.Config.RGB_565;   // 省一半内存
                    bm = BitmapFactory.decodeStream(in2, null, opts2);
                    in2.close();
                } catch (Exception ignored) {}

                // 3) 下载成功 → 落盘，下次离线直接读
                if (bm != null && cache != null) {
                    try { cache.downloadCover(bvid, url); } catch (Exception ignored) {}
                }

                final Bitmap result = bm;
                if (result != null) synchronized (coverCache) { coverCache.put(bvid, result); }
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        Track cur = svc.current();
                        if (result != null && cur != null && bvid.equals(cur.bvid)) {
                            setCoverToViews(result);
                        }
                    }
                });
            }
        }).start();
    }

    /**
     * 判断触点是否落在进度条热区内。
     * 用相对 root 的坐标递归累加，避免窗口坐标与 Activity 坐标不一致。
     */
    private boolean hitSeekBar(float x, float y) {
        if (seekBar == null || seekBar.getVisibility() != View.VISIBLE) return false;
        if (mode != MODE_MAIN || root == null) return false;

        // 累加 seekBar 相对 root 的偏移
        float sx = 0, sy = 0;
        View v = seekBar;
        while (v != null && v != root) {
            sx += v.getLeft() - v.getScrollX();
            sy += v.getTop() - v.getScrollY();
            Object p = v.getParent();
            if (!(p instanceof View)) break;
            v = (View) p;
        }
        if (v != root) return false;   // 层级异常，保守返回 false

        int slop = dp(12);
        return x >= sx - slop && x <= sx + seekBar.getWidth() + slop
                && y >= sy - slop && y <= sy + seekBar.getHeight() + slop;
    }

    /** 同时更新背景封面与圆形封面 */
    private void setCoverToViews(Bitmap b) {
        if (coverBg != null) coverBg.setCover(b);
        if (circleCover != null) circleCover.setCover(b);
    }

    /** 默认拉 B站 CC 字幕；无则提示用网易云搜索 */
    private void loadLyricsFor(final Track t) {
        if (t == null) return;
        // 默认永远是 B站 CC 字幕：切歌时清掉任何网易云回填残留
        if (pendingNeteaseBvid != null && !pendingNeteaseBvid.equals(t.bvid)) {
            pendingNeteaseLyric = null;
            pendingNeteaseBvid = null;
        }
        ccLyrics = null;
        usingNetease = false;
        // 用轻量提示代替清空重建：避免切歌瞬间的视图抖动
        lyricScroll.showLoadingHint();
        final int requestId = ++lyricRequestId;
        final String lyricBvid = t.bvid;
        new Thread(new Runnable() {
            @Override public void run() {
                List<LyricLine> out = new ArrayList<LyricLine>();
                try {
                    // 1) 先读缓存字幕（离线可用，且不重复打网络）
                    List<BiliApi.Cue> cachedCues = cache != null ? cache.loadSub(t.bvid) : null;
                    if (cachedCues != null && !cachedCues.isEmpty()) {
                        for (BiliApi.Cue c : cachedCues) {
                            out.add(new LyricLine((long) (c.from * 1000), (long) (c.to * 1000), c.text));
                        }
                    } else {
                        // 2) 没缓存才联网取 B站 CC 字幕
                        long cid = t.cid;
                        if (cid == 0) cid = BiliApi.getCid(t.bvid);
                        List<BiliApi.SubtitleItem> subs = BiliApi.getSubtitles(t.bvid, cid);
                        android.util.Log.i("BiliMusic", "lyric: bvid=" + t.bvid + " cid=" + cid
                                + " subs=" + subs.size());
                        if (!subs.isEmpty()) {
                            List<BiliApi.Cue> cues = BiliApi.loadSubtitle(subs.get(0).url);
                            if (cache != null) cache.saveSub(t.bvid, cues);
                            for (BiliApi.Cue c : cues) {
                                out.add(new LyricLine((long) (c.from * 1000), (long) (c.to * 1000), c.text));
                            }
                        }
                    }
                } catch (Exception ignored) {}
                ccLyrics = out;
                android.util.Log.i("BiliMusic", "lyric final bvid=" + t.bvid + " lines=" + out.size());

                // B站音乐区大多没有 CC 字幕 → 自动回退网易云歌词（不需要用户手动点）
                if (out.isEmpty()) {
                    // 候选顺序：
                    //   1) AI 元数据「歌名 歌手」（最准，需置信度达标）
                    //   2) 清洗后的 B站标题
                    //   3) UP主名 / 原始标题
                    List<String> cands = new ArrayList<String>();
                    try {
                        io.github.bilimusic.cache.AiMeta am =
                                new io.github.bilimusic.cache.AiMeta(PlayerActivity.this);
                        io.github.bilimusic.cache.AiMeta.Meta mm = am.load(t.bvid);
                        if (mm != null && mm.adopted) {
                            String q = mm.searchQuery();
                            if (q != null && q.length() > 0) cands.add(q);
                        }
                    } catch (Exception ignored) {}
                    cands.add(sanitizeTitle(t.title));
                    if (t.artist != null && t.artist.length() > 0) cands.add(t.artist);
                    if (t.title != null && t.title.length() > 0) cands.add(t.title);

                    for (String cand : cands) {
                        if (cand == null || cand.trim().length() == 0) continue;
                        try {
                            List<LyricApi.Line> nl = LyricApi.fetch(cand.trim());
                            if (nl != null && !nl.isEmpty()) {
                                List<LyricLine> conv = new ArrayList<LyricLine>();
                                for (LyricApi.Line l : nl) conv.add(new LyricLine(l.timeMs, l.text));
                                out = conv;
                                // 搜到的歌词也存进 sub 缓存，下次直接用
                                if (cache != null) {
                                    List<BiliApi.Cue> cues = new ArrayList<BiliApi.Cue>();
                                    for (LyricApi.Line l : nl) {
                                        BiliApi.Cue cu = new BiliApi.Cue();
                                        cu.from = l.timeMs / 1000.0;
                                        cu.to = (l.timeMs + 3000) / 1000.0;
                                        cu.text = l.text;
                                        cues.add(cu);
                                    }
                                    cache.saveSub(t.bvid, cues);
                                }
                                break;
                            }
                        } catch (Exception ignored) {}
                    }
                }

                final List<LyricLine> fin = out;
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        // 期间已切歌或又发起了新的歌词请求 → 丢弃旧结果
                        Track cur = svc.current();
                        if (requestId != lyricRequestId || cur == null
                                || !lyricBvid.equals(cur.bvid)) return;
                        svc.setLyrics(fin);
                        lyricScroll.setLines(fin);
                        lyricScroll.setCurrentIndex(svc.lyricIndex());
                        if (fin.isEmpty()) {
                            lyricScroll.setEmptyHint("无歌词\n可点下方搜索网易云歌词");
                        }
                    }
                });
            }
        }).start();
    }

    /** B站标题噪声清洗：去掉【】/[]/清晰度/修复等，提高网易云命中率 */
    private static String sanitizeTitle(String title) {
        if (title == null) return "";
        String s = title;
        s = s.replaceAll("【[^】]*】", " ");
        s = s.replaceAll("\\[[^\\]]*\\]", " ");
        s = s.replaceAll("(?i)(4k|8k|1080p|2160p|hi-?res|无损|修复|高清|完整版|官方|mv|现场|纯享|音质)", " ");
        s = s.replaceAll("\\s+", " ").trim();
        // 去掉常见的 "歌手 - 歌名" 前的多余符号
        s = s.replaceAll("^[-—|/\\s]+", "");
        return s.length() > 0 ? s : title;
    }

    /** 供 LyricSearchActivity 回填网易云歌词（绑定 bvid，切歌即失效，保证默认走 B站字幕） */
    public static List<LyricLine> pendingNeteaseLyric;
    public static String pendingNeteaseBvid;

    @Override protected void onResume() {
        super.onResume();
        svc.refreshHeadset();
        refreshHeadsetHint();
        Track cur = svc.current();
        boolean match = pendingNeteaseLyric != null && !pendingNeteaseLyric.isEmpty()
                && cur != null && cur.bvid != null && cur.bvid.equals(pendingNeteaseBvid);
        if (match) {
            usingNetease = true;
            lyricRequestId++;   // 使仍在路上的站字幕请求失效
            svc.setLyrics(pendingNeteaseLyric);
            lyricScroll.setLines(pendingNeteaseLyric);
            lyricScroll.setCurrentIndex(svc.lyricIndex());
        }
        // 无论是否采用，回填只消费一次；下次切歌自动回到 B站字幕
        pendingNeteaseLyric = null;
        pendingNeteaseBvid = null;
    }
}
