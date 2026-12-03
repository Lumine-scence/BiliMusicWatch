package io.github.bilimusic.player;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.media.MediaMetadata;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;

import io.github.bilimusic.ui.PlayerActivity;

/**
 * 系统媒体控制互通。
 *
 * 作用：把播放状态发布到 MediaSession，从而让
 *   - 蓝牙耳机/有线耳机的 播放/暂停/上一首/下一首 按键生效
 *   - 系统通知栏、锁屏、表盘的媒体控件显示并可控
 *   - Android Auto / Wear 媒体桥接识别
 *
 * 实现：MediaSession + 前台 Service（播放时常驻，暂停可保留会话）。
 * 所有控制回调都转发到 PlaybackService 单例，保证 UI 与系统控制是同一份状态。
 */
public class MediaSessionService extends Service implements PlaybackService.Listener {

    private static final String CHANNEL_ID = "biliwatch_playback";
    private static final int NOTIF_ID = 1001;

    public static MediaSession sSession;

    private PlaybackService svc;
    /** MediaSession 需要 API 21；minSdk 19 的设备上静默停用，不崩溃 */
    private boolean supported;
    private PowerManager.WakeLock wakeLock;
    /** 前台服务常驻通知 ID（与播放通知分开，避免暂停就掉出前台） */
    private static final int FG_ID = 1000;

    @Override public void onCreate() {
        super.onCreate();
        supported = Build.VERSION.SDK_INT >= 21;

        // 耳机门控与播放引擎必须在所有 API 上都初始化，
        // 不能因为 MediaSession 不可用就跳过（否则后台断连不会暂停）
        svc = PlaybackService.get();
        svc.attach(this);          // attach 内部会建 HeadsetGate 并注册广播
        svc.addListener(this);

        if (!supported) {
            // 低版本：仍然要保活，只是没有 MediaSession
            createChannel();
            startForegroundSafe();
            return;
        }

        initSession();
        createChannel();
        acquireWakeLock();
        startForegroundSafe();
    }

    /** 前台服务：OPPO Watch 3 / ColorOS 杀后台激进，必须前台才能稳定播放 */
    private void startForegroundSafe() {
        try {
            Notification.Builder b = Build.VERSION.SDK_INT >= 26
                    ? new Notification.Builder(this, CHANNEL_ID)
                    : new Notification.Builder(this);
            b.setContentTitle("BiliMusic")
             .setContentText("正在后台播放")
             .setSmallIcon(android.R.drawable.ic_media_play)
             .setOngoing(true)
             .setShowWhen(false)
             .setVisibility(Notification.VISIBILITY_PUBLIC);
            Intent i = new Intent(this, PlayerActivity.class);
            i.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
            int pf = PendingIntent.FLAG_UPDATE_CURRENT;
            if (Build.VERSION.SDK_INT >= 23) pf |= PendingIntent.FLAG_IMMUTABLE;
            b.setContentIntent(PendingIntent.getActivity(this, 0, i, pf));

            if (Build.VERSION.SDK_INT >= 29) {
                // Android 10+ 必须声明类型
                startForeground(FG_ID, b.build(),
                        android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
            } else {
                startForeground(FG_ID, b.build());
            }
        } catch (Exception ignored) {}
    }

    /** 播放期间持有唤醒锁，避免手表息屏后 CPU 休眠断流 */
    private void acquireWakeLock() {
        try {
            PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
            if (pm == null) return;
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "BiliMusic:playback");
            wakeLock.setReferenceCounted(false);
        } catch (Exception ignored) {}
    }

    private void updateWakeLock(boolean playing) {
        try {
            if (wakeLock == null) return;
            if (playing && !wakeLock.isHeld()) {
                wakeLock.acquire(3 * 60 * 60 * 1000L);   // 最长 3 小时，防泄漏
            } else if (!playing && wakeLock.isHeld()) {
                wakeLock.release();
            }
        } catch (Exception ignored) {}
    }

    private void initSession() {
        if (sSession != null) return;
        sSession = new MediaSession(this, "BiliMusic");
        sSession.setFlags(MediaSession.FLAG_HANDLES_MEDIA_BUTTONS
                | MediaSession.FLAG_HANDLES_TRANSPORT_CONTROLS);

        sSession.setCallback(new MediaSession.Callback() {
            @Override public void onPlay() { svc.play(); publish(); }

            @Override public void onPause() { svc.pause(); publish(); }

            @Override public void onStop() { svc.pause(); publish(); }

            @Override public void onSkipToNext() { svc.next(); publish(); }

            @Override public void onSkipToPrevious() { svc.prev(); publish(); }

            @Override public void onSeekTo(long pos) { svc.seek((int) pos); publish(); }

            @Override public void onFastForward() { svc.next(); publish(); }

            @Override public void onRewind() { svc.prev(); publish(); }
        });

        sSession.setActive(true);
        publish();
    }

