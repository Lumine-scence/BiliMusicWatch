package io.github.bilimusic.player;

import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.view.KeyEvent;

/**
 * 媒体按键 / 通知栏按钮入口。
 *
 * 为什么需要它：
 *   - 通知栏的 PendingIntent 不能直接持有 Service 实例，必须落到一个可导出的接收器
 *   - App 被系统回收后，耳机按键仍能通过 MEDIA_BUTTON 广播把播放拉起来
 *
 * 全部命令只转发给 PlaybackService 单例，不自己维护状态。
 */
public class MediaButtonReceiver extends BroadcastReceiver {

    @Override public void onReceive(Context context, Intent intent) {
        if (intent == null) return;
        String action = intent.getAction();

        // 系统媒体按键（API 21 以下或会话未激活时走这里）
        if (Intent.ACTION_MEDIA_BUTTON.equals(action)) {
            KeyEvent ke = intent.getParcelableExtra(Intent.EXTRA_KEY_EVENT);
            if (ke == null || ke.getAction() != KeyEvent.ACTION_DOWN) return;
            PlaybackService svc = PlaybackService.get();
            svc.attach(context);
            switch (ke.getKeyCode()) {
                case KeyEvent.KEYCODE_MEDIA_PLAY:
                case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE: svc.toggle(); break;
                case KeyEvent.KEYCODE_MEDIA_PAUSE: svc.pause(); break;
                case KeyEvent.KEYCODE_MEDIA_NEXT: svc.next(); break;
                case KeyEvent.KEYCODE_MEDIA_PREVIOUS: svc.prev(); break;
                default: break;
            }
            return;
        }

        // 通知栏自定义按钮
        int cmd = intent.getIntExtra("cmd", -1);
        if (cmd < 0) return;
        PlaybackService svc = PlaybackService.get();
        svc.attach(context);
        switch (cmd) {
            case PlaybackService.Cmd.PREV: svc.prev(); break;
            case PlaybackService.Cmd.TOGGLE: svc.toggle(); break;
            case PlaybackService.Cmd.NEXT: svc.next(); break;
            default: break;
        }
    }

    /** 构造通知栏按钮用的 PendingIntent */
    public static PendingIntent pending(Context c, int cmd) {
        Intent i = new Intent(c.getApplicationContext(), MediaButtonReceiver.class);
        i.setAction("io.github.bilimusic.MEDIA_CMD");
        i.putExtra("cmd", cmd);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (android.os.Build.VERSION.SDK_INT >= 23) flags |= PendingIntent.FLAG_IMMUTABLE;
        return PendingIntent.getBroadcast(c, cmd, i, flags);
    }
}
