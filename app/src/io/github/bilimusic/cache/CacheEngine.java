package io.github.bilimusic.cache;

import android.content.Context;

import io.github.bilimusic.api.BiliApi;
import io.github.bilimusic.player.Track;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 批量缓存引擎 —— 以「收藏夹」为单位，多线程并发下载。
 *
 * 特性：
 *   - 线程数可配（1~8）
 *   - 实时进度（已完成/总数、当前字节/总字节、速度）
 *   - 以 bvid 判重：已缓存跳过
 *   - 只增不删：不会动任何已有缓存文件
 */
public class CacheEngine {

    public interface Progress {
        /** @param done 已完成首数 @param total 总首数
         *  @param bytes 已下载字节 @param totalBytes 预估总字节（未知为0）
         *  @param speedBps 瞬时速度 字节/秒
         *  @param current 当前正在下载的标题 */
        void onProgress(int done, int total, long bytes, long totalBytes,
                        long speedBps, String current);
        void onFinished(int done, int failed);
    }

    private static CacheEngine inst;

    public static synchronized CacheEngine get(Context c) {
        if (inst == null) inst = new CacheEngine(c.getApplicationContext());
        return inst;
    }

    private final CacheStore store;
    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicInteger done = new AtomicInteger(0);
    private final AtomicInteger failed = new AtomicInteger(0);
    private final AtomicInteger total = new AtomicInteger(0);
    private final AtomicLong bytes = new AtomicLong(0);
    private final AtomicInteger cursor = new AtomicInteger(0);
    private final AtomicLong totalBytes = new AtomicLong(0);
    private volatile long lastBytes = 0;
    private volatile long lastTick = 0;
    private volatile long speedBps = 0;
    private volatile String currentTitle = "";
    private volatile int threads = 3;
    private List<Track> work = new ArrayList<Track>();
    private Progress listener;

    private CacheEngine(Context c) {
        store = CacheStore.get(c);
    }

    public boolean isRunning() { return running.get(); }
    public int done() { return done.get(); }
    public int failed() { return failed.get(); }
    public int total() { return total.get(); }
    public long bytes() { return bytes.get(); }
    public long speed() { return speedBps; }
    public int threads() { return threads; }

    public void setListener(Progress p) { listener = p; }

    public void setThreads(int n) {
        if (n < 1) n = 1;
        if (n > 8) n = 8;
        threads = n;
    }

    /** 计算一批曲目里还有多少没缓存 */
    public static int countPending(CacheStore s, List<Track> list) {
        int n = 0;
        for (Track t : list) if (t != null && t.bvid != null && !s.hasAudio(t.bvid)) n++;
        return n;
    }

    /**
     * 启动批量缓存。若已在跑则忽略。
     * @param list 待缓存曲目（可含已缓存的，会自动跳过）
     */
    public synchronized void start(List<Track> list) {
        // 旧任务可能因为下载异常而没复位 running，这里做一次自愈
        if (running.get() && total.get() > 0
                && done.get() + failed.get() >= total.get()) {
            running.set(false);
        }
        if (running.get()) return;
        work = new ArrayList<Track>();
        for (Track t : list) {
            if (t != null && t.bvid != null && !store.hasAudio(t.bvid)) work.add(t);
        }
        if (work.isEmpty()) {
            if (listener != null) listener.onFinished(0, 0);
            return;
        }
        done.set(0);
        failed.set(0);
        cursor.set(0);
        total.set(work.size());
        bytes.set(0);
        totalBytes.set(0);
        lastBytes = 0;
        lastTick = System.currentTimeMillis();
        speedBps = 0;
        running.set(true);

        // 进度/速度上报线程
        Thread ticker = new Thread(new Runnable() {
            @Override public void run() { tickLoop(); }
        }, "cache-ticker");
        ticker.setDaemon(true);
        ticker.start();

        // 工作线程
        for (int i = 0; i < threads; i++) {
            final int id = i;
            Thread w = new Thread(new Runnable() {
                @Override public void run() { worker(); }
            }, "cache-w" + id);
            w.setDaemon(true);
            w.start();
        }
    }

