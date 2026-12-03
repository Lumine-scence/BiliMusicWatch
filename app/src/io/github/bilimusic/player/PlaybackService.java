package io.github.bilimusic.player;

import android.media.AudioManager;
import android.util.Log;
import android.media.MediaPlayer;
import android.os.Handler;
import android.os.Looper;

import io.github.bilimusic.api.BiliApi;
import io.github.bilimusic.cache.CacheStore;
import io.github.bilimusic.cache.Prefetcher;

import java.util.ArrayList;
import java.util.List;

/**
 * 全局播放引擎：单例，MediaPlayer 流式播放 B站音轨。
 * 队列 + 状态 + 进度回调都集中在这里，Activity 只做展示。
 */
public class PlaybackService {

    private static final String TAG = "BiliMusic";

    /** 通知栏/媒体按钮命令 */
    public static final class Cmd {
        public static final int PREV = 1, TOGGLE = 2, NEXT = 3;
    }

    public interface Listener {
        void onTrackChanged(Track t);
        void onStateChanged(boolean playing, boolean preparing);
        void onProgress(int posMs, int durMs);
        void onError(String msg);
        void onLyricLine(int index);
    }

    private static PlaybackService sInst;

    public static synchronized PlaybackService get() {
        if (sInst == null) sInst = new PlaybackService();
        return sInst;
    }

    private final MediaPlayer mp = new MediaPlayer();
    /** 给 MediaPlayer 的 setDataSource 用，attach() 时由 Activity 注入 */
    private android.content.Context ctxRef;
    private CacheStore cache;
    private Prefetcher prefetcher;
    private final StreamProxy proxy = new StreamProxy();
    private HeadsetGate headset;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final List<Track> queue = new ArrayList<Track>();
    private final List<Listener> listeners = new ArrayList<Listener>();
    private int index = -1;
    private boolean preparing = false;
    private boolean released = false;
    private List<LyricLine> lyrics = new ArrayList<LyricLine>();
    private int lastLyricIdx = -1;
    private int durMs = 0, posMs = 0;
    /** 加载代次：每次切歌 +1，异步结果只有代次匹配才允许落到 MediaPlayer */
    private volatile int loadGeneration = 0;

