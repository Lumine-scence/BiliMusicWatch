package io.github.bilimusic.cache;

import android.content.Context;

import io.github.bilimusic.api.BiliApi;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;

/**
 * 持久化缓存层 —— 全部以 bvid 为唯一键。
 *
 * 目录结构（getExternalFilesDir 或 filesDir 下 cache/）：
 *   audio/{bvid}.m4s      音频流（原样存 CDN 字节，MediaPlayer 直接播本地文件）
 *   sub/{bvid}.json       字幕 cue 列表（[{from,to,text}]）
 *   meta/{bvid}.json      曲目元信息（title/artist/cover/duration/cid）
 *   fav/folders.json      收藏夹目录快照
 *   fav/{mediaId}.json    单个收藏夹内容快照
 *
 * 设计要点：
 *   - 同一首歌出现在多个收藏夹时，音频只存一份（bvid 天然去重）
 *   - 删除队列/歌单永不删缓存文件（用户明确要求）
 *   - 查找一律按 bvid，显示一律用 title
 */
public class CacheStore {

    private static CacheStore inst;
    private final File root;
    private final Context appCtx;

    private CacheStore(Context c) {
        appCtx = c.getApplicationContext();
        File base = c.getExternalFilesDir(null);
        if (base == null) base = c.getFilesDir();
        root = new File(base, "cache");
        mkdirs();
    }

    public static synchronized CacheStore get(Context c) {
        if (inst == null) inst = new CacheStore(c.getApplicationContext());
        return inst;
    }

    private void mkdirs() {
        new File(root, "audio").mkdirs();
        new File(root, "sub").mkdirs();
        new File(root, "meta").mkdirs();
        new File(root, "fav").mkdirs();
        new File(root, "cover").mkdirs();
    }

    private File f(String dir, String name) { return new File(new File(root, dir), name); }

    // ================================================================ 音频

    public File audioFile(String bvid) { return f("audio", safe(bvid) + ".m4s"); }

    /** 音频是否已缓存（文件存在且非空） */
    public boolean hasAudio(String bvid) {
        File a = audioFile(bvid);
        return a.exists() && a.length() > 1024;
    }

    /**
     * 把损坏的缓存标记为坏文件（改名而不是删除，遵守「不删缓存」约定）。
     * 下次 hasAudio 返回 false，会自动重新拉流并覆盖。
     */
    public void markBad(String bvid) {
        try {
            File a = audioFile(bvid);
            if (a.exists()) {
                File bad = new File(a.getAbsolutePath() + ".bad");
                if (bad.exists()) bad.delete();
                a.renameTo(bad);
            }
        } catch (Exception ignored) {}
    }

    public long audioSize(String bvid) {
        File a = audioFile(bvid);
        return a.exists() ? a.length() : 0;
    }

    /** 把远程音频下载到缓存文件（先写 .part 再改名，避免半截文件被当成有效缓存） */
    public boolean downloadAudio(String bvid, String url) {
        if (bvid == null || bvid.length() == 0 || url == null) return false;
        if (hasAudio(bvid)) return true;
        File dst = audioFile(bvid);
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
            in = c.getInputStream();
            out = new FileOutputStream(part);
            byte[] buf = new byte[32768];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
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

    // ================================================================ 字幕

    public File subFile(String bvid) { return f("sub", safe(bvid) + ".json"); }

    public boolean hasSub(String bvid) {
        return subFile(bvid).exists();
    }

    public void saveSub(String bvid, List<BiliApi.Cue> cues) {
        try {
            JSONArray arr = new JSONArray();
            for (BiliApi.Cue cu : cues) {
                JSONObject o = new JSONObject();
                o.put("from", cu.from);
                o.put("to", cu.to);
                o.put("text", cu.text);
                arr.put(o);
            }
            writeStr(subFile(bvid), arr.toString());
        } catch (Exception ignored) {}
    }

    /** 读字幕；返回 null 表示没有缓存 */
    public List<BiliApi.Cue> loadSub(String bvid) {
        File sf = subFile(bvid);
        if (!sf.exists()) return null;
        try {
            JSONArray arr = new JSONArray(readStr(sf));
            List<BiliApi.Cue> out = new ArrayList<BiliApi.Cue>();
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.getJSONObject(i);
                BiliApi.Cue cu = new BiliApi.Cue();
                cu.from = o.optDouble("from", 0);
                cu.to = o.optDouble("to", 0);
                cu.text = o.optString("text", "");
                out.add(cu);
            }
            return out;
        } catch (Exception e) {
            return null;
        }
    }

