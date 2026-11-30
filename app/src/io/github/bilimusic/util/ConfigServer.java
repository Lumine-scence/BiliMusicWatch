package io.github.bilimusic.util;

import android.content.Context;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 扫码配置用的本地 HTTP 服务。
 *
 * 流程：
 *   1. 手表启动本服务，拿到局域网 IP + 端口
 *   2. 把 http://IP:PORT/ 生成二维码显示在手表上
 *   3. 手机扫码 → 浏览器打开配置页 → 填写 → 提交
 *   4. 服务收到 POST 写入 Prefs，并回调 onSaved
 *
 * 只监听局域网，不对外暴露；保存后自动停止。
 */
public class ConfigServer {

    public interface Callback {
        /** 配置已保存（在主线程外的线程调用，调用方自行切线程） */
        void onSaved();
    }

    private ServerSocket server;
    private Thread acceptThread;
    private int port = -1;
    private volatile boolean running = false;
    private final Context ctx;
    private final Callback callback;
    private final AtomicBoolean saved = new AtomicBoolean(false);

    public ConfigServer(Context c, Callback cb) {
        ctx = c.getApplicationContext();
        callback = cb;
    }

    /** 启动服务，返回端口；失败抛 IOException */
    public synchronized int start() throws IOException {
        if (running && port > 0) return port;
        server = new ServerSocket(0, 8);
        port = server.getLocalPort();
        running = true;
        acceptThread = new Thread(new Runnable() {
            @Override public void run() { acceptLoop(); }
        }, "cfg-server");
        acceptThread.setDaemon(true);
        acceptThread.start();
        return port;
    }

    public void stop() {
        running = false;
        try { if (server != null) server.close(); } catch (IOException ignored) {}
        server = null;
        port = -1;
    }

    public boolean isSaved() { return saved.get(); }

