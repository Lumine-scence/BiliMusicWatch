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
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import io.github.bilimusic.api.BiliApi;
import io.github.bilimusic.player.PlaybackService;
import io.github.bilimusic.util.Prefs;

/**
 * 首页：登录态 + 入口（搜索 / 歌单=收藏夹 / 正在播放 / 设置）
 * 对应 cassette 的 LibraryView 列表式导航。
 */
public class HomeActivity extends BaseActivity {

    private LinearLayout list;
    private TextView headerTv;
    private final Handler ui = new Handler(Looper.getMainLooper());

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        BiliApi.cookie = Prefs.getCookie(this);

        ScrollView sc = new ScrollView(this);
        sc.setBackgroundColor(Color.BLACK);
        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(dp(12), dp(14), dp(12), dp(12));
        sc.addView(list, new ViewGroup.LayoutParams(-1, -2));
        setContentView(sc);
        buildList();
    }

    @Override protected void onResume() {
        super.onResume();
        BiliApi.cookie = Prefs.getCookie(this);
        buildList();
    }

    private int dp(float v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                getResources().getDisplayMetrics());
    }

    private void buildList() {
        list.removeAllViews();

        TextView title = new TextView(this);
        title.setText("BiliMusic");
        title.setTextColor(Color.WHITE);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setGravity(Gravity.CENTER);
        list.addView(title, new LinearLayout.LayoutParams(-1, -2));

        headerTv = new TextView(this);
        headerTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        headerTv.setGravity(Gravity.CENTER);
        headerTv.setPadding(0, dp(2), 0, dp(10));
        boolean logged = Prefs.isLoggedIn(this);
        headerTv.setText(logged ? ("已登录 " + Prefs.getUserName(this)) : "未登录 · 点此登录 B站");
        headerTv.setTextColor(logged ? 0xFF00C853 : 0xFFFB7299);
        headerTv.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                startActivity(new Intent(HomeActivity.this, LoginActivity.class));
            }
        });
        list.addView(headerTv, new LinearLayout.LayoutParams(-1, -2));

        addItem("搜索", "搜 B站 视频音轨", new View.OnClickListener() {
            @Override public void onClick(View v) {
                startActivity(new Intent(HomeActivity.this, SearchActivity.class));
            }
        });

        addItem("歌单", "B站账户收藏夹", new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (!Prefs.isLoggedIn(HomeActivity.this)) {
                    Toast.makeText(HomeActivity.this, "请先登录 B站", Toast.LENGTH_SHORT).show();
                    startActivity(new Intent(HomeActivity.this, LoginActivity.class));
                    return;
                }
                startActivity(new Intent(HomeActivity.this, FavFolderActivity.class));
            }
        });

        addItem("正在播放", "回到播放页", new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (PlaybackService.get().current() == null) {
                    Toast.makeText(HomeActivity.this, "当前无播放", Toast.LENGTH_SHORT).show();
                    return;
                }
                startActivity(new Intent(HomeActivity.this, PlayerActivity.class));
            }
        });

        addItem("AI 识别", "识别歌名歌手 / 批量搜歌词", new View.OnClickListener() {
            @Override public void onClick(View v) {
                startActivity(new Intent(HomeActivity.this, MetaActivity.class));
            }
        });

        addItem("缓存", "按收藏夹批量下载", new View.OnClickListener() {
            @Override public void onClick(View v) {
                startActivity(new Intent(HomeActivity.this, CacheActivity.class));
            }
        });

        addItem("设置", "账户 / 歌词源", new View.OnClickListener() {
            @Override public void onClick(View v) {
                startActivity(new Intent(HomeActivity.this, SettingsActivity.class));
            }
        });
    }

    private void addItem(String title, String sub, View.OnClickListener l) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER_VERTICAL);
        box.setMinimumHeight(dp(56));
        box.setPadding(dp(14), dp(10), dp(14), dp(10));
        box.setBackground(UiKit.card(0xFF171717, dp(13)));
        box.setOnClickListener(l);

        TextView t = new TextView(this);
        t.setText(title);
        t.setTextColor(Color.WHITE);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        box.addView(t, new LinearLayout.LayoutParams(-1, -2));

        TextView s = new TextView(this);
        s.setText(sub);
        s.setTextColor(0x99FFFFFF);
        s.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        s.setMaxLines(1);
        s.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(-1, -2);
        slp.topMargin = dp(2);
        box.addView(s, slp);

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.bottomMargin = dp(7);
        list.addView(box, lp);
    }
}
