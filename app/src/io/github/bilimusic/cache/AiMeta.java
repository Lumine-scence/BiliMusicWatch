package io.github.bilimusic.cache;

import android.content.Context;

import io.github.bilimusic.api.BiliApi;
import io.github.bilimusic.util.Prefs;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * AI 歌曲元数据识别 + 持久化。
 *
 * 设计要点（按需求）：
 *   - 以 bvid 为键持久化，重新导入歌单时直接命中，无需重复识别
 *   - 置信度必须偏高（默认 >= 0.80）才采纳；不确定就**不改**元数据
 *   - 采纳后：搜站外歌词时用「歌名 - 歌手」格式
 *   - 站外搜不到 → 回退 B站字幕
 *
 * 存储：cache/meta/{bvid}.json 里加 aiTitle / aiArtist / aiConf / aiTs 字段，
 * 与已有 title/artist 并存，不覆盖原始 B站标题（显示仍用原标题）。
 */
public class AiMeta {

    /** 采纳阈值：低于此值一律不修改元数据 */
    public static final double CONF_THRESHOLD = 0.80;

    public static class Meta {
        public String bvid;
        public String aiTitle;      // AI 识别的歌名
        public String aiArtist;     // AI 识别的歌手
        public double confidence;   // 0~1
        public long ts;
        public boolean adopted;     // 是否达到阈值并已采纳

        /** 站外搜索用的查询串：「歌名 歌手」；未识别则返回 null */
        public String searchQuery() {
            if (!adopted) return null;
            StringBuilder sb = new StringBuilder();
            if (aiTitle != null && aiTitle.trim().length() > 0) sb.append(aiTitle.trim());
            if (aiArtist != null && aiArtist.trim().length() > 0) {
                if (sb.length() > 0) sb.append(' ');
                sb.append(aiArtist.trim());
            }
            return sb.length() > 0 ? sb.toString() : null;
        }
    }

    // ================================================================ 存储

    private final File dir;
    private final AiLog log;

    public AiMeta(Context c) {
        log = new AiLog(c);
        File base = c.getExternalFilesDir(null);
        if (base == null) base = c.getFilesDir();
        dir = new File(new File(base, "cache"), "meta");
        dir.mkdirs();
    }

    private File f(String bvid) {
        String safe = bvid == null ? "null" : bvid.replaceAll("[^A-Za-z0-9_\\-]", "_");
        return new File(dir, safe + ".json");
    }

    /** 读取已缓存的 AI 元数据；没有返回 null */
    public Meta load(String bvid) {
        File mf = f(bvid);
        if (!mf.exists()) return null;
        try {
            JSONObject o = new JSONObject(read(mf));
            if (!o.has("aiConf")) return null;
            Meta m = new Meta();
            m.bvid = bvid;
            m.aiTitle = o.optString("aiTitle", "");
            m.aiArtist = o.optString("aiArtist", "");
            m.confidence = o.optDouble("aiConf", 0);
            m.ts = o.optLong("aiTs", 0);
            m.adopted = m.confidence >= CONF_THRESHOLD;
            return m;
        } catch (Exception e) {
            return null;
        }
    }

    /** 保存 AI 识别结果（合并进已有 meta 文件，不动原始 title/artist） */
    public void save(String bvid, String aiTitle, String aiArtist, double confidence) {
        File mf = f(bvid);
        JSONObject o = new JSONObject();
        try {
            if (mf.exists()) o = new JSONObject(read(mf));
        } catch (Exception ignored) {}
        try {
            o.put("bvid", bvid);
            o.put("aiTitle", aiTitle == null ? "" : aiTitle);
            o.put("aiArtist", aiArtist == null ? "" : aiArtist);
            o.put("aiConf", confidence);
            o.put("aiTs", System.currentTimeMillis());
            write(mf, o.toString());
        } catch (Exception ignored) {}
    }

    public boolean has(String bvid) {
        Meta m = load(bvid);
        return m != null && m.adopted;
    }

    // ================================================================ AI 调用