    // ================================================================ 元信息

    public File metaFile(String bvid) { return f("meta", safe(bvid) + ".json"); }

    public void saveMeta(String bvid, String title, String artist, String cover,
                         long durationSec, long cid) {
        try {
            File mf = metaFile(bvid);
            // 合并写：保留已有的 aiTitle/aiArtist/aiConf，避免被冲掉
            JSONObject o = new JSONObject();
            if (mf.exists()) {
                try { o = new JSONObject(readStr(mf)); } catch (Exception ignored) {}
            }
            o.put("bvid", bvid);
            o.put("title", title == null ? "" : title);
            o.put("artist", artist == null ? "" : artist);
            o.put("cover", cover == null ? "" : cover);
            o.put("duration", durationSec);
            o.put("cid", cid);
            writeStr(mf, o.toString());
        } catch (Exception ignored) {}
    }

    /**
     * 把 AI 识别结果同步为「显示用」标题/歌手。
     * 只改 title/artist（显示用），原始 B站标题保留在 rawTitle 里备查。
     */
    public void applyAiTitle(String bvid, String aiTitle, String aiArtist) {
        if (bvid == null) return;
        File mf = metaFile(bvid);
        if (!mf.exists()) return;
        try {
            JSONObject o = new JSONObject(readStr(mf));
            // 首次同步时把原始标题存进 rawTitle
            if (!o.has("rawTitle")) {
                o.put("rawTitle", o.optString("title", ""));
            }
            if (aiTitle != null && aiTitle.trim().length() > 0) {
                o.put("title", aiTitle.trim());
            }
            if (aiArtist != null && aiArtist.trim().length() > 0) {
                o.put("artist", aiArtist.trim());
            }
            writeStr(mf, o.toString());
        } catch (Exception ignored) {}
    }

    /** 返回 [title, artist, cover, durationSec, cid]，无缓存返回 null */
    public Object[] loadMeta(String bvid) {
        File mf = metaFile(bvid);
        if (!mf.exists()) return null;
        try {
            JSONObject o = new JSONObject(readStr(mf));
            return new Object[]{
                o.optString("title", ""),
                o.optString("artist", ""),
                o.optString("cover", ""),
                o.optLong("duration", 0),
                o.optLong("cid", 0)
            };
        } catch (Exception e) {
            return null;
        }
    }

    // ================================================================ 收藏夹目录

    private static final String FOLDERS = "fav/folders.json";

    public void saveFolders(List<BiliApi.FavFolder> folders) {
        try {
            JSONArray arr = new JSONArray();
            for (BiliApi.FavFolder x : folders) {
                JSONObject o = new JSONObject();
                o.put("id", x.id);
                o.put("name", x.name);
                o.put("count", x.count);
                arr.put(o);
            }
            JSONObject wrap = new JSONObject();
            wrap.put("ts", System.currentTimeMillis());
            wrap.put("list", arr);
            writeStr(new File(root, FOLDERS), wrap.toString());
        } catch (Exception ignored) {}
    }