    /** 播放顺序：0=顺序 1=随机 2=单曲 */
    public static final int MODE_SEQ = 0, MODE_RANDOM = 1, MODE_SINGLE = 2;
    private int playMode = MODE_SEQ;
    private final java.util.Random rnd = new java.util.Random();
    /**
     * 随机播放历史（浏览器式）：记录走过的下标序列 + 当前游标。
     *
     * 关键点：prev 只移动游标，不删除记录。
     * 所以 prev 之后 next 能沿原路返回，形成可双向穿梭的历史链：
     *   A → C → D → A
     *   prev: A → D → C → A
     *   next: A → C → D → A
     */
    private final java.util.ArrayList<Integer> randomHistory = new java.util.ArrayList<Integer>();
    private int randomCursor = -1;
    private static final int RANDOM_HISTORY_MAX = 200;
    /** 进度回调间隔：500ms 对 UI 够用，1000ms 更省电 */
    private static final long TICK_MS = 800;
    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (released) return;
            pollProgress();
            ui.postDelayed(this, TICK_MS);
        }
    };

    private PlaybackService() {
        mp.setAudioStreamType(AudioManager.STREAM_MUSIC);
        mp.setOnPreparedListener(new MediaPlayer.OnPreparedListener() {
            @Override public void onPrepared(MediaPlayer m) {
                preparing = false;
                durMs = m.getDuration();
                m.start();
                fireState();
                ui.removeCallbacks(tick);
                ui.post(tick);
            }
        });
        mp.setOnCompletionListener(new MediaPlayer.OnCompletionListener() {
            @Override public void onCompletion(MediaPlayer m) {
                if (playMode == MODE_SINGLE) {
                    // 单曲循环：重播当前
                    try { m.seekTo(0); m.start(); fireState(); } catch (Exception ignored) {}
                } else if (playMode == MODE_RANDOM) {
                    playRandomNext();
                } else {
                    next();
                }
            }
        });
        mp.setOnErrorListener(new MediaPlayer.OnErrorListener() {
            @Override public boolean onError(MediaPlayer m, int what, int extra) {
                preparing = false;
                int gen = errorGen;
                Log.e(TAG, "MediaPlayer error what=" + what + " extra=" + extra
                        + " gen=" + gen + " playingCached=" + playingCached);
                // 旧代次的错误（已切歌）直接忽略，避免干扰当前播放
                if (gen != loadGeneration) return true;

                // 本地缓存文件损坏 → 标记为 bad，改用网络流重试
                if (playingCached && current() != null) {
                    String bvid = current().bvid;
                    if (cache != null) cache.markBad(bvid);
                    if (current() != null) current().audioUrl = null;
                    playingCached = false;
                    fireError("缓存文件损坏，正在重新获取");
                    retryCurrent(gen);
                    return true;
                }

                // 网络流失败 → 重新解析直链重试一次（B站直链会过期）
                if (retryCount < 1) {
                    retryCount++;
                    if (current() != null) current().audioUrl = null;
                    fireError("播放中断，正在重试");
                    retryCurrent(gen);
                    return true;
                }

                retryCount = 0;
                fireError("播放出错 (" + what + "/" + extra + ")");
                fireState();
                return true;
            }
        });
    }

    /** 记录本次加载对应的代次，供错误回调判断是否过期 */
    private volatile int errorGen = 0;
    private volatile boolean playingCached = false;
    private int retryCount = 0;

    /** 用当前曲目重新加载一次（不改变队列位置） */
    private void retryCurrent(int gen) {
        final Track t = current();
        if (t == null) return;
        ui.postDelayed(new Runnable() {
            @Override public void run() {
                if (isStale(gen)) return;
                loadTrack(t, gen);
            }
        }, 600);
    }

    // ------------------------------------------------------------ 监听

    public void attach(android.content.Context c) {
        if (c != null) {
            ctxRef = c.getApplicationContext();
            cache = CacheStore.get(ctxRef);
            prefetcher = Prefetcher.get(ctxRef);
            if (headset == null) {
                headset = new HeadsetGate(ctxRef);
                headset.setListener(new HeadsetGate.Listener() {
                    @Override public void onHeadsetChanged(boolean connected) {
                        if (!isHeadsetGateEnabled()) return;
                        // 耳机拔掉/断开 → 立刻暂停，避免外放漏音
                        if (!connected) {
                            if (isPlaying() || preparing) {
                                pause();
                                fireError("耳机已断开，已暂停");
                            }
                        }
                    }
                });
                headset.start();
            }
            playMode = (int) io.github.bilimusic.util.Prefs.getLong(ctxRef, "play_mode", MODE_SEQ);
            if (playMode < MODE_SEQ || playMode > MODE_SINGLE) playMode = MODE_SEQ;
            // 启动系统媒体控制服务（耳机键 / 通知栏 / 锁屏控件）
            try {
                ctxRef.startService(new android.content.Intent(ctxRef,
                        io.github.bilimusic.player.MediaSessionService.class));
            } catch (Exception ignored) {}
        }
    }

    public void addListener(Listener l) { if (!listeners.contains(l)) listeners.add(l); }
    public void removeListener(Listener l) { listeners.remove(l); }

    private void fireState() {
        boolean p = isPlaying();
        if (headset != null) headset.setPlaying(p);
        for (int i = listeners.size() - 1; i >= 0; i--) {
            if (i < listeners.size()) listeners.get(i).onStateChanged(p, preparing);
        }
    }
    private void fireTrack() {
        Track cur = current();
        for (int i = listeners.size() - 1; i >= 0; i--) {
            if (i < listeners.size()) listeners.get(i).onTrackChanged(cur);
        }
    }
    private void fireError(String s) {
        for (Listener l : new ArrayList<Listener>(listeners)) l.onError(s);
    }
    private void fireLyric(int i) {
        for (Listener l : new ArrayList<Listener>(listeners)) l.onLyricLine(i);
    }

    // ------------------------------------------------------------ 队列

    public void setQueue(List<Track> list, int startIndex) {
        queue.clear();
        if (list != null) queue.addAll(list);
        if (queue.isEmpty()) {
            loadGeneration++;
            index = -1;
            lyrics = new ArrayList<LyricLine>();
            try { mp.reset(); } catch (Exception ignored) {}
            preparing = false;
            durMs = 0; posMs = 0;
            ui.removeCallbacks(tick);
            fireTrack();
            fireState();
            return;
        }
        if (startIndex < 0 || startIndex >= queue.size()) startIndex = 0;
        playIndex(startIndex);
        if (prefetcher != null) {
            prefetcher.setQueue(queue);
            prefetcher.start();
        }
    }

    public void addToQueue(List<Track> list) {
        if (list == null || list.isEmpty()) return;
        int before = queue.size();
        queue.addAll(list);
        Log.i(TAG, "addToQueue: " + before + " -> " + queue.size()
                + " index=" + index + " (追加到末尾，不切歌)");
        // 队列变长后要通知预缓存线程去下新进来的歌
        if (prefetcher != null) {
            prefetcher.setQueue(queue);
            prefetcher.start();
        }
        persistQueue();
        notifyQueueChanged();
    }

    /**
     * 插到「当前播放曲目的下一首」位置。
     *
     * @return 插入后的下标；队列为空时返回 0
     */
    public int insertAfterCurrent(List<Track> list) {
        if (list == null || list.isEmpty()) return index;
        int at;
        if (queue.isEmpty() || index < 0) {
            at = 0;
        } else {
            at = index + 1;
        }
        queue.addAll(at, list);
        Log.i(TAG, "insertAfterCurrent: at=" + at + " size=" + queue.size()
                + " index=" + index);
        if (prefetcher != null) {
            prefetcher.setQueue(queue);
            prefetcher.start();
        }
        persistQueue();
        notifyQueueChanged();
        return at;
    }

    public int playMode() { return playMode; }

    public void setPlayMode(int m) {
        if (m < MODE_SEQ || m > MODE_SINGLE) m = MODE_SEQ;
        if (m != playMode) {
            randomHistory.clear();
            randomCursor = -1;
        }
        playMode = m;
        // 切到随机模式时，把当前曲目登记为历史起点
        if (m == MODE_RANDOM && index >= 0) seedRandomHistory(index);
        persistQueue();
        fireTrack();
    }

    /** 循环切换：顺序 → 随机 → 单曲 → 顺序 */
    public int cyclePlayMode() {
        setPlayMode((playMode + 1) % 3);
        return playMode;
    }

    /** 标题被外部改写后调用，通知 UI 刷新（不改变播放状态） */
    public void notifyTitlesChanged() {
        fireTrack();
    }

    /**
     * 只通知「队列内容变了」，不改变当前播放项。
     * 搜索页加歌用它，避免播放页误以为切歌而重置界面。
     */
    public void notifyQueueChanged() {
        for (Listener l : new ArrayList<Listener>(listeners)) {
            if (l instanceof QueueListener) ((QueueListener) l).onQueueChanged();
        }
    }

    /** 队列结构变化的独立回调（与切歌区分开） */
    public interface QueueListener {
        void onQueueChanged();
    }

    public List<Track> queue() { return queue; }
    public int index() { return index; }

    public Track current() {
        return (index >= 0 && index < queue.size()) ? queue.get(index) : null;
    }

    public void playIndex(int i) {
        if (i < 0 || i >= queue.size()) return;
        final int gen = ++loadGeneration;
        index = i;
        retryCount = 0;
        playingCached = false;
        try { if (mp.isPlaying()) mp.pause(); } catch (Exception ignored) {}
        final Track t = queue.get(i);
        // 随机模式下同步历史游标：若该曲已在历史中则移动游标，
        // 否则说明是用户手动选的新歌，追加为新分支。
        if (playMode == MODE_RANDOM) syncHistoryForIndex(i);
        lastLyricIdx = -1;
        if (lyrics != null) lyrics.clear();
        fireTrack();
        if (prefetcher != null) { prefetcher.setQueue(queue); prefetcher.setCurrent(t.bvid); }
        persistQueue();
        loadTrack(t, gen);
    }

    /** 当前是否仍在播放 gen 对应的那次切歌 */
    private boolean isStale(int gen) { return gen != loadGeneration; }

    private void loadTrack(final Track t, final int gen) {
        preparing = true;
        errorGen = gen;
        durMs = 0; posMs = 0;
        fireState();
        if (prefetcher != null) prefetcher.setCurrent(t.bvid);
        new Thread(new Runnable() {
            @Override public void run() {
                // 1. 本地缓存优先：命中就直接播本地文件（离线可用、零网络、可 seek）
                if (cache != null && cache.hasAudio(t.bvid)) {
                    final java.io.File lf = cache.audioFile(t.bvid);
                    // 文件头校验：残缺的 m4s 会让 MediaPlayer 报 -38，直接降级到网络流
                    if (!looksPlayable(lf)) {
                        Log.w(TAG, "cached file looks broken, mark bad: " + lf.length());
                        cache.markBad(t.bvid);
                    } else {
                    playingCached = true;
                    Log.i(TAG, "play cached " + lf.getAbsolutePath() + " size=" + lf.length());
                    ui.post(new Runnable() {
                        @Override public void run() {
                            if (isStale(gen)) return;   // 已切到别的歌
                            try {
                                mp.reset();
                                mp.setDataSource(lf.getAbsolutePath());
                                mp.prepareAsync();
                            } catch (Exception e) {
                                preparing = false;
                                fireError("本地缓存播放失败");
                                fireState();
                            }
                        }
                    });
                    return;
                    }
                }

                // 2. 未缓存：解析直链
                String url = t.audioUrl;
                try {
                    if (url == null || url.length() == 0) {
                        if (t.cid == 0) t.cid = BiliApi.getCid(t.bvid);
                        url = BiliApi.getAudioUrl(t.bvid, t.cid);
                        t.audioUrl = url;
                    }
                } catch (Exception e) {
                    Log.e(TAG, "resolve failed", e);
                    url = null;
                }
                final String u = url;
                ui.post(new Runnable() {
                    @Override public void run() {
                        if (isStale(gen)) return;   // 已切到别的歌，丢弃旧直链
                        playingCached = false;
                        if (u == null || u.length() == 0) {
                            preparing = false;
                            fireError("取音频流失败");
                            fireState();
                            return;
                        }
                        try {
                            mp.reset();
                            // 走本地代理：B站 CDN 对 MediaPlayer 直连经常 403/中断
                            int port = proxy.start();
                            proxy.setUrl(u);
                            mp.setDataSource(proxy.localUrl());
                            mp.prepareAsync();
                        } catch (Exception e) {
                            Log.e(TAG, "setDataSource failed", e);
                            preparing = false;
                            fireError("加载失败: " + e.getMessage());
                            fireState();
                        }
                    }
                });

                // 3. 缓存交给 Prefetcher 在播放稳定后做（同线程下载会抢带宽导致首曲报错）
            }
        }).start();
    }

    /**
     * 粗校验缓存文件是否像可播的 m4s：
     * 有 ftyp box 或至少长度足够，且不是全零。
     */
    private static boolean looksPlayable(java.io.File f) {
        if (f == null || !f.exists()) return false;
        long len = f.length();
        if (len < 8 * 1024) return false;   // 太小的基本是残缺
        java.io.RandomAccessFile raf = null;
        try {
            raf = new java.io.RandomAccessFile(f, "r");
            byte[] head = new byte[12];
            raf.readFully(head);
            // 正常 m4s 前几个字节包含 'f' 't' 'y' 'p'（偏移 4）
            boolean ftyp = head[4] == 'f' && head[5] == 't' && head[6] == 'y' && head[7] == 'p';
            boolean notAllZero = false;
            for (byte b : head) if (b != 0) { notAllZero = true; break; }
            return ftyp || notAllZero;
        } catch (Exception e) {
            return false;
        } finally {
            try { if (raf != null) raf.close(); } catch (Exception ignored) {}
        }
    }

    // ------------------------------------------------------------ 队列操作

    /** 写盘任务串行执行，避免多次切歌并发写文件 */
    private final java.util.concurrent.ExecutorService ioExecutor =
            java.util.concurrent.Executors.newSingleThreadExecutor(new java.util.concurrent.ThreadFactory() {
                @Override public Thread newThread(Runnable r) {
                    Thread t = new Thread(r, "persist-queue");
                    t.setDaemon(true);
                    return t;
                }
            });
    private volatile boolean persistPending = false;

    /**
     * 把当前队列+位置写盘，供冷启动恢复。
     * 切歌路径上会频繁调用，必须异步，否则 JSON 序列化 + 文件写会卡主线程。
     */
    private void persistQueue() {
        if (cache == null) return;
        if (persistPending) return;   // 已有任务在排队，合并
        persistPending = true;
        final java.util.List<Track> snapshot = new ArrayList<Track>(queue);
        final int idx = index;
        final int mode = playMode;
        ioExecutor.execute(new Runnable() {
            @Override public void run() {
                persistPending = false;
                try { cache.saveQueue(snapshot, idx); } catch (Exception ignored) {}
                if (ctxRef != null) {
                    io.github.bilimusic.util.Prefs.putLong(ctxRef, "play_mode", mode);
                }
            }
        });
    }

    /** 冷启动恢复队列（不自动播放，只恢复列表与当前位置） */
    public boolean restoreQueue() {
        if (cache == null) return false;
        Object[] q = cache.loadQueue();
        if (q == null) return false;
        @SuppressWarnings("unchecked")
        List<Track> list = (List<Track>) q[0];
        int idx = (Integer) q[1];
        if (list.isEmpty()) return false;
        queue.clear();
        queue.addAll(list);
        index = Math.max(0, Math.min(idx, queue.size() - 1));
        fireTrack();
        if (prefetcher != null) prefetcher.setQueue(queue);
        return true;
    }

    /** 从队列移除指定下标（不删缓存文件） */
    public void removeAt(int i) {
        if (i < 0 || i >= queue.size()) return;
        boolean wasCurrent = (i == index);
        queue.remove(i);
        if (queue.isEmpty()) {
            loadGeneration++;
            index = -1;
            lyrics = new ArrayList<LyricLine>();
            try { mp.reset(); } catch (Exception ignored) {}
            preparing = false;
            durMs = 0; posMs = 0;
            ui.removeCallbacks(tick);
            persistQueue();
            fireTrack();
            fireState();
            return;
        }
        if (wasCurrent) {
            if (index >= queue.size()) index = queue.size() - 1;
            playIndex(index);
        } else if (i < index) {
            index--;
        }
        persistQueue();
        fireTrack();
    }

    /** 整体替换队列（长按收藏夹快速切换用） */
    public void replaceQueue(List<Track> list, int startIndex) {
        setQueue(list, startIndex);
    }

    public List<Track> snapshot() {
        synchronized (queue) { return new ArrayList<Track>(queue); }
    }

    // ------------------------------------------------------------ 控制

    public void play() {
        if (isHeadsetGateEnabled() && headset != null && !headset.canPlay()) {
            fireError("请先连接蓝牙耳机");
            return;
        }
        try { if (!mp.isPlaying() && !preparing) { mp.start(); fireState(); } } catch (Exception ignored) {}
    }

    public void pause() {
        try { if (mp.isPlaying()) { mp.pause(); fireState(); } } catch (Exception ignored) {}
    }

    public void toggle() {
        if (preparing) return;
        if (isPlaying()) { pause(); return; }
        // 播放前先确认耳机在位（开关关闭则跳过）
        if (isHeadsetGateEnabled() && headset != null && !headset.canPlay()) {
            fireError("请先连接蓝牙耳机");
            return;
        }
        play();
    }

    public boolean isPlaying() {
        try { return mp.isPlaying(); } catch (Exception e) { return false; }
    }

    public boolean isPreparing() { return preparing; }

    /** 耳机门控是否启用（设置页可关） */
    public boolean isHeadsetGateEnabled() {
        if (ctxRef == null) return true;
        return io.github.bilimusic.util.Prefs.getLong(ctxRef, "headset_gate", 1) == 1;
    }

    public void setHeadsetGateEnabled(boolean on) {
        if (ctxRef == null) return;
        io.github.bilimusic.util.Prefs.putLong(ctxRef, "headset_gate", on ? 1 : 0);
        if (headset != null) {
            if (on) {
                headset.start();
                headset.refresh();
            } else {
                // 关闭门控：立刻恢复外放音量，并停止监听
                headset.stop();
            }
        }
        fireState();
    }

    /** 当前是否有蓝牙耳机 */
    public boolean hasHeadset() {
        if (headset == null) {
            if (ctxRef == null) return false;
            headset = new HeadsetGate(ctxRef);
            headset.start();
        }
        return headset.isConnected();
    }

    /** 主动重新检测（UI 刷新时用） */
    public void refreshHeadset() { if (headset != null) headset.refresh(); }

    public void next() {
        if (queue.isEmpty()) return;
        if (playMode == MODE_RANDOM) { playRandomNext(); return; }
        playIndex((index + 1) % queue.size());
    }

    /**
     * 随机「下一首」：
     *   1. 若历史游标后面还有记录（说明刚 prev 过）→ 直接前进到那条，不重新随机
     *   2. 否则挑一首新的随机曲，追加到历史末尾
     */
    private void playRandomNext() {
        if (queue.isEmpty()) return;
        if (queue.size() == 1) { playIndex(0); return; }

        // 游标后面有分支 → 沿原路返回
        if (randomCursor >= 0 && randomCursor < randomHistory.size() - 1) {
            int nextCursor = randomCursor + 1;
            int nextIdx = randomHistory.get(nextCursor);
            if (nextIdx >= 0 && nextIdx < queue.size()) {
                randomCursor = nextCursor;
                playIndex(nextIdx);
                return;
            }
        }

        // 到末尾 → 随机一首新的，追加历史
        int n;
        do { n = rnd.nextInt(queue.size()); } while (n == index);
        appendRandomHistory(n);
        playIndex(n);
    }

    /**
     * 让历史游标对齐到指定曲目：
     *   - 历史中已有该曲（且在当前游标附近）→ 移动游标，不新增
     *   - 历史中没有 → 作为新分支追加
     */
    private void syncHistoryForIndex(int idx) {
        if (idx < 0) return;
        // 当前游标已在正确位置
        if (randomCursor >= 0 && randomCursor < randomHistory.size()
                && randomHistory.get(randomCursor) == idx) return;
        // 游标前后一步就是它 → 只移动游标
        if (randomCursor + 1 < randomHistory.size()
                && randomHistory.get(randomCursor + 1) == idx) {
            randomCursor++;
            return;
        }
        if (randomCursor - 1 >= 0 && randomHistory.get(randomCursor - 1) == idx) {
            randomCursor--;
            return;
        }
        // 新分支
        appendRandomHistory(idx);
    }

    /** 追加一条历史并移动游标 */
    private void appendRandomHistory(int idx) {
        if (idx < 0) return;
        // 截断游标之后的分支（用户走了新路）
        while (randomHistory.size() > randomCursor + 1) {
            randomHistory.remove(randomHistory.size() - 1);
        }
        randomHistory.add(idx);
        randomCursor = randomHistory.size() - 1;
        while (randomHistory.size() > RANDOM_HISTORY_MAX) {
            randomHistory.remove(0);
            randomCursor--;
        }
        if (randomCursor < 0) randomCursor = 0;
    }

    /** 把当前曲目登记为历史起点（切换随机模式时调用） */
    private void seedRandomHistory(int idx) {
        if (idx < 0) return;
        if (!randomHistory.isEmpty() && randomCursor >= 0
                && randomHistory.get(randomCursor) == idx) return;
        appendRandomHistory(idx);
    }

    public void prev() {
        if (queue.isEmpty()) return;
        if (posMs > 3000) { seek(0); return; }
        if (playMode == MODE_RANDOM) {
            // 游标前面有记录 → 回退（不删除，保证 next 能回来）
            if (randomCursor > 0) {
                int prevCursor = randomCursor - 1;
                int prevIdx = randomHistory.get(prevCursor);
                if (prevIdx >= 0 && prevIdx < queue.size()) {
                    randomCursor = prevCursor;
                    playIndex(prevIdx);
                    return;
                }
            }
            // 已在历史起点 → 随机一首新的（作为新的上一首）
            if (queue.size() == 1) { playIndex(0); return; }
            int n;
            do { n = rnd.nextInt(queue.size()); } while (n == index);
            // 插到当前游标之前
            randomHistory.add(Math.max(0, randomCursor), n);
            randomCursor = Math.max(0, randomCursor);
            playIndex(n);
            return;
        }
        playIndex((index - 1 + queue.size()) % queue.size());
    }

    /** 切歌模式时清空随机历史，避免跨模式回退到奇怪的歌 */
    public void clearRandomHistory() {
        randomHistory.clear();
        randomCursor = -1;
    }

    public void seek(int ms) {
        try { mp.seekTo(ms); posMs = ms; } catch (Exception ignored) {}
    }

    public void stop() {
        try { mp.stop(); } catch (Exception ignored) {}
        ui.removeCallbacks(tick);
        fireState();
    }

    public void release() {
        released = true;
        if (headset != null) { headset.stop(); headset = null; }
        ui.removeCallbacks(tick);
        try { mp.release(); } catch (Exception ignored) {}
        sInst = null;
    }

    public int duration() { return durMs; }
    public int position() { return posMs; }

    private int lastNotifiedPos = -1;

    private void pollProgress() {
        try {
            if (!mp.isPlaying()) return;
            int newPos = mp.getCurrentPosition();
            int newDur = mp.getDuration();
            // 位置没变（暂停/缓冲）就不必通知 UI
            if (newPos == lastNotifiedPos && newDur == durMs) return;
            lastNotifiedPos = newPos;
            posMs = newPos;
            durMs = newDur;

            // 避免每次分配 ArrayList：直接倒序遍历
            for (int i = listeners.size() - 1; i >= 0; i--) {
                if (i >= listeners.size()) continue;
                listeners.get(i).onProgress(posMs, durMs);
            }
            updateLyric();
        } catch (Exception ignored) {}
    }

    // ------------------------------------------------------------ 歌词

    public void setLyrics(List<LyricLine> lines) {
        lyrics = lines == null ? new ArrayList<LyricLine>() : lines;
        lastLyricIdx = -1;
        updateLyric();
    }

    public List<LyricLine> lyrics() { return lyrics; }
    public boolean hasLyrics() { return lyrics != null && !lyrics.isEmpty(); }
    public int lyricIndex() { return lastLyricIdx; }

    private void updateLyric() {
        if (lyrics == null || lyrics.isEmpty()) return;
        // 二分查找：歌词行数多时比线性扫描快很多
        int lo = 0, hi = lyrics.size() - 1, idx = -1;
        int target = posMs + 120;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            if (lyrics.get(mid).timeMs <= target) {
                idx = mid;
                lo = mid + 1;
            } else {
                hi = mid - 1;
            }
        }
        if (idx != lastLyricIdx) {
            lastLyricIdx = idx;
            fireLyric(idx);
        }
    }
}