    public void stop() {
        running.set(false);
    }

    private void worker() {
        while (running.get()) {
            int i = cursor.getAndIncrement();
            if (i >= work.size()) return;
            Track t = work.get(i);
            currentTitle = t.title == null ? t.bvid : t.title;
            boolean ok = false;
            try {
                if (t.cid == 0) t.cid = BiliApi.getCid(t.bvid);
                String url = BiliApi.getAudioUrl(t.bvid, t.cid);
                if (url != null) {
                    ok = download(t.bvid, url);
                    if (ok) {
                        store.saveMeta(t.bvid, t.title, t.artist, t.cover, t.durationSec, t.cid);
                        // 顺带缓存封面，离线时播放页也能显示
                        try {
                            if (!store.hasCover(t.bvid) && t.cover != null && t.cover.length() > 0) {
                                store.downloadCover(t.bvid, t.cover);
                            }
                        } catch (Exception ignored) {}
                        try {
                            if (!store.hasSub(t.bvid)) {
                                List<BiliApi.SubtitleItem> subs =
                                        BiliApi.getSubtitles(t.bvid, t.cid);
                                if (!subs.isEmpty()) {
                                    store.saveSub(t.bvid, BiliApi.loadSubtitle(subs.get(0).url));
                                }
                            }
                        } catch (Exception ignored) {}
                    }
                }
            } catch (Exception ignored) {}
            if (ok) done.incrementAndGet(); else failed.incrementAndGet();
        }
    }

    /** 带字节统计的下载（CacheStore.downloadAudio 不回报进度，这里自己实现一份） */
    private boolean download(String bvid, String url) {
        File dst = store.audioFile(bvid);
        if (dst.exists() && dst.length() > 1024) return true;
        File part = new File(dst.getAbsolutePath() + ".part");
        HttpURLConnection c = null;
        InputStream in = null;
        OutputStream out = null;
        try {
            c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(15000);
            c.setReadTimeout(30000);
            c.setRequestProperty("User-Agent", BiliApi.UA);
            c.setRequestProperty("Referer", "https://www.bilibili.com/");
            int code = c.getResponseCode();
            if (code != 200 && code != 206) return false;
            long len = c.getContentLength();
            if (len > 0) totalBytes.addAndGet(len);
            in = c.getInputStream();
            out = new FileOutputStream(part);
            byte[] buf = new byte[32768];
            int n;
            while ((n = in.read(buf)) > 0) {
                if (!running.get()) { part.delete(); return false; }
                out.write(buf, 0, n);
                bytes.addAndGet(n);
            }
            out.flush();
            out.close();
            out = null;
            in.close();
            in = null;
            if (part.length() <= 1024) { part.delete(); return false; }
            return part.renameTo(dst);
        } catch (Exception e) {
            return false;
        } finally {
            try { if (out != null) out.close(); } catch (Exception ignored) {}
            try { if (in != null) in.close(); } catch (Exception ignored) {}
            if (c != null) c.disconnect();
        }
    }

    private void tickLoop() {
        while (running.get()) {
            try { Thread.sleep(500); } catch (InterruptedException ignored) {}
            long now = System.currentTimeMillis();
            long b = bytes.get();
            long dt = now - lastTick;
            if (dt > 0) {
                speedBps = (b - lastBytes) * 1000 / dt;
                lastBytes = b;
                lastTick = now;
            }
            if (listener != null) {
                listener.onProgress(done.get(), total.get(), b, totalBytes.get(),
                        speedBps, currentTitle);
            }
            if (done.get() + failed.get() >= total.get()) {
                running.set(false);
                if (listener != null) listener.onFinished(done.get(), failed.get());
                return;
            }
        }
    }
}
