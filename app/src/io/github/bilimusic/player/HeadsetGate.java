package io.github.bilimusic.player;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothHeadset;
import android.bluetooth.BluetoothProfile;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.media.AudioManager;
import android.os.Build;

import java.util.List;

/**
 * 耳机门控：只有蓝牙耳机连接时才允许出声。
 *
 * 三个职责：
 *   1. 检测蓝牙耳机（A2DP / HEADSET）是否已连接
 *   2. 断连时回调 onHeadsetLost()，由播放器立即暂停
 *   3. 冗余兜底：无耳机时把「外放音量」压到 0（不动蓝牙耳机音量，
 *      系统里两者是独立流；这里只操作 STREAM_MUSIC 的外放通道）
 *
 * 为什么还要压外放音量：
 *   万一暂停没及时生效（例如蓝牙栈回调延迟、或某些 ROM 不断开音频路由），
 *   至少不会从手表喇叭漏音。
 */
public class HeadsetGate {

    public interface Listener {
        /** 耳机连接状态变化 */
        void onHeadsetChanged(boolean connected);
    }

    private final Context ctx;
    private final AudioManager am;
    private Listener listener;

    private boolean connected = false;
    private boolean registered = false;
    /** 压外放音量前的原始值，恢复时用 */
    private int savedMusicVolume = -1;
    private boolean muted = false;

