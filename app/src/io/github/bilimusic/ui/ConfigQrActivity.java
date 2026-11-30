package io.github.bilimusic.ui;

import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.EncodeHintType;
import com.google.zxing.MultiFormatWriter;
import com.google.zxing.common.BitMatrix;
import io.github.bilimusic.util.ConfigServer;
import io.github.bilimusic.util.Net;
import io.github.bilimusic.util.Prefs;

import java.util.HashMap;
import java.util.Map;

/**
 * 扫码配置：手表起本地服务 → 显示二维码 → 手机扫码填 API 配置 → 自动保存。
 */
public class ConfigQrActivity extends BaseActivity {

    private ImageView qrIv;
    private TextView statusTv, urlTv;
    private ConfigServer server;
    private final Handler ui = new Handler(Looper.getMainLooper());

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.BLACK);
        root.setGravity(Gravity.CENTER_HORIZONTAL);
        root.setPadding(dp(10), dp(16), dp(10), dp(10));

        TextView title = new TextView(this);
        title.setText("扫码配置");
        title.setTextColor(Color.WHITE);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setGravity(Gravity.CENTER);
        root.addView(title, new LinearLayout.LayoutParams(-1, -2));

        TextView hint = new TextView(this);
        hint.setText("用手机扫码，在网页里填 API 配置");
        hint.setTextColor(0x99FFFFFF);
        hint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 8);
        hint.setGravity(Gravity.CENTER);
        hint.setPadding(0, dp(3), 0, dp(8));
        root.addView(hint, new LinearLayout.LayoutParams(-1, -2));

        qrIv = new ImageView(this);
        LinearLayout.LayoutParams qlp = new LinearLayout.LayoutParams(dp(160), dp(160));
        root.addView(qrIv, qlp);

        urlTv = new TextView(this);
        urlTv.setTextColor(0xFFFB7299);
        urlTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 8);
        urlTv.setGravity(Gravity.CENTER);
        urlTv.setPadding(0, dp(8), 0, 0);
        root.addView(urlTv, new LinearLayout.LayoutParams(-1, -2));

        statusTv = new TextView(this);
        statusTv.setText("启动中…");
        statusTv.setTextColor(0x99FFFFFF);
        statusTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9);
        statusTv.setGravity(Gravity.CENTER);
        statusTv.setPadding(0, dp(6), 0, 0);
        root.addView(statusTv, new LinearLayout.LayoutParams(-1, -2));

        setContentView(root);
        startServer();
    }

    private int dp(float v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                getResources().getDisplayMetrics());
    }

    private void startServer() {
        if (!Net.online(this)) {
            statusTv.setText("需要连接 WiFi 才能扫码配置");
            return;
        }
        String ip = ConfigServer.localIp();
        if (ip == null) {
            statusTv.setText("未获取到局域网 IP\n请先连上 WiFi");
            return;
        }
        try {
            server = new ConfigServer(this, new ConfigServer.Callback() {
                @Override public void onSaved() {
                    ui.post(new Runnable() {
                        @Override public void run() {
                            statusTv.setText("✓ 配置已保存");
                            Toast.makeText(ConfigQrActivity.this, "配置已保存", Toast.LENGTH_SHORT).show();
                            ui.postDelayed(new Runnable() {
                                @Override public void run() { finish(); }
                            }, 1200);
                        }
                    });
                }
            });
            int port = server.start();
            final String url = "http://" + ip + ":" + port + "/";
            urlTv.setText(url);
            statusTv.setText("等待手机连接…");
            qrIv.setImageBitmap(encode(url, dp(160)));
        } catch (Exception e) {
            statusTv.setText("启动失败: " + e.getMessage());
        }
    }

    /** zxing 生成二维码 */
    private static Bitmap encode(String content, int size) {
        try {
            Map<EncodeHintType, Object> hints = new HashMap<EncodeHintType, Object>();
            hints.put(EncodeHintType.CHARACTER_SET, "UTF-8");
            hints.put(EncodeHintType.MARGIN, 1);
            BitMatrix m = new MultiFormatWriter().encode(
                    content, BarcodeFormat.QR_CODE, size, size, hints);
            int w = m.getWidth(), h = m.getHeight();
            int[] px = new int[w * h];
            for (int y = 0; y < h; y++) {
                for (int x = 0; x < w; x++) {
                    px[y * w + x] = m.get(x, y) ? 0xFF000000 : 0xFFFFFFFF;
                }
            }
            Bitmap bm = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            bm.setPixels(px, 0, w, 0, 0, w, h);
            return bm;
        } catch (Exception e) {
            return null;
        }
    }

    @Override protected void onDestroy() {
        ui.removeCallbacksAndMessages(null);
        if (server != null) server.stop();
        super.onDestroy();
    }
}
