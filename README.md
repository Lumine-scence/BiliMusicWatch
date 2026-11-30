# BiliMusicWatch

Wear OS / Android 手表上的音乐播放器，音源来自 Bilibili。

界面壳参考 [cassette](https://github.com/AdamNiederer/cassette)（Wear OS 本地音乐播放器）的设计语言，
用纯 Java + 原生 View 重写，适配小尺寸方屏手表。

## 功能

**播放**
- B站音轨播放（DASH 最高码率）
- 顺序 / 随机 / 单曲循环
- 随机模式支持历史穿梭：上一首可回退、下一首沿原路前进
- 本地缓存优先，离线可播
- 后台保活（前台服务 + 唤醒锁）
- 系统媒体控制互通（耳机线控 / 通知栏 / 锁屏）
- 仅耳机播放模式（可关）

**歌单**
- B站收藏夹作为歌单
- 联网自动刷新，离线用缓存
- 长按收藏夹快速切换播放队列
- 一键全部加入队列
- 队列内单击播放、长按两次移出

**搜索**
- 进入即搜索栏
- 单击插播到当前播放的下一首
- 长按仅插入不打断

**歌词**
- 默认 B站 CC / AI 字幕
- 可搜索网易云歌词兜底
- 判定线 + 5 秒自动跟随
- 惯性滑动，双击跳转到该行时间点

**缓存**
- 按 bvid 去重，多歌单重复歌曲只存一份
- 按收藏夹批量缓存，线程数可调
- 实时进度与速度显示

**AI 元数据识别**
- 从 B站标题提取「歌名 + 歌手」，剔除 4K/Hi-Res 等噪声
- 置信度低于 0.80 不采纳
- 结果持久化，重新导入自动命中
- 支持小米 MiMo / DeepSeek / 智谱 / SenseNova / OpenAI / Kimi / 通义 / 百川 / MiniMax
- 手机扫码配置 API Key
- 调用日志可查完整输入输出

## 构建

需要 JDK、Android SDK 的 `android.jar`、aapt2、d8、apksigner。

```bash
cd app
bash build.sh          # 产物 out/app-release.apk
```

依赖：
- `sdk/android.jar`（API 29）
- `libs/core-3.5.3.jar`（zxing，用于扫码登录）
- `keys/test.jks`（签名，自行生成）

## 两个版本

| 目录 | 包名 | 用途 |
|---|---|---|
| `app/` | `com.kugou.android.watch.lite` | 自用版 |
| `release/app/` | `io.github.bilimusic` | 公开发布版 |

两版源码除包名外完全一致，可共存安装。

## 技术要点

**音频流**：B站 CDN 对 `platform=pc` 返回的节点常有 403，改用 `platform=html5&high_quality=1`
并逐个探测 `baseUrl` + `backupUrl`，取第一个可用的。播放走本地 HTTP 代理补 Referer/UA。

**歌词源**：优先 B站 CC/AI 字幕（`ai-zh` 优先），无字幕时按
「AI 元数据歌名歌手 → 清洗标题 → UP主名」顺序搜网易云。

**缓存**：`cache/audio/{bvid}.m4s`、`cache/sub/{bvid}.json`、`cache/meta/{bvid}.json`，
全部以 bvid 为键。损坏文件重命名为 `.bad` 而不删除。

## 已知限制

- 主要面向方屏手表，圆屏未专门适配
- 依赖 B站接口，接口变动可能导致功能失效
- AI 识别需要自备 OpenAI 兼容接口的 API Key

## 许可

仅供学习研究。音源版权归 Bilibili 及各版权方所有。
