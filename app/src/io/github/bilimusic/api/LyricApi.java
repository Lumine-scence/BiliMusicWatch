package io.github.bilimusic.api;

import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * 网易云歌词兜底：B站视频没有 CC 字幕时，用网易云搜歌词
 */
public class LyricApi {

    private static final Pattern LRC_LINE =
        Pattern.compile("\\[(\\d{1,3}):(\\d{1,2})(?:[.:](\\d{1,3}))?\\](.*)");

    public static class Line {
        public long timeMs;
        public String text;
    }

    /** 搜歌名拿 songId */
    public static long searchSongId(String keyword) throws Exception {
        String u = "https://music.163.com/api/search/get?s="
                + URLEncoder.encode(keyword, "UTF-8") + "&type=1&limit=10";
        String r = BiliApi.get(u);
        JSONObject o = new JSONObject(r);
        if (o.optInt("code", -1) != 200) return 0;
        JSONObject res = o.optJSONObject("result");
        if (res == null) return 0;
        JSONArray songs = res.optJSONArray("songs");
        if (songs == null || songs.length() == 0) return 0;
        return songs.getJSONObject(0).optLong("id");
    }

    /** 拿 LRC 原文 */
    public static String getLrc(long songId) throws Exception {
        String u = "https://music.163.com/api/song/lyric?id=" + songId + "&lv=1&tv=-1";
        String r = BiliApi.get(u);
        JSONObject o = new JSONObject(r);
        if (o.optInt("code", -1) != 200) return "";
        JSONObject lrc = o.optJSONObject("lrc");
        return lrc == null ? "" : lrc.optString("lyric", "");
    }

    /** 解析 LRC 为时间轴 */
    public static List<Line> parseLrc(String lrc) {
        List<Line> out = new ArrayList<Line>();
        if (lrc == null) return out;
        for (String raw : lrc.split("\n")) {
            Matcher m = LRC_LINE.matcher(raw.trim());
            if (!m.find()) continue;
            long min = Long.parseLong(m.group(1));
            long sec = Long.parseLong(m.group(2));
            String frac = m.group(3);
            long ms = 0;
            if (frac != null) {
                if (frac.length() == 2) ms = Long.parseLong(frac) * 10;
                else if (frac.length() == 3) ms = Long.parseLong(frac);
                else if (frac.length() == 1) ms = Long.parseLong(frac) * 100;
            }
            Line l = new Line();
            l.timeMs = min * 60000 + sec * 1000 + ms;
            l.text = m.group(4).trim();
            if (l.text.length() > 0) out.add(l);
        }
        return out;
    }

    /** 一步到位：歌名 → 歌词行 */
    public static List<Line> fetch(String songName) {
        try {
            long id = searchSongId(songName);
            if (id == 0) return new ArrayList<Line>();
            return parseLrc(getLrc(id));
        } catch (Exception e) {
            return new ArrayList<Line>();
        }
    }
}