    private final BroadcastReceiver receiver = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            String a = i.getAction();
            if (a == null) return;
            if (a.equals(BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED)
                    || a.equals(BluetoothAdapter.ACTION_CONNECTION_STATE_CHANGED)
                    || a.equals(BluetoothAdapter.ACTION_STATE_CHANGED)
                    || a.equals(AudioManager.ACTION_AUDIO_BECOMING_NOISY)
                    || a.equals(BluetoothDevice.ACTION_ACL_DISCONNECTED)
                    || a.equals(BluetoothDevice.ACTION_ACL_CONNECTED)) {
                refresh();
            }
        }
    };

    public HeadsetGate(Context c) {
        ctx = c.getApplicationContext();
        am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
    }

    public void setListener(Listener l) { listener = l; }

    private android.os.Handler pollHandler;
    private Runnable pollTask;
    /** 轮询间隔：广播在部分 ROM 上不触发，靠这个兜底 */
    /** 播放中轮询间隔（断连要快速响应） */
    private static final long POLL_PLAYING_MS = 3000;
    /** 暂停时轮询间隔（省电） */
    private static final long POLL_IDLE_MS = 15000;
    private volatile boolean playing = false;

    public void start() {
        if (registered) return;
        IntentFilter f = new IntentFilter();
        f.addAction(BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED);
        f.addAction(BluetoothAdapter.ACTION_CONNECTION_STATE_CHANGED);
        f.addAction(BluetoothAdapter.ACTION_STATE_CHANGED);
        f.addAction(AudioManager.ACTION_AUDIO_BECOMING_NOISY);
        f.addAction(BluetoothDevice.ACTION_ACL_CONNECTED);
        f.addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED);
        try {
            ctx.registerReceiver(receiver, f);
            registered = true;
        } catch (Exception ignored) {}
        startPolling();
        refresh();
    }

    /** 通知当前是否在播放，用于调整轮询频率 */
    public void setPlaying(boolean p) { playing = p; }

    /** 定时轮询耳机状态（广播不可靠时的兜底，按播放状态自适应频率） */
    private void startPolling() {
        if (pollHandler != null) return;
        pollHandler = new android.os.Handler(android.os.Looper.getMainLooper());
        pollTask = new Runnable() {
            @Override public void run() {
                if (!registered) return;
                try {
                    refresh();
                } catch (Exception ignored) {}
                if (pollHandler != null) {
                    long delay = playing ? POLL_PLAYING_MS : POLL_IDLE_MS;
                    pollHandler.postDelayed(this, delay);
                }
            }
        };
        pollHandler.postDelayed(pollTask, POLL_PLAYING_MS);
    }

    private void stopPolling() {
        if (pollHandler != null) {
            pollHandler.removeCallbacksAndMessages(null);
            pollHandler = null;
            pollTask = null;
        }
    }

    public void stop() {
        stopPolling();
        if (registered) {
            try { ctx.unregisterReceiver(receiver); } catch (Exception ignored) {}
            registered = false;
        }
        restoreVolume();
    }

    public boolean isConnected() { return connected; }

    /** 重新检测耳机状态并同步音量策略 */
    public synchronized void refresh() {
        lastDetectTs = System.currentTimeMillis();
        boolean now = detectBluetoothAudio();
        boolean changed = (now != connected);
        connected = now;
        if (connected) {
            restoreVolume();
        } else {
            muteSpeaker();
        }
        // 断连时即使 changed=false 也要通知一次（防广播丢失导致漏暂停）
        if (listener != null && (changed || !connected)) {
            listener.onHeadsetChanged(connected);
        }
    }

    /**
     * 检测是否有蓝牙音频设备连接。
     *
     * 三层判断，任一为真即认为有耳机：
     *   1. A2DP 已连接的设备列表
     *   2. HEADSET profile 已连接
     *   3. 系统音频路由是否指向蓝牙
     */
    private boolean detectBluetoothAudio() {
        // 1. A2DP
        try {
            BluetoothAdapter ba = BluetoothAdapter.getDefaultAdapter();
            if (ba == null || !ba.isEnabled()) return false;
            if (ba.getProfileConnectionState(BluetoothProfile.A2DP)
                    == BluetoothProfile.STATE_CONNECTED) return true;
            if (ba.getProfileConnectionState(BluetoothProfile.HEADSET)
                    == BluetoothProfile.STATE_CONNECTED) return true;
        } catch (Exception ignored) {}

        // 2. 系统是否把媒体音频路由到蓝牙
        try {
            if (Build.VERSION.SDK_INT >= 23 && am != null) {
                android.media.AudioDeviceInfo[] devs = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS);
                if (devs != null) {
                    for (android.media.AudioDeviceInfo d : devs) {
                        int t = d.getType();
                        if (t == android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP
                                || t == android.media.AudioDeviceInfo.TYPE_BLUETOOTH_SCO
                                || t == android.media.AudioDeviceInfo.TYPE_USB_HEADSET
                                || t == android.media.AudioDeviceInfo.TYPE_WIRED_HEADPHONES
                                || t == android.media.AudioDeviceInfo.TYPE_WIRED_HEADSET) {
                            return true;
                        }
                    }
                }
            }
        } catch (Exception ignored) {}
        return false;
    }

    private static final String PREF_SAVED_VOL = "saved_music_vol";
    private static final String PREF_MUTED = "speaker_muted";

    /** 无耳机：把外放媒体音量压到 0（记住原值，并持久化防被杀后丢失） */
    private synchronized void muteSpeaker() {
        if (am == null || muted) return;
        try {
            int cur = am.getStreamVolume(AudioManager.STREAM_MUSIC);
            if (cur > 0) {
                savedMusicVolume = cur;
                io.github.bilimusic.util.Prefs.putLong(ctx, PREF_SAVED_VOL, cur);
            }
            am.setStreamVolume(AudioManager.STREAM_MUSIC, 0, 0);
            muted = true;
            io.github.bilimusic.util.Prefs.putLong(ctx, PREF_MUTED, 1);
        } catch (Exception ignored) {}
    }

    /** 有耳机：恢复之前记住的外放音量 */
    private synchronized void restoreVolume() {
        if (am == null) return;
        // 内存里没标记也要检查持久化标记（上次被杀时没恢复）
        boolean wasMuted = muted
                || io.github.bilimusic.util.Prefs.getLong(ctx, PREF_MUTED, 0) == 1;
        if (!wasMuted) return;
        try {
            int target = savedMusicVolume > 0 ? savedMusicVolume
                    : (int) io.github.bilimusic.util.Prefs.getLong(ctx, PREF_SAVED_VOL, 0);
            if (target <= 0) target = Math.max(1, am.getStreamMaxVolume(AudioManager.STREAM_MUSIC) / 2);
            am.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0);
            muted = false;
            savedMusicVolume = -1;
            io.github.bilimusic.util.Prefs.putLong(ctx, PREF_MUTED, 0);
        } catch (Exception ignored) {}
    }

    /** App 启动时调用：上次异常退出留下的静音要恢复 */
    public synchronized void recoverIfStuckMuted() {
        if (am == null) return;
        try {
            if (io.github.bilimusic.util.Prefs.getLong(ctx, PREF_MUTED, 0) == 1) {
                restoreVolume();
            }
        } catch (Exception ignored) {}
    }

    private long lastDetectTs = 0;
    private static final long DETECT_CACHE_MS = 1200;

    /** 播放前调用：返回 false 表示不该出声（带缓存，避免频繁查询蓝牙栈） */
    public synchronized boolean canPlay() {
        long now = System.currentTimeMillis();
        if (now - lastDetectTs > DETECT_CACHE_MS) refresh();
        return connected;
    }
}
