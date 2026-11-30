package io.github.bilimusic.player;

import android.content.Context;

import io.github.bilimusic.cache.AiMeta;

/**
 * 一首可播放曲目（来自 B站视频音轨）。
 *
 * 标题/歌手字段说明：
 *   - title/artist 是「显示用」，若该 bvid 已有达标的 AI 元数据，
 *     创建时会自动替换成 AI 识别的「歌名 / 歌手」
 *   - rawTitle 永远保留原始 B站标题，供需要时回溯
 */
public class Track {
    public String bvid;
    public long cid;
    public String title;       // 显示用（可能已被 AI 元数据替换）
    public String artist;      // 显示用
    public String rawTitle;    // 原始 B站标题
    public String cover;
    public long durationSec;
    public String audioUrl;    // 解析后的音轨直链

    public Track() {}

    public Track(String bvid, String title, String artist, String cover, long dur) {
        this.bvid = bvid;
        this.title = title;
        this.rawTitle = title;
        this.artist = artist;
        this.cover = cover;
        this.durationSec = dur;
    }

    /**
     * 创建时自动套用 AI 元数据（如果该 bvid 已识别且置信度达标）。
     *
     * 所有从 B站数据构造 Track 的地方都应该走这个工厂方法，
     * 这样「AI 识别好的歌名歌手」在播放列表、队列、播放页都会直接生效。
     */
    public static Track of(Context c, String bvid, String title, String artist,
                           String cover, long dur) {
        Track t = new Track(bvid, title, artist, cover, dur);
        applyAi(c, t);
        return t;
    }

    /** 对已有 Track 套用 AI 元数据 */
    public static void applyAi(Context c, Track t) {
        if (c == null || t == null || t.bvid == null) return;
        try {
            AiMeta ai = new AiMeta(c);
            AiMeta.Meta m = ai.load(t.bvid);
            if (m == null || !m.adopted) return;
            if (t.rawTitle == null) t.rawTitle = t.title;
            if (m.aiTitle != null && m.aiTitle.trim().length() > 0) {
                t.title = m.aiTitle.trim();
            }
            if (m.aiArtist != null && m.aiArtist.trim().length() > 0) {
                t.artist = m.aiArtist.trim();
            }
        } catch (Exception ignored) {}
    }

    /** 站外歌词搜索串：优先 AI 元数据「歌名 歌手」，否则原始标题 */
    public String searchQuery(Context c) {
        if (c != null && bvid != null) {
            try {
                AiMeta.Meta m = new AiMeta(c).load(bvid);
                if (m != null && m.adopted) {
                    String q = m.searchQuery();
                    if (q != null && q.length() > 0) return q;
                }
            } catch (Exception ignored) {}
        }
        return rawTitle != null ? rawTitle : (title == null ? "" : title);
    }
}