    /**
     * 用大模型识别一首歌的歌名/歌手。
     *
     * 提示词要求：只输出 JSON，不确定就把 confidence 给低值。
     * 返回 null 表示识别失败（网络/解析问题），调用方应保持原样。
     */
    public Meta recognize(Context c, String bvid, String rawTitle, String upName) {
        // 已识别过且达标的直接返回缓存
        Meta cached = load(bvid);
        if (cached != null && cached.adopted) return cached;

        String apiKey = Prefs.get(c, "ai_key", "");
        String apiUrl = Prefs.get(c, "ai_url", "");
        String model = Prefs.get(c, "ai_model", "");
        String reasoning = Prefs.get(c, "ai_reasoning", "medium");
        String timeoutStr = Prefs.get(c, "ai_timeout", "40");
        if (apiKey.length() == 0 || apiUrl.length() == 0) return null;

        int timeoutSec = 40;
        try { timeoutSec = Integer.parseInt(timeoutStr.trim()); } catch (Exception ignored) {}
        if (timeoutSec < 10) timeoutSec = 10;
        if (timeoutSec > 180) timeoutSec = 180;

        String prompt = buildPrompt(rawTitle, upName);
        long t0 = System.currentTimeMillis();
        AiLog.Entry le = new AiLog.Entry();
        le.ts = t0;
        le.model = model;
        le.endpoint = normalizeEndpoint(apiUrl);
        le.mode = "single";
        le.itemCount = 1;
        try {
            String resp = callChat(apiUrl, apiKey, model, reasoning, timeoutSec, prompt);
            le.responseBody = resp;
            le.requestBody = prompt;
            le.elapsedMs = System.currentTimeMillis() - t0;
            Meta m = parse(resp);
            if (m == null) {
                le.ok = false;
                le.error = "解析失败";
                log.append(le);
                return null;
            }
            le.ok = true;
            log.append(le);
            m.bvid = bvid;
            save(bvid, m.aiTitle, m.aiArtist, m.confidence);
            m.adopted = m.confidence >= CONF_THRESHOLD;
            return m;
        } catch (Exception e) {
            le.ok = false;
            le.error = e.getClass().getSimpleName() + ": " + e.getMessage();
            le.requestBody = prompt;
            le.elapsedMs = System.currentTimeMillis() - t0;
            log.append(le);
            return null;
        }
    }

    private String buildPrompt(String rawTitle, String upName) {
        return "你是音乐元数据识别助手。下面是一条 B站视频的标题和UP主，它可能是音乐视频。\n"
            + "请判断并提取：歌曲名(title)、歌手/演唱者(artist)。\n\n"
            + "B站标题：" + (rawTitle == null ? "" : rawTitle) + "\n"
            + "UP主：" + (upName == null ? "" : upName) + "\n\n"
            + "规则：\n"
            + "1. 标题里常混有【4K】【Hi-Res】【MV】【官方】【修复版】等噪声，要剔除。\n"
            + "2. 如果标题是「歌手 - 歌名」「歌名 - 歌手」这类格式，正确区分。\n"
            + "3. 如果标题只是UP主昵称、或看不出是音乐，或你无法确定歌名，\n"
            + "   title 和 artist 都返回空字符串，confidence 给 0.2 以下。\n"
            + "4. confidence 表示你对识别结果的把握（0~1）。只有非常确定才给 0.8 以上。\n"
            + "5. 只输出 JSON，不要任何解释、不要 markdown 代码块。\n\n"
            + "输出格式：{\"title\":\"...\",\"artist\":\"...\",\"confidence\":0.95}";
    }

    /** 调用 OpenAI 兼容的 /chat/completions */
    private String callChat(String apiUrl, String apiKey, String model,
                            String reasoning, int timeoutSec, String prompt) throws Exception {
        return callChatRaw(apiUrl, apiKey, model, reasoning, timeoutSec, prompt, 200);
    }

