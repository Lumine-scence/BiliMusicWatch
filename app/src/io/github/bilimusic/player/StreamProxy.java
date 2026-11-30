package io.github.bilimusic.player;

import io.github.bilimusic.api.BiliApi;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URL;

/**
 * 本地流代理：把 B站 CDN 音轨代理成 http://127.0.0.1:port/stream。
 *
 * 为什么需要它：
 *   B站 CDN 节点（upos-sz-*.bilivideo.com）对 MediaPlayer 直连经常 403 或直接中断
 *   （MediaPlayer error 1 / -2147483648），即使带 Referer/UA 也不稳；
 *   而用 HttpURLConnection 自己带 header 拉是稳定的。
 *   所以让 MediaPlayer 播本地代理，代理负责补 header + 转发 Range。
 */
public class StreamProxy {

    private ServerSocket server;
    private volatile String remoteUrl;
    private int port = -1;
    private volatile boolean running = false;

    public synchronized int start() throws IOException {
        if (running && port > 0) return port;
        server = new ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"));
        port = server.getLocalPort();
        running = true;
        Thread t = new Thread(new Runnable() {
            @Override public void run() { acceptLoop(); }
        }, "stream-proxy");
        t.setDaemon(true);
        t.start();
        return port;
    }

    public void setUrl(String u) { remoteUrl = u; }

    public String localUrl() { return "http://127.0.0.1:" + port + "/stream"; }

    public void stop() {
        running = false;
        try { if (server != null) server.close(); } catch (IOException ignored) {}
        server = null;
        port = -1;
    }

    private void acceptLoop() {
        while (running) {
            try {
                final Socket s = server.accept();
                // 每连接独立线程：MediaPlayer 会并发/串行发多个请求（探测 + 取流 + seek），
                // 单线程串行处理会把后续请求堵死，表现为 prepareAsync 永不回调。
                Thread t = new Thread(new Runnable() {
                    @Override public void run() {
                        try { handle(s); }
                        catch (Exception ignored) {}
                        finally { try { s.close(); } catch (Exception ignored) {} }
                    }
                }, "stream-conn");
                t.setDaemon(true);
                t.start();
            } catch (Exception ignored) {
                if (!running) break;
            }
        }
    }

    private void handle(Socket sock) throws Exception {
        InputStream in = sock.getInputStream();
        OutputStream out = sock.getOutputStream();
        sock.setSoTimeout(10000);

        // 逐字节读请求头，连续两个换行表示头部结束
        ByteArrayOutputStream hb = new ByteArrayOutputStream();
        int b, consec = 0;
        while ((b = in.read()) != -1) {
            hb.write(b);
            if (b == '\n') {
                consec++;
                if (consec >= 2) break;
            } else if (b != '\r') {
                consec = 0;
            }
            if (hb.size() > 8192) break;
        }

        String head = hb.toString("UTF-8");
        android.util.Log.i("BiliMusic", "proxy req: " + head.split("\n")[0]);
        String range = null;
        boolean isHead = false;
        for (String line : head.split("\n")) {
            String l = line.trim();
            if (l.startsWith("HEAD ")) isHead = true;
            if (l.toLowerCase().startsWith("range:")) range = l.substring(6).trim();
        }

        String url = remoteUrl;
        if (url == null || url.length() == 0) {
            writeSimple(out, "HTTP/1.1 503 No URL\r\nContent-Length: 0\r\n\r\n");
            return;
        }

        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(15000);
        c.setReadTimeout(30000);
        c.setRequestProperty("User-Agent", BiliApi.UA);
        c.setRequestProperty("Referer", "https://www.bilibili.com/");
        c.setRequestProperty("Origin", "https://www.bilibili.com");
        if (range != null) c.setRequestProperty("Range", range);

        int code = c.getResponseCode();
        android.util.Log.i("BiliMusic", "proxy upstream code=" + code + " range=" + range + " len=" + c.getContentLength());

        StringBuilder hdr = new StringBuilder();
        hdr.append(code == 206 ? "HTTP/1.1 206 Partial Content\r\n" : "HTTP/1.1 200 OK\r\n");
        String ct = c.getContentType();
        hdr.append("Content-Type: ").append(ct == null ? "audio/mp4" : ct).append("\r\n");
        hdr.append("Accept-Ranges: bytes\r\n");
        String cr = c.getHeaderField("Content-Range");
        if (cr != null) hdr.append("Content-Range: ").append(cr).append("\r\n");
        long len = c.getContentLength();
        if (len > 0) hdr.append("Content-Length: ").append(len).append("\r\n");
        hdr.append("Connection: close\r\n\r\n");
        writeSimple(out, hdr.toString());

        if (code >= 400 || isHead) return;

        InputStream rin = c.getInputStream();
        byte[] buf = new byte[16384];
        int n;
        try {
            while ((n = rin.read(buf)) > 0) {
                out.write(buf, 0, n);
                out.flush();
            }
        } catch (Exception ignored) {
        } finally {
            try { rin.close(); } catch (Exception ignored) {}
        }
    }

    private static void writeSimple(OutputStream out, String s) throws IOException {
        out.write(s.getBytes("UTF-8"));
        out.flush();
    }
}