    public List<BiliApi.FavFolder> loadFolders() {
        File ff = new File(root, FOLDERS);
        if (!ff.exists()) return null;
        try {
            JSONObject wrap = new JSONObject(readStr(ff));
            JSONArray arr = wrap.optJSONArray("list");
            if (arr == null) return null;
            List<BiliApi.FavFolder> out = new ArrayList<BiliApi.FavFolder>();
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.getJSONObject(i);
                BiliApi.FavFolder x = new BiliApi.FavFolder();
                x.id = o.optLong("id");
                x.name = o.optString("name");
                x.count = o.optInt("count");
                out.add(x);
            }
            return out;
        } catch (Exception e) {
            return null;
        }
    }

    public long foldersTs() {
        File ff = new File(root, FOLDERS);
        if (!ff.exists()) return 0;
        try {
            return new JSONObject(readStr(ff)).optLong("ts", 0);
        } catch (Exception e) {
            return 0;
        }
    }

    // ---- 单个收藏夹内容 ----

    public File favFile(long mediaId) { return f("fav", mediaId + ".json"); }

    public void saveFavItems(long mediaId, List<BiliApi.VideoItem> items) {
        try {
            JSONArray arr = new JSONArray();
            for (BiliApi.VideoItem v : items) {
                JSONObject o = new JSONObject();
                o.put("bvid", v.bvid);
                o.put("aid", v.aid);
                o.put("title", v.title);
                o.put("cover", v.cover);
                o.put("author", v.author);
                o.put("duration", v.duration);
                arr.put(o);
                // 顺手把元信息也存了，离线时标题/封面可用
                saveMeta(v.bvid, v.title, v.author, v.cover, v.duration, v.cid);
            }
            JSONObject wrap = new JSONObject();
            wrap.put("ts", System.currentTimeMillis());
            wrap.put("list", arr);
            writeStr(favFile(mediaId), wrap.toString());
        } catch (Exception ignored) {}
    }

    public List<BiliApi.VideoItem> loadFavItems(long mediaId) {
        File ff = favFile(mediaId);
        if (!ff.exists()) return null;
        try {
            JSONObject wrap = new JSONObject(readStr(ff));
            JSONArray arr = wrap.optJSONArray("list");
            if (arr == null) return null;
            List<BiliApi.VideoItem> out = new ArrayList<BiliApi.VideoItem>();
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.getJSONObject(i);
                BiliApi.VideoItem v = new BiliApi.VideoItem();
                v.bvid = o.optString("bvid");
                v.aid = o.optLong("aid");
                v.title = o.optString("title");
                v.cover = o.optString("cover");
                v.author = o.optString("author");
                v.duration = o.optLong("duration");
                out.add(v);
            }
            return out;
        } catch (Exception e) {
            return null;
        }
    }

    // ================================================================ 播放队列

    private static final String QUEUE = "queue.json";

    /** 持久化当前队列 + 播放位置，供冷启动恢复（开屏即正在播放） */
    public void saveQueue(java.util.List<io.github.bilimusic.player.Track> q, int index) {
        try {
            JSONArray arr = new JSONArray();
            for (io.github.bilimusic.player.Track t : q) {
                if (t == null) continue;
                JSONObject o = new JSONObject();
                o.put("bvid", t.bvid);
                o.put("cid", t.cid);
                o.put("title", t.title == null ? "" : t.title);
                o.put("artist", t.artist == null ? "" : t.artist);
                o.put("cover", t.cover == null ? "" : t.cover);
                o.put("duration", t.durationSec);
                arr.put(o);
            }
            JSONObject wrap = new JSONObject();
            wrap.put("index", index);
            wrap.put("list", arr);
            writeStr(new File(root, QUEUE), wrap.toString());
        } catch (Exception ignored) {}
    }

    /** 返回 [List&lt;Track&gt;, Integer index]；无缓存返回 null */
    public Object[] loadQueue() {
        File qf = new File(root, QUEUE);
        if (!qf.exists()) return null;
        try {
            JSONObject wrap = new JSONObject(readStr(qf));
            JSONArray arr = wrap.optJSONArray("list");
            if (arr == null || arr.length() == 0) return null;
            java.util.List<io.github.bilimusic.player.Track> out =
                    new java.util.ArrayList<io.github.bilimusic.player.Track>();
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.getJSONObject(i);
                io.github.bilimusic.player.Track t =
                        new io.github.bilimusic.player.Track(
                                o.optString("bvid"),
                                o.optString("title"),
                                o.optString("artist"),
                                o.optString("cover"),
                                o.optLong("duration"));
                t.cid = o.optLong("cid");
                // 恢复时套用最新 AI 元数据（队列里存的可能是旧标题）
                try {
                    io.github.bilimusic.player.Track.applyAi(appCtx, t);
                } catch (Exception ignored) {}
                out.add(t);
            }
            return new Object[]{out, wrap.optInt("index", 0)};
        } catch (Exception e) {
            return null;
        }
    }

    // ================================================================ 封面

    public File coverFile(String bvid) { return f("cover", safe(bvid) + ".jpg"); }

    public boolean hasCover(String bvid) {
        File c = coverFile(bvid);
        return c.exists() && c.length() > 512;
    }

    /** 读本地封面；没有返回 null */
    public android.graphics.Bitmap loadCover(String bvid) {
        return loadCover(bvid, 0);
    }

    /** 按目标尺寸采样加载封面（0 = 原尺寸） */
    public android.graphics.Bitmap loadCover(String bvid, int targetPx) {
        File c = coverFile(bvid);
        if (!c.exists() || c.length() <= 512) return null;
        try {
            android.graphics.BitmapFactory.Options opts = new android.graphics.BitmapFactory.Options();
            if (targetPx > 0) {
                opts.inJustDecodeBounds = true;
                android.graphics.BitmapFactory.decodeFile(c.getAbsolutePath(), opts);
                int maxDim = Math.max(opts.outWidth, opts.outHeight);
                int sample = 1;
                while (maxDim / sample > targetPx * 2) sample *= 2;
                opts.inJustDecodeBounds = false;
                opts.inSampleSize = sample;
                opts.inPreferredConfig = android.graphics.Bitmap.Config.RGB_565;
            }
            return android.graphics.BitmapFactory.decodeFile(c.getAbsolutePath(), opts);
        } catch (Exception e) {
            return null;
        }
    }

    /** 下载封面到本地（已存在则跳过） */
    public boolean downloadCover(String bvid, String url) {
        if (bvid == null || url == null || url.length() == 0) return false;
        if (hasCover(bvid)) return true;
        File dst = coverFile(bvid);
        File part = new File(dst.getAbsolutePath() + ".part");
        java.net.HttpURLConnection c = null;
        java.io.InputStream in = null;
        java.io.OutputStream out = null;
        try {
            String u = url.startsWith("//") ? "https:" + url : url;
            c = (java.net.HttpURLConnection) new java.net.URL(u).openConnection();
            c.setConnectTimeout(10000);
            c.setReadTimeout(10000);
            c.setRequestProperty("User-Agent", BiliApi.UA);
            c.setRequestProperty("Referer", "https://www.bilibili.com/");
            int code = c.getResponseCode();
            if (code != 200) return false;
            in = c.getInputStream();
            out = new java.io.FileOutputStream(part);
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            out.flush();
            out.close();
            out = null;
            in.close();
            in = null;
            if (part.length() <= 512) { part.delete(); return false; }
            return part.renameTo(dst);
        } catch (Exception e) {
            return false;
        } finally {
            try { if (out != null) out.close(); } catch (Exception ignored) {}
            try { if (in != null) in.close(); } catch (Exception ignored) {}
            if (c != null) c.disconnect();
        }
    }

    /** 已缓存封面数量 */
    public int cachedCoverCount() {
        File[] fs = new File(root, "cover").listFiles();
        if (fs == null) return 0;
        int n = 0;
        for (File x : fs) if (x.getName().endsWith(".jpg") && x.length() > 512) n++;
        return n;
    }

    // ================================================================ 离线搜索

    /**
     * 列出所有已缓存的曲目（有音频或有元信息的）。
     * 用于断网时按关键词搜索本地库。
     */
    public List<io.github.bilimusic.player.Track> listAllCached() {
        List<io.github.bilimusic.player.Track> out =
                new java.util.ArrayList<io.github.bilimusic.player.Track>();
        java.util.Set<String> seen = new java.util.HashSet<String>();

        // 1) 从 meta 目录扫（覆盖面最广，含标题歌手）
        File metaDir = new File(root, "meta");
        File[] metas = metaDir.listFiles();
        if (metas != null) {
            for (File mf : metas) {
                if (!mf.getName().endsWith(".json")) continue;
                String bvid = mf.getName().substring(0, mf.getName().length() - 5);
                if (seen.contains(bvid)) continue;
                Object[] m = loadMeta(bvid);
                if (m == null) continue;
                String title = (String) m[0];
                if (title == null || title.length() == 0) continue;
                io.github.bilimusic.player.Track t =
                        new io.github.bilimusic.player.Track(
                                bvid, title, (String) m[1], (String) m[2],
                                ((Long) m[3]));
                t.cid = (Long) m[4];
                // 标记是否有音频文件（离线可播）
                out.add(t);
                seen.add(bvid);
            }
        }

        // 2) 补充只有音频没有 meta 的（标题用 bvid 兜底）
        File audioDir = new File(root, "audio");
        File[] audios = audioDir.listFiles();
        if (audios != null) {
            for (File af : audios) {
                String n = af.getName();
                if (!n.endsWith(".m4s")) continue;
                String bvid = n.substring(0, n.length() - 4);
                if (seen.contains(bvid)) continue;
                if (af.length() <= 1024) continue;
                io.github.bilimusic.player.Track t =
                        new io.github.bilimusic.player.Track(bvid, bvid, "", "", 0);
                out.add(t);
                seen.add(bvid);
            }
        }
        return out;
    }

    /**
     * 在本地缓存里按关键词搜索。
     * 匹配标题、歌手、bvid，忽略大小写。
     */
    public List<io.github.bilimusic.player.Track> searchCached(String keyword) {
        List<io.github.bilimusic.player.Track> all = listAllCached();
        if (keyword == null || keyword.trim().length() == 0) return all;
        String kw = keyword.trim().toLowerCase();
        List<io.github.bilimusic.player.Track> out =
                new java.util.ArrayList<io.github.bilimusic.player.Track>();
        for (io.github.bilimusic.player.Track t : all) {
            String title = t.title == null ? "" : t.title.toLowerCase();
            String artist = t.artist == null ? "" : t.artist.toLowerCase();
            String bvid = t.bvid == null ? "" : t.bvid.toLowerCase();
            if (title.contains(kw) || artist.contains(kw) || bvid.contains(kw)) {
                out.add(t);
            }
        }
        return out;
    }

    /** 本地缓存的曲目总数 */
    public int cachedTrackCount() {
        return listAllCached().size();
    }

    // ================================================================ 统计

    public long totalAudioBytes() {
        File[] fs = new File(root, "audio").listFiles();
        if (fs == null) return 0;
        long t = 0;
        for (File x : fs) t += x.length();
        return t;
    }

    public int cachedAudioCount() {
        File[] fs = new File(root, "audio").listFiles();
        if (fs == null) return 0;
        int n = 0;
        for (File x : fs) if (x.getName().endsWith(".m4s") && x.length() > 1024) n++;
        return n;
    }

    // ================================================================ 工具

    private static String safe(String bvid) {
        if (bvid == null) return "null";
        return bvid.replaceAll("[^A-Za-z0-9_\\-]", "_");
    }

    private static void writeStr(File f, String s) throws Exception {
        File tmp = new File(f.getAbsolutePath() + ".tmp");
        FileOutputStream fo = new FileOutputStream(tmp);
        fo.write(s.getBytes("UTF-8"));
        fo.flush();
        fo.close();
        if (f.exists()) f.delete();
        tmp.renameTo(f);
    }

    private static String readStr(File f) throws Exception {
        FileInputStream fi = new FileInputStream(f);
        java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
        byte[] b = new byte[8192];
        int n;
        while ((n = fi.read(b)) > 0) bo.write(b, 0, n);
        fi.close();
        return new String(bo.toByteArray(), "UTF-8");
    }
}
