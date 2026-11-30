package io.github.bilimusic.util;

import android.content.Context;
import android.content.SharedPreferences;

/** 轻量偏好存储 */
public class Prefs {

    private static SharedPreferences sp(Context c) {
        return c.getSharedPreferences("ncm_watch", Context.MODE_PRIVATE);
    }

    public static void put(Context c, String k, String v) {
        sp(c).edit().putString(k, v).apply();
    }

    public static String get(Context c, String k, String def) {
        return sp(c).getString(k, def);
    }

    public static void putLong(Context c, String k, long v) {
        sp(c).edit().putLong(k, v).apply();
    }

    public static long getLong(Context c, String k, long def) {
        return sp(c).getLong(k, def);
    }

    // ---- B站登录态 ----
    public static void saveLogin(Context c, String cookie, long mid, String name) {
        sp(c).edit()
            .putString("cookie", cookie)
            .putLong("mid", mid)
            .putString("uname", name)
            .apply();
    }

    public static String getCookie(Context c) {
        return sp(c).getString("cookie", "");
    }

    public static long getMid(Context c) {
        return sp(c).getLong("mid", 0);
    }

    public static String getUserName(Context c) {
        return sp(c).getString("uname", "");
    }

    public static boolean isLoggedIn(Context c) {
        return getCookie(c).length() > 0;
    }

    public static void logout(Context c) {
        sp(c).edit().remove("cookie").remove("mid").remove("uname").apply();
    }

    // ---- 最近播放（简单 JSON 存）----
    public static String getRecent(Context c) {
        return sp(c).getString("recent", "[]");
    }

    public static void setRecent(Context c, String json) {
        sp(c).edit().putString("recent", json).apply();
    }
}
