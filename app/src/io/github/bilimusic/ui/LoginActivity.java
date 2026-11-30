package io.github.bilimusic.ui;

import android.graphics.Bitmap;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.EncodeHintType;
import com.google.zxing.MultiFormatWriter;
import com.google.zxing.common.BitMatrix;
import io.github.bilimusic.api.BiliApi;
import io.github.bilimusic.util.Prefs;

import java.util.HashMap;
import java.util.Map;

/**
 * B站扫码登录：生成二维码 → 轮询状态 → 存 cookie。
 * 二维码用 zxing core 生成（之前手写的编码器有 bug，已弃用）。
 */
public class LoginActivity extends BaseActivity {

    private ImageView qrIv;
    private TextView statusTv;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private String qrKey;
    private boolean polling;
    private boolean finished;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.BLACK);
        root.setGravity(Gravity.CENTER_HORIZONTAL);
        root.setPadding(dp(8), dp(14), dp(8), dp(8));

        TextView title = new TextView(this);
        title.setText("登录 B站");
        title.setTextColor(Color.WHITE);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        title.setGravity(Gravity.CENTER);
        root.addView(title, new LinearLayout.LayoutParams(-1, -2));

        qrIv = new ImageView(this);
        LinearLayout.LayoutParams qlp = new LinearLayout.LayoutParams(dp(150), dp(150));
        qlp.topMargin = dp(8);
        root.addView(qrIv, qlp);

        statusTv = new TextView(this);
        statusTv.setText("正在获取二维码…");
        statusTv.setTextColor(0xCCFFFFFF);
        statusTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9);
        statusTv.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(-1, -2);
        slp.topMargin = dp(8);
        root.addView(statusTv, slp);

        TextView tip = new TextView(this);
        tip.setText("用 B站 App 扫码并确认");
        tip.setTextColor(0x66FFFFFF);
        tip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 8);
        tip.setGravity(Gravity.CENTER);
        root.addView(tip, new LinearLayout.LayoutParams(-1, -2));

        setContentView(root);
        requestQr();
    }

    private int dp(float v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                getResources().getDisplayMetrics());
    }

    private void requestQr() {
        statusTv.setText("正在获取二维码…");
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    final BiliApi.QrInfo q = BiliApi.qrGenerate();
                    qrKey = q.qrcodeKey;
                    final Bitmap bm = encode(q.url, dp(150));
                    ui.post(new Runnable() {
                        @Override public void run() {
                            qrIv.setImageBitmap(bm);
                            statusTv.setText("请扫码");
                            startPoll();
                        }
                    });
                } catch (final Exception e) {
                    ui.post(new Runnable() {
                        @Override public void run() { statusTv.setText("获取失败: " + e.getMessage()); }
                    });
                }
            }
        }).start();
    }

    /** zxing 生成二维码 */
    private static Bitmap encode(String content, int size) throws Exception {
        Map<EncodeHintType, Object> hints = new HashMap<EncodeHintType, Object>();
        hints.put(EncodeHintType.CHARACTER_SET, "UTF-8");
        hints.put(EncodeHintType.MARGIN, 1);
        BitMatrix m = new MultiFormatWriter().encode(content, BarcodeFormat.QR_CODE, size, size, hints);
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
    }

    private void startPoll() {
        if (polling) return;
        polling = true;
        ui.postDelayed(new Runnable() {
            @Override public void run() {
                if (finished || qrKey == null) return;
                new Thread(new Runnable() {
                    @Override public void run() {
                        int st = -1;
                        try { st = BiliApi.qrPoll(qrKey); } catch (Exception ignored) {}
                        final int state = st;
                        ui.post(new Runnable() {
                            @Override public void run() {
                                if (finished) return;
                                if (state == 2) {
                                    finishLogin();
                                } else if (state == 1) {
                                    statusTv.setText("已扫码，请在手机上确认");
                                    ui.postDelayed(pollRunnable, 1200);
                                } else if (state == 3) {
                                    statusTv.setText("二维码已过期，重新获取");
                                    polling = false;
                                    requestQr();
                                } else {
                                    ui.postDelayed(pollRunnable, 1200);
                                }
                            }
                        });
                    }
                }).start();
            }
        }, 1200);
    }

    private final Runnable pollRunnable = new Runnable() {
        @Override public void run() {
            if (finished) return;
            new Thread(new Runnable() {
                @Override public void run() {
                    int st = -1;
                    try { st = BiliApi.qrPoll(qrKey); } catch (Exception ignored) {}
                    final int state = st;
                    ui.post(new Runnable() {
                        @Override public void run() {
                            if (finished) return;
                            if (state == 2) finishLogin();
                            else if (state == 1) { statusTv.setText("已扫码，请在手机上确认"); ui.postDelayed(pollRunnable, 1200); }
                            else if (state == 3) { statusTv.setText("二维码已过期，重新获取"); polling = false; requestQr(); }
                            else ui.postDelayed(pollRunnable, 1200);
                        }
                    });
                }
            }).start();
        }
    };

    private void finishLogin() {
        finished = true;
        statusTv.setText("登录成功，正在校验…");
        new Thread(new Runnable() {
            @Override public void run() {
                final boolean ok = BiliApi.verifyLogin();
                long mid = 0;
                String name = "";
                try { mid = BiliApi.getMid(); } catch (Exception ignored) {}
                try {
                    org.json.JSONObject o = new org.json.JSONObject(
                            BiliApi.get("https://api.bilibili.com/x/web-interface/nav"));
                    name = o.getJSONObject("data").optString("uname", "");
                } catch (Exception ignored) {}
                final long fmid = mid;
                final String fname = name;
                ui.post(new Runnable() {
                    @Override public void run() {
                        if (ok) {
                            Prefs.saveLogin(LoginActivity.this, BiliApi.cookie, fmid, fname);
                            Toast.makeText(LoginActivity.this, "登录成功", Toast.LENGTH_SHORT).show();
                            setResult(RESULT_OK);
                            finish();
                        } else {
                            statusTv.setText("校验失败，请重试");
                            finished = false;
                            polling = false;
                            requestQr();
                        }
                    }
                });
            }
        }).start();
    }

    @Override protected void onDestroy() {
        finished = true;
        ui.removeCallbacksAndMessages(null);
        super.onDestroy();
    }
}
