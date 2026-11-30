package io.github.bilimusic.util;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.NetworkInfo;

/** 联网状态判断 */
public class Net {

    public static boolean online(Context c) {
        try {
            ConnectivityManager cm = (ConnectivityManager)
                    c.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) return false;
            NetworkInfo ni = cm.getActiveNetworkInfo();
            return ni != null && ni.isConnected();
        } catch (Exception e) {
            return false;
        }
    }
}
