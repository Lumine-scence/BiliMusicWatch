package io.github.bilimusic.api;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * B站 API 客户端（零依赖，仅用 HttpURLConnection + 系统 JSONObject）
 * 提供：登录、收藏夹、搜索、取音频流、CC字幕
 */
public class BiliApi {

    public static final String UA =
        "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Mobile Safari/537.36";

    /** 登录态 Cookie（SESSDATA 等），由 LoginManager 设置 */
    public static volatile String cookie = "";

    private static final int[] MIXIN_KEY_ENC_TAB = {
        46, 47, 18, 2, 53, 8, 23, 32, 15, 50, 10, 31, 58, 3, 45, 35, 27, 43, 5, 49,
        33, 9, 42, 19, 29, 28, 14, 39, 12, 38, 41, 13, 37, 48, 7, 16, 24, 55, 40,
        61, 26, 17, 0, 1, 60, 51, 30, 4, 22, 25, 54, 21, 56, 59, 6, 63, 57, 62, 11,
        36, 20, 34, 44, 52
    };

    private static String mixinKey = null;
    private static long mixinKeyTime = 0;

    // ---------------------------------------------------------------- HTTP

    /** 最近一次请求收到的 Set-Cookie 原始值（多个用换行分隔），供扫码登录取票据 */
    private static volatile String lastSetCookie = "";

    public static String get(String url) throws Exception {
        return request(url, "GET", null);
    }

    public static String post(String url, String body) throws Exception {
        return request(url, "POST", body);
    }

    private static String request(String url, String method, String body) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setRequestMethod(method);
        c.setConnectTimeout(15000);
        c.setReadTimeout(20000);
        c.setRequestProperty("User-Agent", UA);
        c.setRequestProperty("Referer", "https://www.bilibili.com/");
        c.setRequestProperty("Accept", "application/json, text/plain, */*");
        if (cookie != null && cookie.length() > 0) {
            c.setRequestProperty("Cookie", cookie);
        }
        if (body != null) {
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
            c.getOutputStream().write(body.getBytes("UTF-8"));
        }
        int code = c.getResponseCode();

        // 收集 Set-Cookie：B站扫码登录成功时票据走响应头下发，
        // 只解析 body 的 data.url 在部分场景拿不到（body 里 url 可能为空）。
        StringBuilder sc = new StringBuilder();
        java.util.Map<String, java.util.List<String>> hdr = c.getHeaderFields();
        if (hdr != null) {
            for (java.util.Map.Entry<String, java.util.List<String>> e : hdr.entrySet()) {
                if (e.getKey() != null && e.getKey().equalsIgnoreCase("Set-Cookie")) {
                    for (String v : e.getValue()) {
                        if (sc.length() > 0) sc.append('\n');
                        sc.append(v);
                    }
                }
            }
        }
        lastSetCookie = sc.toString();