    /** 底层调用，可指定 max_tokens（批量需要更大） */
    private String callChatRaw(String apiUrl, String apiKey, String model,
                            String reasoning, int timeoutSec, String prompt,
                            int maxTokens) throws Exception {
        String url = normalizeEndpoint(apiUrl);
        JSONObject body = new JSONObject();
        body.put("model", model == null || model.length() == 0 ? "gpt-4o-mini" : model);
        body.put("temperature", 0);
        body.put("max_tokens", maxTokens);
        // 思考强度：OpenAI o 系列 / 部分兼容实现认 reasoning_effort；
        // 不支持的模型会忽略该字段，不会报错。
        if (reasoning != null && reasoning.length() > 0 && !"none".equals(reasoning)) {
            body.put("reasoning_effort", reasoning);
        }
        JSONArray msgs = new JSONArray();
        JSONObject m = new JSONObject();
        m.put("role", "user");
        m.put("content", prompt);
        msgs.put(m);
        body.put("messages", msgs);

        java.net.HttpURLConnection c =
                (java.net.HttpURLConnection) new java.net.URL(url).openConnection();
        c.setRequestMethod("POST");
        c.setConnectTimeout(20000);
        c.setReadTimeout(timeoutSec * 1000);
        c.setDoOutput(true);
        c.setRequestProperty("Content-Type", "application/json");
        c.setRequestProperty("Authorization", "Bearer " + apiKey);
        java.io.OutputStream os = c.getOutputStream();
        os.write(body.toString().getBytes("UTF-8"));
        os.flush();
        os.close();

        int code = c.getResponseCode();
        java.io.InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
        if (in == null) return "";
        java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
        in.close();
        return new String(bo.toByteArray(), "UTF-8");
    }

    /**
     * 把用户填的 base url 补成完整的 chat/completions 端点。
     *
     * 各家的 base 路径不同，不能一律加 /v1：
     *   OpenAI        https://api.openai.com/v1
     *   DeepSeek      https://api.deepseek.com/v1
     *   MiMo          https://api.xiaomi.com/v1
     *   智谱           https://open.bigmodel.cn/api/paas/v4     ← 没有 /v1
     *   SenseNova     https://api.sensenova.cn/compatible-mode/v1
     *   通义千问        https://dashscope.aliyuncs.com/compatible-mode/v1
     *   Moonshot      https://api.moonshot.cn/v1
     */
    public static String normalizeEndpoint(String apiUrl) {
        if (apiUrl == null) return "";
        String url = apiUrl.trim();
        if (url.length() == 0) return url;
        // 已经是完整端点
        if (url.contains("/chat/completions")) return url;
        // 去掉末尾斜杠
        while (url.endsWith("/")) url = url.substring(0, url.length() - 1);

        // 已知 base 路径结尾 → 直接拼
        String[] bases = {"/v1", "/v4", "/api/paas/v4", "/compatible-mode/v1", "/api/v1"};
        for (String b : bases) {
            if (url.endsWith(b)) return url + "/chat/completions";
        }
        // 未识别：默认按 /v1 处理（多数兼容实现都支持）
        return url + "/v1/chat/completions";
    }

