package io.github.bilimusic.player;

/** 一行歌词（B站CC字幕 或 网易云LRC，统一模型） */
public class LyricLine {
    public long timeMs;
    public long endMs;
    public String text;

    public LyricLine(long t, String s) { timeMs = t; text = s; }
    public LyricLine(long t, long e, String s) { timeMs = t; endMs = e; text = s; }
}
