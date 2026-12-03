package io.github.bilimusic.ui;

import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import io.github.bilimusic.api.BiliApi;
import io.github.bilimusic.util.Prefs;

public class SettingsActivity extends BaseActivity {
    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        ScrollView sc = new ScrollView(this);
        sc.setBackgroundColor(Color.BLACK);
        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(dp(12), dp(14), dp(12), dp(12));
        sc.addView(list, new LinearLayout.LayoutParams(-1, -2));
        setContentView(sc);

        TextView t = new TextView(this);
        t.setText("设置");
        t.setTextColor(Color.WHITE);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setGravity(Gravity.CENTER);
        list.addView(t, new LinearLayout.LayoutParams(-1, -2));

        boolean logged = Prefs.isLoggedIn(this);
        add(list, "账户", logged ? ("已登录：" + Prefs.getUserName(this) + "\nUID " + Prefs.getMid(this))
                : "未登录", logged ? new View.OnClickListener() {
            @Override public void onClick(View v) {
                Prefs.logout(SettingsActivity.this);
                BiliApi.cookie = "";
                Toast.makeText(SettingsActivity.this, "已退出登录", Toast.LENGTH_SHORT).show();
                finish();
            }
        } : new View.OnClickListener() {
            @Override public void onClick(View v) {
                startActivity(new Intent(SettingsActivity.this, LoginActivity.class));
                finish();
            }
        });

        add(list, "歌词源", "默认 B站CC字幕\n长按歌词区可搜网易云", null);

        // 播放页样式
        int theme = PlayerTheme.clamp((int) io.github.bilimusic.util.Prefs
                .getLong(this, PlayerTheme.PREF_KEY, PlayerTheme.CLASSIC));
        add(list, "播放页样式",
                "当前：" + PlayerTheme.name(theme) + "\n" + PlayerTheme.desc(theme)
                + "\n点此切换（也可长按播放页主页图标）",
                new View.OnClickListener() {
                    @Override public void onClick(View v) { pickTheme(); }
                });

        // 耳机门控开关
        boolean gateOn = io.github.bilimusic.util.Prefs
                .getLong(this, "headset_gate", 1) == 1;
        add(list, "仅耳机播放",
                gateOn ? "已开启 · 未连耳机时禁止播放且外放静音"
                       : "已关闭 · 允许外放播放",
                new View.OnClickListener() {
                    @Override public void onClick(View v) { toggleHeadsetGate(); }
                });

        // 后台保活：OPPO Watch 3 / ColorOS 杀后台激进，必须引导用户加白
        boolean ignoring = isIgnoringBattery();
        add(list, "后台保活",
                ignoring ? "已加入电池优化白名单 ✓" : "未加白 · 息屏后可能被系统杀掉\n点此申请白名单",
                new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        requestBatteryWhitelist();
                    }
                });

        add(list, "OPPO 额外设置",
                "设置 → 电池 → 应用速冻，关闭本应用\n设置 → 应用管理 → 自启动，允许本应用",
                null);

        TextView ver = new TextView(this);
        ver.setText("BiliMusic · 壳: cassette\n音源: Bilibili · 版本 3.0.41-bili");
        ver.setTextColor(0x66FFFFFF);
        ver.setTextSize(TypedValue.COMPLEX_UNIT_SP, 7);
        ver.setGravity(Gravity.CENTER);
        ver.setPadding(0, dp(16), 0, 0);
        list.addView(ver, new LinearLayout.LayoutParams(-1, -2));
    }

    /** 选择播放页样式 */
    private void pickTheme() {
        final int cur = PlayerTheme.clamp((int) io.github.bilimusic.util.Prefs
                .getLong(this, PlayerTheme.PREF_KEY, PlayerTheme.CLASSIC));
        String[] items = new String[PlayerTheme.COUNT];
        for (int i = 0; i < PlayerTheme.COUNT; i++) {
            items[i] = (i == cur ? "● " : "○ ") + PlayerTheme.name(i)
                    + " — " + PlayerTheme.desc(i);
        }
        new android.app.AlertDialog.Builder(this)
                .setTitle("播放页样式")
                .setItems(items, new android.content.DialogInterface.OnClickListener() {
                    @Override public void onClick(android.content.DialogInterface d, int which) {
                        io.github.bilimusic.util.Prefs.putLong(
                                SettingsActivity.this, PlayerTheme.PREF_KEY, which);
                        Toast.makeText(SettingsActivity.this,
                                "已切换为：" + PlayerTheme.name(which), Toast.LENGTH_SHORT).show();
                        recreate();
                    }
                })
                .show();
    }

    /** 切换耳机门控 */
    private void toggleHeadsetGate() {
        boolean cur = io.github.bilimusic.util.Prefs
                .getLong(this, "headset_gate", 1) == 1;
        boolean next = !cur;
        io.github.bilimusic.player.PlaybackService svc =
                io.github.bilimusic.player.PlaybackService.get();
        svc.attach(this);
        svc.setHeadsetGateEnabled(next);
        Toast.makeText(this,
                next ? "已开启：仅连接耳机时可播放" : "已关闭：允许外放播放",
                Toast.LENGTH_SHORT).show();
        // 重建界面刷新文案
        recreate();
    }

    /** 是否已在电池优化白名单 */
    private boolean isIgnoringBattery() {
        try {
            android.os.PowerManager pm =
                    (android.os.PowerManager) getSystemService(POWER_SERVICE);
            return pm != null && pm.isIgnoringBatteryOptimizations(getPackageName());
        } catch (Exception e) {
            return false;
        }
    }

    /** 弹系统对话框申请忽略电池优化 */
    private void requestBatteryWhitelist() {
        try {
            if (isIgnoringBattery()) {
                Toast.makeText(this, "已在白名单中", Toast.LENGTH_SHORT).show();
                return;
            }
            android.content.Intent i = new android.content.Intent(
                    android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS);
            i.setData(android.net.Uri.parse("package:" + getPackageName()));
            startActivity(i);
        } catch (Exception e) {
            // 部分 ColorOS 不支持直接申请，退回应用详情页
            try {
                android.content.Intent i = new android.content.Intent(
                        android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
                i.setData(android.net.Uri.parse("package:" + getPackageName()));
                startActivity(i);
            } catch (Exception ignored) {
                Toast.makeText(this, "请在系统设置中手动允许后台运行", Toast.LENGTH_LONG).show();
            }
        }
    }

    private int dp(float v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                getResources().getDisplayMetrics());
    }

    private void add(LinearLayout list, String title, String sub, View.OnClickListener l) {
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
        box.addView(t, new LinearLayout.LayoutParams(-1, -2));
        TextView s = new TextView(this);
        s.setText(sub);
        s.setTextColor(0x99FFFFFF);
        s.setTextSize(TypedValue.COMPLEX_UNIT_SP, 8);
        box.addView(s, new LinearLayout.LayoutParams(-1, -2));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.bottomMargin = dp(7);
        list.addView(box, lp);
    }
}