        InputStream in = (code >= 200 && code < 400) ? c.getInputStream() : c.getErrorStream();
        String text = readAll(in);
        c.disconnect();
        return text;
    }

    /**
     * 从最近一次响应的 Set-Cookie 里抽取登录票据。
     * 只取 SESSDATA / bili_jct / DedeUserID / DedeUserID__ckMd5 / sid，
     * 并剥掉 Path/Expires 等属性段。
     */
    public static String cookieFromSetCookie() {
        String raw = lastSetCookie;
        if (raw == null || raw.length() == 0) return "";
        String[] want = {"SESSDATA", "bili_jct", "DedeUserID", "DedeUserID__ckMd5", "sid"};
        StringBuilder sb = new StringBuilder();
        for (String line : raw.split("\n")) {
            if (line == null) continue;
            String kv = line.split(";", 2)[0].trim();
            int eq = kv.indexOf('=');
            if (eq <= 0) continue;
            String k = kv.substring(0, eq).trim();
            String v = kv.substring(eq + 1).trim();
            boolean hit = false;
            for (String w : want) if (w.equals(k)) { hit = true; break; }
            if (!hit || v.length() == 0) continue;
            // 去重：同名以先到为准
            if (sb.indexOf(k + "=") >= 0) continue;
            // Set-Cookie 的原始值就是服务端下发的合法形式，原样使用，不要解码。
            // （与 extractCookieFromUrl 相反：那边是 URL query，必须解码）
            if (sb.length() > 0) sb.append("; ");
            sb.append(k).append('=').append(v);
        }
        return sb.toString();
    }

    private static String readAll(InputStream in) throws Exception {
        if (in == null) return "";
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
        in.close();
        return new String(bo.toByteArray(), "UTF-8");
    }

    // ---------------------------------------------------------------- WBI 签名

    private static String getMixinKey() throws Exception {
        long now = System.currentTimeMillis();
        if (mixinKey != null && now - mixinKeyTime < 3600_000L) return mixinKey;
        JSONObject nav = new JSONObject(get("https://api.bilibili.com/x/web-interface/nav"));
        JSONObject wbi = nav.getJSONObject("data").getJSONObject("wbi_img");
        String img = wbi.getString("img_url");
        String sub = wbi.getString("sub_url");
        String imgKey = img.substring(img.lastIndexOf('/') + 1, img.lastIndexOf('.'));
        String subKey = sub.substring(sub.lastIndexOf('/') + 1, sub.lastIndexOf('.'));
        String raw = imgKey + subKey;
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 32; i++) sb.append(raw.charAt(MIXIN_KEY_ENC_TAB[i]));
        mixinKey = sb.toString();
        mixinKeyTime = now;
        return mixinKey;
    }

    /** 对 query string 做 WBI 签名，返回带 w_rid&wts 的完整 query */
    public static String signWbi(String query) throws Exception {
        String mk = getMixinKey();
        String wts = String.valueOf(System.currentTimeMillis() / 1000);
        // 按 key 排序
        TreeMap<String, String> map = new TreeMap<String, String>();
        for (String kv : (query + "&wts=" + wts).split("&")) {
            int i = kv.indexOf('=');
            if (i > 0) map.put(kv.substring(0, i), kv.substring(i + 1));
        }
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> e : map.entrySet()) {
            if (sb.length() > 0) sb.append('&');
            sb.append(e.getKey()).append('=').append(e.getValue());
        }
        String wRid = md5(sb.toString() + mk);
        return sb.toString() + "&w_rid=" + wRid;
    }

    public static String md5(String s) throws Exception {
        MessageDigest md = MessageDigest.getInstance("MD5");
        byte[] d = md.digest(s.getBytes("UTF-8"));
        StringBuilder sb = new StringBuilder();
        for (byte b : d) sb.append(String.format("%02x", b));
        return sb.toString();
    }

    // ---------------------------------------------------------------- 登录

    public static class QrInfo {
        public String url;       // 二维码内容
        public String qrcodeKey; // 轮询用
    }

    public static QrInfo qrGenerate() throws Exception {
        String r = get("https://passport.bilibili.com/x/passport-login/web/qrcode/generate"
                + "?source=main-fe-header&go_url=https:%2F%2Fwww.bilibili.com%2F");
        JSONObject d = new JSONObject(r).getJSONObject("data");
        QrInfo q = new QrInfo();
        q.url = d.getString("url");
        q.qrcodeKey = d.getString("qrcode_key");
        return q;
    }

    /**
     * 轮询扫码状态。
     *
     * cookie 三个来源，按可靠性排序依次尝试：
     *   1. 响应头 Set-Cookie —— B站登录成功后主要靠这个下发，最可靠；
     *   2. body 的 data.url query —— 形如
     *      https://passport.biligame.com/crossDomain?DedeUserID=..&SESSDATA=..%2C..&bili_jct=..
     *      其中 SESSDATA 是 URL 编码的（含 %2C），必须解码后再用；
     *   3. 旧字段 data.sessdata（部分版本）。
     * 任一来源拿到非空 cookie 即采用。
     *
     * @return 0=等待扫码 1=已扫码待确认 2=扫码已通过（cookie 可能仍需校验） 3=已过期
     */
    public static int qrPoll(String key) throws Exception {
        String r = get("https://passport.bilibili.com/x/passport-login/web/qrcode/poll"
                + "?source=main-fe-header&qrcode_key=" + key);
        JSONObject o = new JSONObject(r);
        JSONObject d = o.getJSONObject("data");
        int code = d.optInt("code", -1);

        if (code == 0) {
            // 1. Set-Cookie
            String fromHeader = cookieFromSetCookie();
            // 2. data.url
            String fromUrl = extractCookieFromUrl(d.optString("url", ""));
            // 3. 旧字段
            String sess = d.optString("sessdata", "");

            if (fromHeader.length() > 0) {
                cookie = fromHeader;
            } else if (fromUrl.length() > 0) {
                cookie = fromUrl;
            } else if (sess.length() > 0) {
                cookie = "SESSDATA=" + sess;
            }
            return 2;
        }
        if (code == 86038) return 3;
        if (code == 86090) return 1;
        return 0;
    }

    /** 从 poll 响应 URL 的 query 中提取完整 cookie（含 URL 解码） */
    public static String extractCookieFromUrl(String url) {
        if (url == null) return "";
        int i = url.indexOf('?');
        if (i < 0) return "";
        StringBuilder sb = new StringBuilder();
        for (String kv : url.substring(i + 1).split("&")) {
            String[] p = kv.split("=", 2);
            if (p.length == 2 && (p[0].equals("SESSDATA") || p[0].equals("bili_jct")
                    || p[0].equals("DedeUserID") || p[0].equals("DedeUserID__ckMd5")
                    || p[0].equals("sid"))) {
                if (sb.length() > 0) sb.append("; ");
                String v = p[1];
                try {
                    v = java.net.URLDecoder.decode(v, "UTF-8");
                } catch (Exception ignored) {}
                sb.append(p[0]).append('=').append(v);
            }
        }
        return sb.toString();
    }

    /**
     * 验证当前 cookie 是否真的有效。
     * 登录流程结束后必须调一次：本地存了 cookie 不等于服务端认。
     */
    public static boolean verifyLogin() {
        try {
            JSONObject o = new JSONObject(get("https://api.bilibili.com/x/web-interface/nav"));
            return o.optInt("code", -1) == 0
                    && o.getJSONObject("data").optBoolean("isLogin", false);
        } catch (Exception e) {
            return false;
        }
    }

    public static long getMid() throws Exception {
        JSONObject o = new JSONObject(get("https://api.bilibili.com/x/web-interface/nav"));
        return o.getJSONObject("data").optLong("mid", 0);
    }

    public static boolean isLogin() throws Exception {
        JSONObject o = new JSONObject(get("https://api.bilibili.com/x/web-interface/nav"));
        return o.getJSONObject("data").optBoolean("isLogin", false);
    }

    // ---------------------------------------------------------------- 收藏夹

    public static class FavFolder {
        public long id;
        public String name;
        public int count;
    }

    public static List<FavFolder> favFolders(long mid) throws Exception {
        String r = get("https://api.bilibili.com/x/v3/fav/folder/created/list-all?up_mid=" + mid);
        List<FavFolder> out = new ArrayList<FavFolder>();
        JSONObject o = new JSONObject(r);
        if (o.optInt("code", -1) != 0) return out;
        JSONObject d = o.optJSONObject("data");
        if (d == null) return out;
        org.json.JSONArray arr = d.optJSONArray("list");
        if (arr == null) return out;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject f = arr.getJSONObject(i);
            FavFolder ff = new FavFolder();
            ff.id = f.optLong("id");
            ff.name = f.optString("title");
            ff.count = f.optInt("media_count");
            out.add(ff);
        }
        return out;
    }

    public static class VideoItem {
        public String bvid;
        public long aid;
        public long cid;
        public String title;
        public String cover;
        public String author;
        public long duration; // 秒
    }

    public static List<VideoItem> favItems(long mediaId, int page) throws Exception {
        String r = get("https://api.bilibili.com/x/v3/fav/resource/list?media_id=" + mediaId
                + "&pn=" + page + "&ps=20&platform=web");
        List<VideoItem> out = new ArrayList<VideoItem>();
        JSONObject o = new JSONObject(r);
        if (o.optInt("code", -1) != 0) return out;
        JSONObject d = o.optJSONObject("data");
        if (d == null) return out;
        org.json.JSONArray arr = d.optJSONArray("medias");
        if (arr == null) return out;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject m = arr.getJSONObject(i);
            VideoItem v = new VideoItem();
            v.bvid = m.optString("bvid");
            v.aid = m.optLong("id");
            v.title = m.optString("title");
            v.cover = m.optString("cover");
            // 收藏夹接口的 upper 是对象（{mid,name,face}），搜索接口是字符串，需分别处理
            Object up = m.opt("upper");
            if (up instanceof JSONObject) {
                v.author = ((JSONObject) up).optString("name", "");
            } else if (up != null) {
                v.author = String.valueOf(up);
            }
            v.duration = m.optLong("duration");
            out.add(v);
        }
        return out;
    }

    // ---------------------------------------------------------------- 搜索

    public static List<VideoItem> search(String keyword, int page) throws Exception {
        String q = "search_type=video&keyword=" + URLEncoder.encode(keyword, "UTF-8")
                + "&page=" + page;
        String signed = signWbi(q);
        String r = get("https://api.bilibili.com/x/web-interface/wbi/search/type?" + signed);
        List<VideoItem> out = new ArrayList<VideoItem>();
        JSONObject o = new JSONObject(r);
        if (o.optInt("code", -1) != 0) return out;
        JSONObject d = o.optJSONObject("data");
        if (d == null) return out;
        org.json.JSONArray arr = d.optJSONArray("result");
        if (arr == null) return out;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject m = arr.getJSONObject(i);
            VideoItem v = new VideoItem();
            v.bvid = m.optString("bvid");
            v.aid = m.optLong("aid");
            v.title = m.optString("title").replaceAll("<[^>]+>", "");
            v.cover = m.optString("pic");
            if (v.cover.startsWith("//")) v.cover = "https:" + v.cover;
            v.author = m.optString("author");
            v.duration = parseDuration(m.optString("duration"));
            out.add(v);
        }
        return out;
    }

    private static long parseDuration(String s) {
        try {
            String[] p = s.split(":");
            long t = 0;
            for (String x : p) t = t * 60 + Long.parseLong(x.trim());
            return t;
        } catch (Exception e) {
            return 0;
        }
    }

    // ---------------------------------------------------------------- 取 cid

    public static long getCid(String bvid) throws Exception {
        String r = get("https://api.bilibili.com/x/player/pagelist?bvid=" + bvid);
        JSONObject o = new JSONObject(r);
        org.json.JSONArray arr = o.optJSONArray("data");
        if (arr == null || arr.length() == 0) return 0;
        return arr.getJSONObject(0).optLong("cid");
    }

    // ---------------------------------------------------------------- 音频流

    /**
     * 取音频 URL（最高码率 dash.audio）。
     *
     * 实测要点（勿改）：
     *   platform=pc 返回的 upos-sz-estgoss 节点对 Range 请求一律 403；
     *   platform=html5&high_quality=1 返回的 upos-sz-mirrorhw 等节点可正常 206 拉流。
     *   因此默认用 html5 组合，并依次探测 backupUrl 直到拿到可用直链。
     */
    public static String getAudioUrl(String bvid, long cid) throws Exception {
        String[] variants = {
            "avid=0&bvid=" + bvid + "&cid=" + cid
                + "&qn=80&fnval=16&fnver=0&platform=html5&high_quality=1",
            "avid=0&bvid=" + bvid + "&cid=" + cid
                + "&qn=80&fnval=16&fnver=0&platform=pc&voice_balance=1",
        };
        for (String q : variants) {
            try {
                String u = tryPlayurl(q);
                if (u != null) return u;
            } catch (Exception ignored) {}
        }
        return null;
    }

    /** 请求一次 playurl，返回第一个能探测通的音频直链 */
    private static String tryPlayurl(String query) throws Exception {
        String r = get("https://api.bilibili.com/x/player/wbi/playurl?" + signWbi(query));
        JSONObject o = new JSONObject(r);
        if (o.optInt("code", -1) != 0) return null;
        JSONObject d = o.optJSONObject("data");
        if (d == null) return null;

        JSONObject dash = d.optJSONObject("dash");
        if (dash != null) {
            JSONArray audio = dash.optJSONArray("audio");
            if (audio != null && audio.length() > 0) {
                // 按码率降序，逐个试
                List<JSONObject> tracks = new ArrayList<JSONObject>();
                for (int i = 0; i < audio.length(); i++) tracks.add(audio.getJSONObject(i));
                Collections.sort(tracks, new java.util.Comparator<JSONObject>() {
                    @Override public int compare(JSONObject a, JSONObject b) {
                        return Long.compare(b.optLong("bandwidth", 0), a.optLong("bandwidth", 0));
                    }
                });
                for (JSONObject t : tracks) {
                    List<String> cands = new ArrayList<String>();
                    String bu = t.optString("baseUrl", "");
                    if (bu.length() == 0) bu = t.optString("base_url", "");
                    if (bu.length() > 0) cands.add(bu);
                    JSONArray bk = t.optJSONArray("backupUrl");
                    if (bk == null) bk = t.optJSONArray("backup_url");
                    if (bk != null) {
                        for (int j = 0; j < bk.length(); j++) {
                            String x = bk.optString(j, "");
                            if (x.length() > 0) cands.add(x);
                        }
                    }
                    for (String c : cands) {
                        if (probe(c)) return c;
                    }
                }
            }
        }

        // 回退 durl（老接口，单文件）
        JSONArray durl = d.optJSONArray("durl");
        if (durl != null && durl.length() > 0) {
            String u = durl.getJSONObject(0).optString("url", "");
            if (u.length() > 0 && probe(u)) return u;
        }
        return null;
    }

    /** Range 探测：能拿到 206/200 才算可用（很多 CDN 节点直接 403） */
    private static boolean probe(String url) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(6000);
            c.setReadTimeout(6000);
            c.setRequestProperty("Range", "bytes=0-500");
            c.setRequestProperty("User-Agent", UA);
            c.setRequestProperty("Referer", "https://www.bilibili.com/");
            int code = c.getResponseCode();
            return code == 200 || code == 206;
        } catch (Exception e) {
            return false;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    // ---------------------------------------------------------------- CC 字幕

    public static class SubtitleItem {
        public String lan;      // 原始语言码，如 ai-zh / zh-CN / en-US
        public String lanDoc;   // 显示名，如 中文
        public String url;
        public int aiStatus;    // 2 = AI 字幕已完成

        /** 是否 B站 AI 生成字幕 */
        public boolean isAi() {
            return lan != null && (lan.startsWith("ai-") || aiStatus == 2);
        }
    }

    public static class Cue {
        public double from;
        public double to;
        public String text;
    }

    /**
     * 取字幕列表，按语言优先级排序后返回（第一个即最该用的）。
     *
     * B站音乐区视频基本只有 AI 字幕（lan=ai-zh, ai_status=2），
     * 人工字幕视频会返回多条（zh-CN/zh-Hans/en-US/...）。
     * 这里按「中文优先、AI 次之、其他最后」排序，避免拿到日文/英文轨。
     */
    public static List<SubtitleItem> getSubtitles(String bvid, long cid) throws Exception {
        String q = "bvid=" + bvid + "&cid=" + cid;
        String r = get("https://api.bilibili.com/x/player/wbi/v2?" + signWbi(q));
        List<SubtitleItem> out = new ArrayList<SubtitleItem>();
        JSONObject o = new JSONObject(r);
        JSONObject d = o.optJSONObject("data");
        if (d == null) return out;
        JSONObject sub = d.optJSONObject("subtitle");
        if (sub == null) return out;
        JSONArray arr = sub.optJSONArray("subtitles");
        if (arr == null) return out;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject s = arr.getJSONObject(i);
            SubtitleItem si = new SubtitleItem();
            si.lan = s.optString("lan", "");
            si.lanDoc = s.optString("lan_doc", si.lan);
            si.url = s.optString("subtitle_url", "");
            si.aiStatus = s.optInt("ai_status", 0);
            if (si.url.startsWith("//")) si.url = "https:" + si.url;
            if (si.url.length() > 0) out.add(si);
        }
        // 按中文优先级排序：ai-zh > zh-CN > zh-Hans > zh-Hant/zh-HK > 其他中文 > 其他语言
        Collections.sort(out, new java.util.Comparator<SubtitleItem>() {
            @Override public int compare(SubtitleItem a, SubtitleItem b) {
                return rank(a) - rank(b);
            }
        });
        return out;
    }

    /** 字幕语言优先级，数值越小越优先 */
    private static int rank(SubtitleItem s) {
        String l = s.lan == null ? "" : s.lan;
        if (l.equals("ai-zh")) return 0;              // B站 AI 中文字幕（音乐区最常见）
        if (l.equals("zh-CN")) return 1;
        if (l.equals("zh-Hans")) return 2;
        if (l.equals("zh-Hant") || l.equals("zh-HK")) return 3;
        if (l.startsWith("zh")) return 4;
        if (l.startsWith("ai-")) return 5;            // 其他语种 AI 字幕
        return 9;
    }

    /** 下载字幕 json 并解析为 cue 列表 */
    public static List<Cue> loadSubtitle(String subUrl) throws Exception {
        List<Cue> out = new ArrayList<Cue>();
        if (subUrl == null || subUrl.length() == 0) return out;
        String r = get(subUrl);
        JSONObject o = new JSONObject(r);
        org.json.JSONArray body = o.optJSONArray("body");
        if (body == null) return out;
        for (int i = 0; i < body.length(); i++) {
            JSONObject c = body.getJSONObject(i);
            Cue cue = new Cue();
            cue.from = c.optDouble("from", 0);
            cue.to = c.optDouble("to", 0);
            
            cue.text = c.optString("content", "");
            out.add(cue);
        }
        return out;
    }
}