    /**
     * 批量识别：一次请求传整个文件夹的所有曲目，返回全部结果。
     *
     * 相比逐首调用：
     *   - 请求数从 N 降到 1（省时省钱，也不容易触发限流）
     *   - 模型能看到整个列表上下文，同专辑/同歌手的判断更准
     *
     * @param items 曲目列表（bvid + 标题 + UP主）
     * @return 与输入顺序对应的识别结果；解析失败返回 null
     */
    public List<Meta> recognizeBatch(Context c, List<BatchItem> items) {
        if (items == null || items.isEmpty()) return new ArrayList<Meta>();

        String apiKey = Prefs.get(c, "ai_key", "");
        String apiUrl = Prefs.get(c, "ai_url", "");
        String model = Prefs.get(c, "ai_model", "");
        String reasoning = Prefs.get(c, "ai_reasoning", "medium");
        String timeoutStr = Prefs.get(c, "ai_timeout", "40");
        if (apiKey.length() == 0 || apiUrl.length() == 0) return null;

        int timeoutSec = 40;
        try { timeoutSec = Integer.parseInt(timeoutStr.trim()); } catch (Exception ignored) {}
        if (timeoutSec < 10) timeoutSec = 10;
        if (timeoutSec > 180) timeoutSec = 180;
        // 批量请求内容大，给足时间
        if (timeoutSec < 90) timeoutSec = 90;

        String prompt = buildBatchPrompt(items);
        long t0 = System.currentTimeMillis();
        AiLog.Entry le = new AiLog.Entry();
        le.ts = t0;
        le.model = model;
        le.endpoint = normalizeEndpoint(apiUrl);
        le.mode = "batch";
        le.itemCount = items.size();
        le.requestBody = prompt;
        try {
            String resp = callChatRaw(apiUrl, apiKey, model, reasoning, timeoutSec,
                    prompt, Math.min(4000, 400 + items.size() * 120));
            le.responseBody = resp;
            le.elapsedMs = System.currentTimeMillis() - t0;

            List<Meta> parsed = parseBatch(resp, items);
            if (parsed == null) {
                le.ok = false;
                le.error = "解析失败";
                log.append(le);
                return null;
            }
            le.ok = true;
            log.append(le);

            // 落盘
            for (Meta m : parsed) {
                if (m == null || m.bvid == null) continue;
                save(m.bvid, m.aiTitle, m.aiArtist, m.confidence);
                m.adopted = m.confidence >= CONF_THRESHOLD;
            }
            return parsed;
        } catch (Exception e) {
            le.ok = false;
            le.error = e.getClass().getSimpleName() + ": " + e.getMessage();
            le.elapsedMs = System.currentTimeMillis() - t0;
            log.append(le);
            return null;
        }
    }

    /** 批量输入项 */
    public static class BatchItem {
        public String bvid;
        public String title;
        public String artist;
        public BatchItem(String b, String t, String a) { bvid = b; title = t; artist = a; }
    }

    private String buildBatchPrompt(List<BatchItem> items) {
        StringBuilder sb = new StringBuilder();
        sb.append("你是音乐元数据识别助手。下面是 ").append(items.size())
          .append(" 条 B站视频的标题和UP主，它们来自同一个收藏夹，可能都是音乐。\n");
        sb.append("请为每一条识别出：歌曲名(title)、歌手/演唱者(artist)。\n\n");
        sb.append("列表：\n");
        for (int i = 0; i < items.size(); i++) {
            BatchItem it = items.get(i);
            sb.append(i + 1).append(". ");
            sb.append("标题=").append(it.title == null ? "" : it.title);
            if (it.artist != null && it.artist.length() > 0) {
                sb.append(" | UP主=").append(it.artist);
            }
            sb.append("\n");
        }
        sb.append("\n规则：\n");
        sb.append("1. 标题里常混有【4K】【Hi-Res】【MV】【官方】【修复版】【动态歌词】等噪声，要剔除。\n");
        sb.append("2. 如果标题是「歌手 - 歌名」「歌名 - 歌手」这类格式，正确区分。\n");
        sb.append("3. 如果某条标题只是UP主昵称、或看不出是音乐、或你无法确定歌名，\n");
        sb.append("   该条的 title 和 artist 都返回空字符串，confidence 给 0.2 以下。\n");
        sb.append("4. confidence 表示你对识别结果的把握（0~1）。只有非常确定才给 0.8 以上。\n");
        sb.append("5. 必须为每一条都返回结果，index 与上面的序号对应（从 1 开始）。\n");
        sb.append("6. 只输出 JSON 数组，不要任何解释、不要 markdown 代码块。\n\n");
        sb.append("输出格式：\n");
        sb.append("[{\"index\":1,\"title\":\"歌名\",\"artist\":\"歌手\",\"confidence\":0.95},\n");
        sb.append(" {\"index\":2,\"title\":\"\",\"artist\":\"\",\"confidence\":0.1}]");
        return sb.toString();
    }

