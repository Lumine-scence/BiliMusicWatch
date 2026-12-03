package io.github.bilimusic.ui;

/**
 * 播放页 UI 风格定义。
 *
 * 三种风格共用同一个 PlaybackService 和手势逻辑，
 * 只在布局组织与视觉呈现上不同。
 */
public final class PlayerTheme {

    /** 当前风格 ID（存 Prefs） */
    public static final String PREF_KEY = "player_theme";

    // ---- 风格 ID ----
    /** 经典：封面满屏 + 边缘圆弧 + 中央大按钮（cassette 风格） */
    public static final int CLASSIC = 0;
    /** 极简：黑底 + 大字歌词 + 底部细进度条，无封面 */
    public static final int MINIMAL = 1;
    /** 卡片：圆角封面卡 + 信息块 + 紧凑控制条 */
    public static final int CARD = 2;

    public static final int COUNT = 3;

    private PlayerTheme() {}

    public static String name(int id) {
        switch (id) {
            case CLASSIC: return "经典";
            case MINIMAL: return "极简";
            case CARD: return "卡片";
            default: return "经典";
        }
    }

    public static String desc(int id) {
        switch (id) {
            case CLASSIC: return "全屏封面 · 边缘圆弧进度";
            case MINIMAL: return "纯黑底 · 大字歌词优先";
            case CARD: return "圆角卡片 · 信息紧凑";
            default: return "";
        }
    }

    public static int next(int id) {
        return (id + 1) % COUNT;
    }

    public static int clamp(int id) {
        if (id < 0 || id >= COUNT) return CLASSIC;
        return id;
    }
}