    /** 取本机局域网 IPv4（优先 192.168/10./172.） */
    public static String localIp() {
        try {
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!ni.isUp() || ni.isLoopback()) continue;
                String name = ni.getName() == null ? "" : ni.getName().toLowerCase();
                if (name.startsWith("rmnet") || name.startsWith("dummy")) continue;
                for (InetAddress a : Collections.list(ni.getInetAddresses())) {
                    if (!(a instanceof Inet4Address) || a.isLoopbackAddress()) continue;
                    String h = a.getHostAddress();
                    if (h.startsWith("192.168.") || h.startsWith("10.")
                            || h.startsWith("172.")) return h;
                }
            }
            // 兜底：任意非回环 IPv4
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!ni.isUp() || ni.isLoopback()) continue;
                for (InetAddress a : Collections.list(ni.getInetAddresses())) {
                    if (a instanceof Inet4Address && !a.isLoopbackAddress()) {
                        return a.getHostAddress();
                    }
                }
            }
        } catch (Exception ignored) {}
        return null;
    }

    private void acceptLoop() {
        while (running) {
            try {
                final Socket s = server.accept();
                Thread t = new Thread(new Runnable() {
                    @Override public void run() {
                        try { handle(s); } catch (Exception ignored) {}
                        finally { try { s.close(); } catch (Exception ignored) {} }
                    }
                }, "cfg-conn");
                t.setDaemon(true);
                t.start();
            } catch (Exception e) {
                if (!running) break;
            }
        }
    }

    private void handle(Socket sock) throws Exception {
        InputStream in = sock.getInputStream();
        OutputStream out = sock.getOutputStream();
        sock.setSoTimeout(15000);

        // 读请求头
        ByteArrayOutputStream hb = new ByteArrayOutputStream();
        int b, consec = 0;
        while ((b = in.read()) != -1) {
            hb.write(b);
            if (b == '\n') { consec++; if (consec >= 2) break; }
            else if (b != '\r') consec = 0;
            if (hb.size() > 16384) break;
        }
        String head = hb.toString("UTF-8");
        String[] lines = head.split("\n");
        String reqLine = lines.length > 0 ? lines[0].trim() : "";
        String method = reqLine.split(" ").length > 0 ? reqLine.split(" ")[0] : "GET";
        String path = reqLine.split(" ").length > 1 ? reqLine.split(" ")[1] : "/";

        int contentLen = 0;
        for (String l : lines) {
            String t = l.trim().toLowerCase();
            if (t.startsWith("content-length:")) {
                try { contentLen = Integer.parseInt(t.substring(15).trim()); } catch (Exception ignored) {}
            }
        }

        // 读 body
        String body = "";
        if (contentLen > 0) {
            byte[] buf = new byte[contentLen];
            int read = 0;
            while (read < contentLen) {
                int n = in.read(buf, read, contentLen - read);
                if (n <= 0) break;
                read += n;
            }
            body = new String(buf, 0, read, "UTF-8");
        }

        if ("POST".equalsIgnoreCase(method) && path.startsWith("/save")) {
            Map<String, String> form = parseForm(body);
            Prefs.put(ctx, "ai_provider", val(form, "provider"));
            Prefs.put(ctx, "ai_url", val(form, "url"));
            Prefs.put(ctx, "ai_key", val(form, "key"));
            Prefs.put(ctx, "ai_model", val(form, "model"));
            Prefs.put(ctx, "ai_reasoning", val(form, "reasoning"));
            Prefs.put(ctx, "ai_timeout", val(form, "timeout"));
            saved.set(true);
            respond(out, "text/html; charset=utf-8", savedPage());
            if (callback != null) {
                new Thread(new Runnable() {
                    @Override public void run() { callback.onSaved(); }
                }).start();
            }
            return;
        }

        if (path.startsWith("/favicon")) {
            respond(out, "text/plain", "");
            return;
        }

        respond(out, "text/html; charset=utf-8", formPage());
    }

    private String val(Map<String, String> m, String k) {
        String v = m.get(k);
        return v == null ? "" : v.trim();
    }

    private Map<String, String> parseForm(String body) {
        Map<String, String> out = new LinkedHashMap<String, String>();
        if (body == null || body.length() == 0) return out;
        for (String kv : body.split("&")) {
            int i = kv.indexOf('=');
            if (i <= 0) continue;
            try {
                String k = URLDecoder.decode(kv.substring(0, i), "UTF-8");
                String v = URLDecoder.decode(kv.substring(i + 1), "UTF-8");
                out.put(k, v);
            } catch (Exception ignored) {}
        }
        return out;
    }

    private void respond(OutputStream out, String type, String body) throws IOException {
        byte[] data = body.getBytes("UTF-8");
        String h = "HTTP/1.1 200 OK\r\n"
                + "Content-Type: " + type + "\r\n"
                + "Content-Length: " + data.length + "\r\n"
                + "Cache-Control: no-store\r\n"
                + "Connection: close\r\n\r\n";
        out.write(h.getBytes("UTF-8"));
        out.write(data);
        out.flush();
    }

    // ---------------------------------------------------------------- 页面

    private String formPage() {
        String url = Prefs.get(ctx, "ai_url", "");
        String key = Prefs.get(ctx, "ai_key", "");
        String model = Prefs.get(ctx, "ai_model", "");
        String reasoning = Prefs.get(ctx, "ai_reasoning", "medium");
        String timeout = Prefs.get(ctx, "ai_timeout", "40");
        String provider = Prefs.get(ctx, "ai_provider", "");

        // 没存过 provider 时按 url 猜一个
        if (provider.length() == 0) provider = guessProvider(url);

        return "<!DOCTYPE html><html><head><meta charset='utf-8'>"
            + "<meta name='viewport' content='width=device-width,initial-scale=1,maximum-scale=1'>"
            + "<title>BiliMusic · AI 配置</title><style>"
            + "*{box-sizing:border-box;-webkit-tap-highlight-color:transparent}"
            + "body{margin:0;padding:18px 16px 40px;font-family:-apple-system,system-ui,sans-serif;"
            + "background:#0d0d0f;color:#eee;max-width:600px;margin:0 auto}"
            + "h1{font-size:19px;margin:0 0 4px;font-weight:650}"
            + ".sub{color:#777;font-size:12.5px;margin-bottom:18px}"
            + "label{display:block;font-size:13px;color:#9a9a9a;margin:15px 0 6px;font-weight:500}"
            + "input,select{width:100%;padding:12px;font-size:16px;border-radius:9px;"
            + "border:1px solid #2a2a2e;background:#17171a;color:#fff;font-family:inherit}"
            + "input:focus,select:focus{outline:none;border-color:#00c2ff;background:#1b1b1f}"
            + "input::placeholder{color:#555}"
            + ".hint{color:#5c5c5c;font-size:11.5px;margin-top:5px;line-height:1.45}"
            + "button{width:100%;padding:15px;font-size:16.5px;font-weight:650;margin-top:26px;"
            + "border:none;border-radius:11px;background:#00c2ff;color:#001318;letter-spacing:.3px}"
            + "button:active{opacity:.82}"
            + ".row{display:flex;gap:10px}.row>div{flex:1;min-width:0}"
            + ".pill{display:inline-block;padding:3px 9px;border-radius:20px;font-size:11px;"
            + "background:#00c2ff22;color:#00c2ff;margin-left:6px;vertical-align:middle}"
            + ".card{background:#141417;border:1px solid #232327;border-radius:12px;padding:14px;margin-top:16px}"
            + ".card h2{font-size:13px;margin:0 0 10px;color:#9a9a9a;font-weight:600;letter-spacing:.4px}"
            + "</style></head><body>"
            + "<h1>BiliMusic</h1>"
            + "<div class='sub'>AI 元数据识别配置 · 保存后手表自动接收</div>"
            + "<form method='POST' action='/save'>"

            // ---- 提供商 ----
            + "<label>模型提供商</label>"
            + "<select name='provider' id='prov' onchange='onProv()'>"
            + provOpt("", "自定义 / 其他", provider)
            + provOpt("mimo", "小米 MiMo", provider)
            + provOpt("deepseek", "DeepSeek 深度求索", provider)
            + provOpt("zhipu", "智谱 GLM", provider)
            + provOpt("sensenova", "商汤 SenseNova 日日新", provider)
            + provOpt("openai", "OpenAI", provider)
            + provOpt("moonshot", "月之暗面 Kimi", provider)
            + provOpt("qwen", "阿里通义千问", provider)
            + provOpt("baichuan", "百川智能", provider)
            + provOpt("minimax", "MiniMax", provider)
            + "</select>"
            + "<div class='hint' id='provHint'></div>"

            // ---- 地址 ----
            + "<label>API 地址</label>"
            + "<input name='url' id='url' value='" + esc(url) + "' "
            + "placeholder='选提供商后自动填充' autocomplete='off' autocapitalize='off' spellcheck='false'>"
            + "<div class='hint'>OpenAI 兼容接口，未写 /v1/chat/completions 会自动补全</div>"

            // ---- Key ----
            + "<label>API Key</label>"
            + "<input name='key' id='key' type='password' value='" + esc(key) + "' "
            + "placeholder='粘贴你的 API Key' autocomplete='off' autocapitalize='off' spellcheck='false'>"
            + "<div class='hint' id='keyHint'>仅保存在手表本地，不会上传</div>"

            // ---- 模型 ----
            + "<label>模型</label>"
            + "<input name='model' id='model' value='" + esc(model) + "' "
            + "placeholder='选提供商后自动填充' autocomplete='off' autocapitalize='off' spellcheck='false'>"
            + "<div class='hint' id='modelHint'></div>"

            // ---- 高级 ----
            + "<div class='card'><h2>高级参数</h2>"
            + "<div class='row'>"
            + "<div><label style='margin-top:0'>思考强度</label>"
            + "<select name='reasoning'>"
            + opt("none", "不使用", reasoning)
            + opt("low", "低", reasoning)
            + opt("medium", "中", reasoning)
            + opt("high", "高", reasoning)
            + "</select></div>"
            + "<div><label style='margin-top:0'>超时(秒)</label>"
            + "<input name='timeout' type='number' min='10' max='180' value='"
            + esc(timeout) + "'></div>"
            + "</div>"
            + "<div class='hint' id='reasonHint'>仅对支持 reasoning_effort 的模型生效，其他模型自动忽略</div>"
            + "</div>"

            + "<button type='submit'>保存到手表</button>"
            + "</form>"

            // ---- 前端逻辑 ----
            + "<script>"
            + "var P = " + providerJson() + ";"
            + "function onProv(){"
            + "  var k = document.getElementById('prov').value;"
            + "  var p = P[k];"
            + "  var u = document.getElementById('url');"
            + "  var m = document.getElementById('model');"
            + "  if(!p){ document.getElementById('provHint').textContent=''; return; }"
            + "  if(p.url){ u.value = p.url; }"
            + "  if(p.model){ m.value = p.model; }"
            + "  document.getElementById('provHint').textContent = p.hint || '';"
            + "  document.getElementById('keyHint').textContent = p.keyHint || '仅保存在手表本地，不会上传';"
            + "  document.getElementById('modelHint').textContent = p.models ? ('常用: ' + p.models) : '';"
            + "  document.getElementById('reasonHint').textContent = p.reasoning"
            + "    ? '该模型支持思考强度（reasoning_effort）'"
            + "    : '该模型不支持思考强度，此项会被忽略';"
            + "}"
            + "onProv();"
            + "</script>"
            + "</body></html>";
    }

    /** 各提供商的默认地址/模型/说明 */
    private static String providerJson() {
        return "{"
            + "\"mimo\":{"
            + "\"url\":\"https://api.xiaomi.com/v1\","
            + "\"model\":\"mimo-7b-rl\","
            + "\"models\":\"mimo-7b-rl / mimo-vl-7b\","
            + "\"hint\":\"小米 MiMo 开放平台（OpenAI 兼容）\","
            + "\"keyHint\":\"在小米 MiMo 开放平台申请\","
            + "\"reasoning\":false},"
            + "\"deepseek\":{"
            + "\"url\":\"https://api.deepseek.com/v1\","
            + "\"model\":\"deepseek-chat\","
            + "\"models\":\"deepseek-chat / deepseek-reasoner\","
            + "\"hint\":\"DeepSeek 官方 API\","
            + "\"keyHint\":\"在 platform.deepseek.com 申请\","
            + "\"reasoning\":false},"
            + "\"zhipu\":{"
            + "\"url\":\"https://open.bigmodel.cn/api/paas/v4\","
            + "\"model\":\"glm-4-flash\","
            + "\"models\":\"glm-4-flash / glm-4-plus / glm-4-air\","
            + "\"hint\":\"智谱 AI 开放平台（GLM 系列）\","
            + "\"keyHint\":\"在 bigmodel.cn 申请\","
            + "\"reasoning\":false},"
            + "\"sensenova\":{"
            + "\"url\":\"https://api.sensenova.cn/compatible-mode/v1\","
            + "\"model\":\"SenseChat-5\","
            + "\"models\":\"SenseChat-5 / SenseChat-5-Cantonese / SenseNova-V6\","
            + "\"hint\":\"商汤日日新 SenseNova（兼容模式）\","
            + "\"keyHint\":\"在 platform.sensenova.cn 申请\","
            + "\"reasoning\":false},"
            + "\"openai\":{"
            + "\"url\":\"https://api.openai.com/v1\","
            + "\"model\":\"gpt-4o-mini\","
            + "\"models\":\"gpt-4o-mini / gpt-4o / o3-mini\","
            + "\"hint\":\"OpenAI 官方 API\","
            + "\"keyHint\":\"在 platform.openai.com 申请 sk- 开头的 Key\","
            + "\"reasoning\":true},"
            + "\"moonshot\":{"
            + "\"url\":\"https://api.moonshot.cn/v1\","
            + "\"model\":\"moonshot-v1-8k\","
            + "\"models\":\"moonshot-v1-8k / moonshot-v1-32k / kimi-latest\","
            + "\"hint\":\"月之暗面 Kimi\","
            + "\"keyHint\":\"在 platform.moonshot.cn 申请\","
            + "\"reasoning\":false},"
            + "\"qwen\":{"
            + "\"url\":\"https://dashscope.aliyuncs.com/compatible-mode/v1\","
            + "\"model\":\"qwen-plus\","
            + "\"models\":\"qwen-plus / qwen-turbo / qwen-max\","
            + "\"hint\":\"阿里云百炼通义千问（兼容模式）\","
            + "\"keyHint\":\"在 dashscope.aliyun.com 申请\","
            + "\"reasoning\":false},"
            + "\"baichuan\":{"
            + "\"url\":\"https://api.baichuan-ai.com/v1\","
            + "\"model\":\"Baichuan4\","
            + "\"models\":\"Baichuan4 / Baichuan3-Turbo\","
            + "\"hint\":\"百川智能\","
            + "\"keyHint\":\"在 platform.baichuan-ai.com 申请\","
            + "\"reasoning\":false},"
            + "\"minimax\":{"
            + "\"url\":\"https://api.minimax.chat/v1\","
            + "\"model\":\"abab6.5s-chat\","
            + "\"models\":\"abab6.5s-chat / abab6.5g-chat\","
            + "\"hint\":\"MiniMax\","
            + "\"keyHint\":\"在 platform.minimaxi.com 申请\","
            + "\"reasoning\":false}"
            + "}";
    }

    private String provOpt(String v, String label, String cur) {
        return "<option value='" + v + "'" + (v.equals(cur) ? " selected" : "") + ">"
                + label + "</option>";
    }

    /** 按已有 URL 反推提供商 */
    private static String guessProvider(String url) {
        if (url == null) return "";
        String u = url.toLowerCase();
        if (u.contains("xiaomi") || u.contains("mimo")) return "mimo";
        if (u.contains("deepseek")) return "deepseek";
        if (u.contains("bigmodel") || u.contains("zhipu")) return "zhipu";
        if (u.contains("sensenova")) return "sensenova";
        if (u.contains("openai")) return "openai";
        if (u.contains("moonshot")) return "moonshot";
        if (u.contains("dashscope") || u.contains("aliyun")) return "qwen";
        if (u.contains("baichuan")) return "baichuan";
        if (u.contains("minimax")) return "minimax";
        return "";
    }

    private String opt(String v, String label, String cur) {
        return "<option value='" + v + "'" + (v.equals(cur) ? " selected" : "") + ">"
                + label + "</option>";
    }

    private String savedPage() {
        return "<!DOCTYPE html><html><head><meta charset='utf-8'>"
            + "<meta name='viewport' content='width=device-width,initial-scale=1'>"
            + "<style>body{margin:0;height:100vh;display:flex;align-items:center;"
            + "justify-content:center;flex-direction:column;background:#111;color:#eee;"
            + "font-family:-apple-system,system-ui,sans-serif}"
            + ".ok{font-size:56px;margin-bottom:16px}"
            + "h1{font-size:22px;margin:0 0 8px}p{color:#888;font-size:14px}"
            + "</style></head><body>"
            + "<div class='ok'>✓</div><h1>已保存到手表</h1>"
            + "<p>可以关闭这个页面了</p></body></html>";
    }

    private String esc(String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;").replace("<", "&lt;")
                .replace(">", "&gt;").replace("'", "&#39;").replace("\"", "&quot;");
    }
}
