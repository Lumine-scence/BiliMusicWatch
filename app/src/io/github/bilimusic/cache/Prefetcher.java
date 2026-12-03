package io.github.bilimusic.cache;

import android.content.Context;

import io.github.bilimusic.api.BiliApi;
import io.github.bilimusic.player.Track;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * 后台预缓存：当前在播放时，异步把队列里其他未缓存的曲目下载下来。
 *
 * 规则（用户要求）：
 *   - 绝不抢占当前播放：只在播放器处于「正在播放」时跑，且低优先级线程
 *   - 逐首串行下载，避免打满带宽影响播放
 *   - 以 bvid 判重：已缓存直接跳过
 *   - 只写缓存，不删任何东西
 */
public class Prefetcher {

    private static Prefetcher inst;

    public static synchronized Prefetcher get(Context c) {
        if (inst == null) inst = new Prefetcher(c.getApplicationContext());
        return inst;
    }

    private final CacheStore store;
    private Thread worker;
    private volatile boolean running;
    private volatile String skipBvid;
    private volatile List<Track> queueRef;

    private Prefetcher(Context c) {
        store = CacheStore.get(c);
    }

    /** 设置当前队列引用（队列变化时调用） */
    public void setQueue(List<Track> q) {
        queueRef = q;
    }

    /** 正在播放的曲目跳过，避免和播放争带宽 */
    public void setCurrent(String bvid) {
        skipBvid = bvid;
    }

    public synchronized void start() {
        if (running) return;
        // 若上次线程已自然退出，worker 引用要清掉才能重启
        running = true;
        worker = new Thread(new Runnable() {
            @Override public void run() { loop(); }
        }, "prefetch");
        worker.setPriority(Thread.MIN_PRIORITY);
        worker.setDaemon(true);
        worker.start();
    }

    public void stop() {
        running = false;
        worker = null;
    }

    public boolean isRunning() { return running; }

    private void loop() {
        while (running) {
            List<Track> q = queueRef;
            if (q == null || q.isEmpty()) {
                sleep(3000);
                continue;
            }
            List<Track> snapshot;
            synchronized (q) {
                snapshot = new ArrayList<Track>(q);
            }
            boolean didWork = false;
            for (Track t : snapshot) {
                if (!running) return;
                if (t == null || t.bvid == null) continue;
                if (t.bvid.equals(skipBvid)) continue;      // 正在播的不抢带宽
                if (store.hasAudio(t.bvid)) continue;       // 已缓存
                didWork = true;
                try {
                    if (t.cid == 0) t.cid = BiliApi.getCid(t.bvid);
                    String url = BiliApi.getAudioUrl(t.bvid, t.cid);
                    if (url != null) {
                        store.downloadAudio(t.bvid, url);
                        store.saveMeta(t.bvid, t.title, t.artist, t.cover, t.durationSec, t.cid);
                        try {
                            if (!store.hasCover(t.bvid) && t.cover != null && t.cover.length() > 0) {
                                store.downloadCover(t.bvid, t.cover);
                            }
                        } catch (Exception ignored) {}
                        // 顺带缓存字幕
                        if (!store.hasSub(t.bvid)) {
                            try {
                                List<BiliApi.SubtitleItem> subs =
                                        BiliApi.getSubtitles(t.bvid, t.cid);
                                if (!subs.isEmpty()) {
                                    store.saveSub(t.bvid, BiliApi.loadSubtitle(subs.get(0).url));
                                }
                            } catch (Exception ignored) {}
                        }
                    }
                } catch (Exception ignored) {}
                sleep(600);   // 每首之间留间隔，别把带宽吃干
            }
            if (!didWork) {
                // 队列里已经没有待缓存的歌 → 线程退出，不再空转耗电。
                // 下次 addToQueue / setQueue 会重新 start()。
                running = false;
                break;
            }
        }
    }

    private void sleep(long ms) {
        try { Thread.sleep(ms); } catch (InterruptedException ignored) {}
    }
}
