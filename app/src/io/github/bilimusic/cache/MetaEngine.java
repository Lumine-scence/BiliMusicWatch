package io.github.bilimusic.cache;

import android.content.Context;

import io.github.bilimusic.api.LyricApi;
import io.github.bilimusic.player.LyricLine;
import io.github.bilimusic.player.Track;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 批量 AI 元数据识别 + 批量站外歌词搜索。
 *
 * 流程（按需求）：
 *   1. 批量识别：对队列/收藏夹里每首歌调 AI 提取「歌名 + 歌手」
 *      置信度 < 0.80 一律不采纳（不改元数据）
 *   2. 批量搜歌词：用「歌名 歌手」去站外（网易云）搜
 *      搜不到 → 回退 B站 CC 字幕
 *   3. 全部结果持久化，按 bvid 关联，下次导入自动命中
 */
public class MetaEngine {

    public interface Progress {
        void onProgress(int done, int total, String current, String detail);
        void onFinished(int ok, int skipped, int failed);
    }

    private static MetaEngine inst;

    public static synchronized MetaEngine get(Context c) {
        if (inst == null) inst = new MetaEngine(c.getApplicationContext());
        return inst;
    }

    private final AiMeta aiMeta;
    private final CacheStore store;
    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicInteger done = new AtomicInteger(0);
    private final AtomicInteger ok = new AtomicInteger(0);
    private final AtomicInteger skipped = new AtomicInteger(0);
    private final AtomicInteger failed = new AtomicInteger(0);
    private final AtomicInteger total = new AtomicInteger(0);
    private volatile String currentName = "";
    private volatile String currentDetail = "";
    private volatile Progress listener;
    private volatile boolean stopFlag = false;

    private MetaEngine(Context c) {
        aiMeta = new AiMeta(c);
        store = CacheStore.get(c);
    }

    public boolean isRunning() { return running.get(); }
    public void setListener(Progress p) { listener = p; }
    public int done() { return done.get(); }
    public int total() { return total.get(); }

    public AiMeta aiMeta() { return aiMeta; }

    public void stop() { stopFlag = true; }

    private void report(String name, String detail) {
        currentName = name == null ? "" : name;
        currentDetail = detail == null ? "" : detail;
        Progress p = listener;
        if (p != null) p.onProgress(done.get(), total.get(), currentName, currentDetail);
    }

    // ================================================================ 批量识别元数据

    /** 批量 AI 识别：整个列表一次请求（不是逐首），已识别且达标的会跳过 */
    public synchronized void recognizeAll(final Context ctx, final List<Track> list) {
        if (running.get()) return;
        List<Track> work = new ArrayList<Track>();
        for (Track t : list) {
            if (t == null || t.bvid == null) continue;
            if (aiMeta.has(t.bvid)) continue;   // 已有高置信度结果
            work.add(t);
        }
        if (work.isEmpty()) {
            Progress p = listener;
            if (p != null) p.onFinished(0, list.size(), 0);
            return;
        }
        running.set(true);
        stopFlag = false;
        done.set(0); ok.set(0); skipped.set(0); failed.set(0);
        total.set(work.size());

        new Thread(new Runnable() {
            @Override public void run() {
                report("准备批量识别 " + work.size() + " 首…", "一次请求发送全部曲目");

                // 构造批量输入
                List<AiMeta.BatchItem> items = new ArrayList<AiMeta.BatchItem>();
                for (Track t : work) {
                    items.add(new AiMeta.BatchItem(t.bvid, t.title, t.artist));
                }

                report("请求中…", work.size() + " 首一次性发送");
                List<AiMeta.Meta> results = null;
                try {
                    results = aiMeta.recognizeBatch(ctx, items);
                } catch (Exception ignored) {}

                if (results == null) {
                    // 批量失败 → 报告并结束（不回退逐首，避免用户以为成功了）
                    failed.addAndGet(work.size());
                    done.set(work.size());
                    running.set(false);
                    report("批量请求失败", "可在「AI 调用日志」查看详情");
                    Progress p = listener;
                    if (p != null) p.onFinished(0, 0, work.size());
                    return;
                }

                // 逐条统计
                for (int i = 0; i < results.size() && i < work.size(); i++) {
                    AiMeta.Meta m = results.get(i);
                    Track t = work.get(i);
                    if (m == null) {
                        failed.incrementAndGet();
                        report(t.title, "无结果");
                    } else if (m.adopted) {
                        ok.incrementAndGet();
                        // 关键：把 AI 结果写回显示用标题，并同步到已存在的 Track 对象
                        try {
                            store.applyAiTitle(t.bvid, m.aiTitle, m.aiArtist);
                            Track.applyAi(ctx, t);
                        } catch (Exception ignored) {}
                        report(t.title, "✓ " + m.aiTitle + " - " + m.aiArtist
                                + " (" + String.format("%.2f", m.confidence) + ")");
                    } else {
                        skipped.incrementAndGet();
                        report(t.title, "置信度低(" + String.format("%.2f", m.confidence) + ")，不改");
                    }
                    done.incrementAndGet();
                }

                // 同步当前播放队列里的标题显示（正在播的那首也会更新）
                try {
                    syncQueueTitles(ctx);
                } catch (Exception ignored) {}

                running.set(false);
                Progress p = listener;
                if (p != null) p.onFinished(ok.get(), skipped.get(), failed.get());
            }
        }, "ai-meta-batch").start();
    }

