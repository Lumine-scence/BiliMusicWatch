package io.github.bilimusic.ui;

import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;

import io.github.bilimusic.api.BiliApi;
import io.github.bilimusic.player.PlaybackService;
import io.github.bilimusic.util.Prefs;

/**
 * 启动页：恢复登录态 → 直接进播放页（开屏即「正在播放」）。
 *
 * 若当前没有播放内容，则回落到首页（否则用户会看到一个空播放器无处可去）。
 */
public class SplashActivity extends BaseActivity {

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        BiliApi.cookie = Prefs.getCookie(this);
        // 上次异常退出可能把外放音量压成 0 没恢复，这里兜底修一次
        try {
            new io.github.bilimusic.player.HeadsetGate(this).recoverIfStuckMuted();
        } catch (Exception ignored) {}
        final PlaybackService svc = PlaybackService.get();
        svc.attach(this);
        // 冷启动恢复上次队列（不自动播放，只恢复列表/位置，开屏即可见"正在播放"）
        if (svc.current() == null) svc.restoreQueue();

        new Handler().postDelayed(new Runnable() {
            @Override public void run() {
                boolean hasPlay = svc.current() != null;
                Intent i = new Intent(SplashActivity.this,
                        hasPlay ? PlayerActivity.class : HomeActivity.class);
                startActivity(i);
                finish();
            }
        }, 250);
    }
}