    /** 解析批量响应，返回与输入等长的列表 */
    private List<Meta> parseBatch(String resp, List<BatchItem> items) {
        if (resp == null || resp.length() == 0) return null;
        try {
            JSONObject root = new JSONObject(resp);
            JSONArray choices = root.optJSONArray("choices");
            if (choices == null || choices.length() == 0) return null;
            JSONObject msg = choices.getJSONObject(0).optJSONObject("message");
            if (msg == null) return null;
            String content = msg.optString("content", "");
            content = content.replaceAll("```json", "").replaceAll("```", "").trim();
            int s = content.indexOf('[');
            int e = content.lastIndexOf(']');
            if (s < 0 || e <= s) return null;
            JSONArray arr = new JSONArray(content.substring(s, e + 1));

            // 按 index 建映射（模型可能乱序）
            List<Meta> out = new ArrayList<Meta>();
            for (int i = 0; i < items.size(); i++) out.add(null);

            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.getJSONObject(i);
                int idx = o.optInt("index", i + 1) - 1;   // 模型给的是 1-based
                if (idx < 0 || idx >= out.size()) {
                    // index 不可信时按顺序兜底
                    if (i < out.size()) idx = i; else continue;
                }
                Meta m = new Meta();
                m.bvid = items.get(idx).bvid;
                m.aiTitle = o.optString("title", "").trim();
                m.aiArtist = o.optString("artist", "").trim();
                m.confidence = normalizeConf(o.optDouble("confidence", 0));
                out.set(idx, m);
            }
            // 缺失的补空结果（不采纳）
            for (int i = 0; i < out.size(); i++) {
                if (out.get(i) == null) {
                    Meta m = new Meta();
                    m.bvid = items.get(i).bvid;
                    m.aiTitle = "";
                    m.aiArtist = "";
                    m.confidence = 0;
                    out.set(i, m);
                }
            }
            return out;
        } catch (Exception e) {
            return null;
        }
    }

    /** 置信度归一化（单曲/批量共用） */
    private static double normalizeConf(double conf) {
        if (conf < 0) return 0;
        if (conf > 1.0) {
            boolean looksPercent = (conf == Math.floor(conf)) && conf <= 100.0;
            if (looksPercent) return conf / 100.0;
            return 1.0;
        }
        return conf;
    }

    /** 从模型响应里抠出 JSON 并解析 */
    private Meta parse(String resp) {
        if (resp == null || resp.length() == 0) return null;
        try {
            JSONObject root = new JSONObject(resp);
            JSONArray choices = root.optJSONArray("choices");
            if (choices == null || choices.length() == 0) return null;
            JSONObject msg = choices.getJSONObject(0).optJSONObject("message");
            if (msg == null) return null;
            String content = msg.optString("content", "");
            // 去掉可能的 ```json 包裹
            content = content.replaceAll("```json", "").replaceAll("```", "").trim();
            int s = content.indexOf('{');
            int e = content.lastIndexOf('}');
            if (s < 0 || e <= s) return null;
            JSONObject o = new JSONObject(content.substring(s, e + 1));
            Meta m = new Meta();
            m.aiTitle = o.optString("title", "").trim();
            m.aiArtist = o.optString("artist", "").trim();
            m.confidence = normalizeConf(o.optDouble("confidence", 0));
            return m;
        } catch (Exception e) {
            return null;
        }
    }

    // ================================================================ 工具

    private static String read(File f) throws Exception {
        FileInputStream fi = new FileInputStream(f);
        java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
        byte[] b = new byte[8192];
        int n;
        while ((n = fi.read(b)) > 0) bo.write(b, 0, n);
        fi.close();
        return new String(bo.toByteArray(), "UTF-8");
    }

    private static void write(File f, String s) throws Exception {
        File tmp = new File(f.getAbsolutePath() + ".tmp");
        FileOutputStream fo = new FileOutputStream(tmp);
        fo.write(s.getBytes("UTF-8"));
        fo.flush();
        fo.close();
        if (f.exists()) f.delete();
        tmp.renameTo(f);
    }
}