    /**
     * 把 AI 元数据套用到当前播放队列的 Track 对象上，并通知 UI 刷新。
     * 这样识别完立刻就能在播放列表/播放页看到新标题，不用重启 App。
     */
    private void syncQueueTitles(Context c) {
        try {
            io.github.bilimusic.player.PlaybackService svc =
                    io.github.bilimusic.player.PlaybackService.get();
            svc.attach(c);
            java.util.List<Track> q = svc.queue();
            if (q == null) return;
            synchronized (q) {
                for (Track t : q) {
                    if (t != null) Track.applyAi(c, t);
                }
            }
            // 触发一次状态广播，让播放页/队列页重绘标题
            svc.notifyTitlesChanged();
        } catch (Exception ignored) {}
    }

    // ================================================================ 批量站外歌词

    /**
     * 批量搜站外歌词。
     * 有 AI 元数据的用「歌名 歌手」搜；没有的用清洗后标题搜。
     * 搜到就存进 sub 缓存（下次播放直接用，且不会再去请求 B站字幕）。
     */
    public synchronized void fetchLyricsAll(final List<Track> list) {
        if (running.get()) return;
        List<Track> work = new ArrayList<Track>();
        for (Track t : list) {
            if (t == null || t.bvid == null) continue;
            if (store.hasSub(t.bvid)) continue;   // 已有歌词（B站或站外）
            work.add(t);
        }
        if (work.isEmpty()) {
            Progress p = listener;
            if (p != null) p.onFinished(0, list.size(), 0);
            return;
        }
        running.set(true);
        stopFlag = false;
        done.set(0); ok.set(0); skipped.set(0); failed.set(0);
        total.set(work.size());

        new Thread(new Runnable() {
            @Override public void run() {
                for (Track t : work) {
                    if (stopFlag) break;
                    report(t.title, "搜歌词…");
                    String query = buildQuery(t);
                    List<LyricApi.Line> lines = null;
                    try {
                        lines = LyricApi.fetch(query);
                    } catch (Exception ignored) {}

                    if (lines != null && !lines.isEmpty()) {
                        // 转成 Cue 存进 sub 缓存（复用现有缓存结构）
                        List<io.github.bilimusic.api.BiliApi.Cue> cues =
                                new ArrayList<io.github.bilimusic.api.BiliApi.Cue>();
                        for (LyricApi.Line l : lines) {
                            io.github.bilimusic.api.BiliApi.Cue cu =
                                    new io.github.bilimusic.api.BiliApi.Cue();
                            cu.from = l.timeMs / 1000.0;
                            cu.to = (l.timeMs + 3000) / 1000.0;
                            cu.text = l.text;
                            cues.add(cu);
                        }
                        store.saveSub(t.bvid, cues);
                        ok.incrementAndGet();
                        report(t.title, "✓ " + lines.size() + " 行  [" + query + "]");
                    } else {
                        skipped.incrementAndGet();
                        report(t.title, "未找到，回退B站字幕");
                    }
                    done.incrementAndGet();
                    sleep(250);
                }
                running.set(false);
                Progress p = listener;
                if (p != null) p.onFinished(ok.get(), skipped.get(), failed.get());
            }
        }, "lyric-batch").start();
    }

    /** 构造站外搜索串：优先用 AI 元数据「歌名 歌手」，否则清洗标题 */
    public String buildQuery(Track t) {
        AiMeta.Meta m = aiMeta.load(t.bvid);
        if (m != null && m.adopted) {
            String q = m.searchQuery();
            if (q != null && q.length() > 0) return q;
        }
        return sanitize(t.title);
    }

    /** 标题清洗（无 AI 元数据时的兜底） */
    public static String sanitize(String title) {
        if (title == null) return "";
        String s = title;
        s = s.replaceAll("【[^】]*】", " ");
        s = s.replaceAll("\\[[^\\]]*\\]", " ");
        s = s.replaceAll("(?i)(4k|8k|1080p|2160p|hi-?res|无损|修复|高清|完整版|官方|mv|现场|纯享|音质|动态歌词|歌词版)", " ");
        s = s.replaceAll("\\s+", " ").trim();
        s = s.replaceAll("^[-—|/\\s]+", "");
        return s.length() > 0 ? s : title;
    }

    private void sleep(long ms) {
        try { Thread.sleep(ms); } catch (InterruptedException ignored) {}
    }
}
