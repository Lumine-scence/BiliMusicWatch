package io.github.bilimusic.cache;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;

/**
 * AI 调用日志：完整记录每次请求的输入/输出，供界面查看。
 *
 * 存储：cache/ailog/{timestamp}.json，只保留最近 N 条（默认 60）。
 */
public class AiLog {

    /** 最多保留条数 */
    private static final int MAX_ENTRIES = 60;

    public static class Entry {
        public long ts;
        public String model = "";
        public String endpoint = "";
        public String mode = "";        // single / batch
        public int itemCount;           // 本次请求涉及的曲目数
        public String requestBody = ""; // 完整请求体（含 prompt）
        public String responseBody = "";// 完整响应体
        public String error = "";
        public long elapsedMs;
        public boolean ok;

        public String timeText() {
            return new SimpleDateFormat("MM-dd HH:mm:ss").format(new Date(ts));
        }

        /** 简要摘要：用于列表显示 */
        public String summary() {
            if (!ok) return "失败 · " + truncate(error, 60);
            if ("batch".equals(mode)) return "批量 " + itemCount + " 首 · " + elapsedMs + "ms";
            return "单曲 · " + elapsedMs + "ms";
        }

        private static String truncate(String s, int n) {
            if (s == null) return "";
            return s.length() > n ? s.substring(0, n) + "…" : s;
        }
    }

    private final File dir;

    public AiLog(Context c) {
        File base = c.getExternalFilesDir(null);
        if (base == null) base = c.getFilesDir();
        dir = new File(new File(base, "cache"), "ailog");
        dir.mkdirs();
    }

    /** 追加一条日志，并清理超量的旧记录 */
    public void append(Entry e) {
        try {
            JSONObject o = new JSONObject();
            o.put("ts", e.ts);
            o.put("model", e.model == null ? "" : e.model);
            o.put("endpoint", e.endpoint == null ? "" : e.endpoint);
            o.put("mode", e.mode == null ? "" : e.mode);
            o.put("itemCount", e.itemCount);
            o.put("request", e.requestBody == null ? "" : e.requestBody);
            o.put("response", e.responseBody == null ? "" : e.responseBody);
            o.put("error", e.error == null ? "" : e.error);
            o.put("elapsed", e.elapsedMs);
            o.put("ok", e.ok);
            File f = new File(dir, e.ts + ".json");
            write(f, o.toString());
            trim();
        } catch (Exception ignored) {}
    }

    /** 按时间倒序读全部日志 */
    public List<Entry> loadAll() {
        List<Entry> out = new ArrayList<Entry>();
        File[] fs = dir.listFiles();
        if (fs == null) return out;
        // 文件名是时间戳，倒序排
        java.util.Arrays.sort(fs, new java.util.Comparator<File>() {
            @Override public int compare(File a, File b) {
                return b.getName().compareTo(a.getName());
            }
        });
        for (File f : fs) {
            if (!f.getName().endsWith(".json")) continue;
            try {
                JSONObject o = new JSONObject(read(f));
                Entry e = new Entry();
                e.ts = o.optLong("ts", 0);
                e.model = o.optString("model", "");
                e.endpoint = o.optString("endpoint", "");
                e.mode = o.optString("mode", "");
                e.itemCount = o.optInt("itemCount", 0);
                e.requestBody = o.optString("request", "");
                e.responseBody = o.optString("response", "");
                e.error = o.optString("error", "");
                e.elapsedMs = o.optLong("elapsed", 0);
                e.ok = o.optBoolean("ok", false);
                out.add(e);
            } catch (Exception ignored) {}
        }
        return out;
    }

    public int count() {
        File[] fs = dir.listFiles();
        if (fs == null) return 0;
        int n = 0;
        for (File f : fs) if (f.getName().endsWith(".json")) n++;
        return n;
    }

    /** 只保留最新 MAX_ENTRIES 条 */
    private void trim() {
        File[] fs = dir.listFiles();
        if (fs == null || fs.length <= MAX_ENTRIES) return;
        java.util.Arrays.sort(fs, new java.util.Comparator<File>() {
            @Override public int compare(File a, File b) {
                return a.getName().compareTo(b.getName());   // 旧→新
            }
        });
        int remove = fs.length - MAX_ENTRIES;
        for (int i = 0; i < remove; i++) {
            try { fs[i].delete(); } catch (Exception ignored) {}
        }
    }

    private static String read(File f) throws Exception {
        FileInputStream fi = new FileInputStream(f);
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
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