    private void createChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                NotificationChannel ch = new NotificationChannel(
                        CHANNEL_ID, "播放控制", NotificationManager.IMPORTANCE_LOW);
                ch.setShowBadge(false);
                ch.setSound(null, null);
                nm.createNotificationChannel(ch);
            }
        }
    }

    /** 把当前播放状态同步到 MediaSession（系统控件/耳机键据此显示与响应） */
    private void publish() {
        if (sSession == null) return;
        Track t = svc.current();
        boolean playing = svc.isPlaying();
        int pos = svc.position();
        int dur = svc.duration();

        MediaMetadata.Builder md = new MediaMetadata.Builder();
        if (t != null) {
            md.putString(MediaMetadata.METADATA_KEY_TITLE, t.title == null ? "" : t.title);
            md.putString(MediaMetadata.METADATA_KEY_ARTIST, t.artist == null ? "" : t.artist);
            md.putString(MediaMetadata.METADATA_KEY_ALBUM, "BiliMusic");
            md.putLong(MediaMetadata.METADATA_KEY_DURATION, Math.max(dur, 0));
        } else {
            md.putString(MediaMetadata.METADATA_KEY_TITLE, "未在播放");
        }
        sSession.setMetadata(md.build());

        long actions = PlaybackState.ACTION_PLAY
                | PlaybackState.ACTION_PAUSE
                | PlaybackState.ACTION_PLAY_PAUSE
                | PlaybackState.ACTION_STOP
                | PlaybackState.ACTION_SKIP_TO_NEXT
                | PlaybackState.ACTION_SKIP_TO_PREVIOUS
                | PlaybackState.ACTION_SEEK_TO;

        PlaybackState.Builder pb = new PlaybackState.Builder()
                .setActions(actions)
                .setState(playing ? PlaybackState.STATE_PLAYING : PlaybackState.STATE_PAUSED,
                        pos, playing ? 1.0f : 0f);
        sSession.setPlaybackState(pb.build());

        updateNotification(t, playing);
    }

    private void updateNotification(Track t, boolean playing) {
        // 暂停/无曲目时不占通知栏，手表屏幕很宝贵
        if (t == null || !playing) {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) nm.cancel(NOTIF_ID);
            return;
        }
        try {
            Intent i = new Intent(this, PlayerActivity.class);
            i.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
            PendingIntent pi = PendingIntent.getActivity(this, 0, i,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

            Notification.Builder b = Build.VERSION.SDK_INT >= 26
                    ? new Notification.Builder(this, CHANNEL_ID)
                    : new Notification.Builder(this);

            b.setContentTitle(t == null ? "未在播放" : (t.title == null ? "" : t.title))
             .setContentText(t == null ? "" : (t.artist == null ? "" : t.artist))
             .setSmallIcon(android.R.drawable.ic_media_play)
             .setContentIntent(pi)
             .setOngoing(playing)
             .setShowWhen(false)
             .setVisibility(Notification.VISIBILITY_PUBLIC);

            // 通知栏直接上一首/暂停/下一首，不必进 App
            b.addAction(android.R.drawable.ic_media_previous, "上一首",
                    mediaAction(PlaybackService.Cmd.PREV));
            b.addAction(android.R.drawable.ic_media_pause, "暂停",
                    mediaAction(PlaybackService.Cmd.TOGGLE));
            b.addAction(android.R.drawable.ic_media_next, "下一首",
                    mediaAction(PlaybackService.Cmd.NEXT));

            // 用 MediaStyle 让系统识别为媒体通知（耳机键才会路由过来）
            Notification.MediaStyle style = new Notification.MediaStyle()
                    .setMediaSession(sSession.getSessionToken())
                    .setShowActionsInCompactView(0, 1, 2);
            b.setStyle(style);

            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) nm.notify(NOTIF_ID, b.build());
        } catch (Exception ignored) {}
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        // 无论 API 版本，重启后都要重新拉起播放引擎与耳机监控
        if (svc == null) {
            svc = PlaybackService.get();
            svc.attach(this);
            svc.addListener(this);
        } else {
            svc.refreshHeadset();
        }
        startForegroundSafe();
        if (supported && sSession == null) initSession();
        return START_STICKY;
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public void onDestroy() {
        if (svc != null) svc.removeListener(this);
        if (!supported) { super.onDestroy(); return; }
        if (sSession != null) {
            sSession.setActive(false);
            sSession.release();
            sSession = null;
        }
        try {
            if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        } catch (Exception ignored) {}
        try {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) { nm.cancel(NOTIF_ID); nm.cancel(FG_ID); }
        } catch (Exception ignored) {}
        try { stopForeground(true); } catch (Exception ignored) {}
        super.onDestroy();
    }

    // ---------------------------------------------------------------- 播放回调

    private PendingIntent mediaAction(final int cmd) {
        PendingIntent pi = MediaButtonReceiver.pending(this, cmd);
        return pi;
    }

    @Override public void onTrackChanged(Track t) { if (supported) publish(); }
    @Override public void onStateChanged(boolean playing, boolean preparing) {
        updateWakeLock(playing);
        if (playing && svc != null) svc.refreshHeadset();
        if (supported) publish();
    }
    @Override public void onProgress(int posMs, int durMs) { /* 不必每 500ms 刷新通知 */ }
    @Override public void onError(String msg) {}
    @Override public void onLyricLine(int index) {}
}
