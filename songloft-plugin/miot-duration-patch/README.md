# MIoT 插件补丁：听书连播与播放进度修复

针对 Songloft 官方插件 `智能音箱`（entryPath: `miot`）的本地补丁。

- 基线版本：`2026.12.11.3`
- 补丁后版本：`2026.12.12.2`
- `main.js` SHA256：`91882a2c57285f5b11653a1c91f4ff1489387aae9fd0cc78dffb83c10dda5963`

## 问题现象

1. 有声书（radio 类型）自动连播不可靠：本集播完后停住不动，或卡顿数秒后才切下一集，有时还会重播本集开头。
2. 网页播放器进度条没有总时长，进度条始终不推进。

## 根因

两者同一个源头：`songs.duration = 0`。

- 听书源接口（如 `lrts`）返回的章节数据里**有**准确时长，但导入时走的是 `POST /api/v1/songs/radio`，该接口的请求结构体不包含 `duration` 字段，时长被丢弃。
- 宿主的 `PUT /api/v1/songs/{id}` 同样没有 `duration` 字段，实测带 `duration` 提交返回 200 但值仍为 0、`updated_at` 不变。
- `POST /api/v1/songs/remote` 虽然接受 `duration`，但 radio 类流插入后会被后台媒体刷新流程清零（`bypass_cache=true` 也一样）。

因此宿主侧无法持久保存 radio 歌曲时长，只能在消费端（MIoT 插件）运行时补全。

## 补丁内容

### P1 — 电台不再采信设备上报的时长

`probeDeviceDuration` 中，设备上报的任意正数 `duration` 原本会被直接采纳为整集时长。对 radio/直播流而言，这个值通常是开播瞬间的缓冲长度（日志实测曾把 30.048 秒当成本集时长）。

```diff
- if (this.recordDevicePosition(o), o.status === 1 && Number.isFinite(o.duration) && o.duration > 0) {
+ if (this.recordDevicePosition(o), o.status === 1 && Number.isFinite(o.duration) && o.duration > 0
+     && !(r.type === "radio" || r.is_live === true)) {
```

### P2 — 电台不参与"外部音源"识别

`matchDeviceStream` 用元数据时长与设备时长做比例比对，偏差超过阈值判定为 `foreign`。补全真实时长后，设备的错误值会触发该判定，导致连播被 `stop()` 掐断。

```diff
  matchDeviceStream(e, t) {
    let i = this.getCurrentSong();
-   if (e.status !== 1 || !i || i.duration <= 0 || e.duration <= 0) return "unknown";
+   if (e.status !== 1 || !i || i.duration <= 0 || e.duration <= 0
+       || i.type === "radio" || i.is_live === true) return "unknown";
```

### P4 — 运行时补全章节时长

新增方法（标记块 `miot-duration-enrich:v1`）：

| 方法 | 作用 |
| --- | --- |
| `parseShiyinStreamSid(u)` | 从 `/api/v1/jsplugin/<plugin>/stream?id=<source>\|<bookId>\|<chapterId>` 解析出章节标识 |
| `readDurationCache()` / `writeDurationCache(c)` | 读写 `songloft.storage`，key `miot.audiobook.durations.v1`，TTL 7 天 |
| `fetchShiyinChapters(source, bookId)` | 调 `/api/v1/jsplugin/shiyin/api/detail`，建立 `chapterId → 秒数` 映射 |
| `enrichDurations(songs)` | 给 `duration<=0` 的 radio 歌曲按 chapterId **精确匹配**补时长，绝不做集号猜测 |
| `applyEnrichedDurations()` | 若当前在播歌曲刚被补全时长，调用 `resetAutoNextTimer()` 按真实时长重挂定时器 |

触发点有两处，均为非阻塞调用：

1. `startPlaylist` — 加载歌单之后
2. `restoreFromConfig` — 插件重启恢复现场时（**这一处是 v2026.12.12.2 补上的**；v2026.12.12.1 只挂了第一处，导致长期播放不重新加载歌单时补丁完全不生效）

## 安装

```bash
# 1. 备份线上插件
adb -s <device>:5555 exec-out "cat /data/local/tmp/songloft/data/jsplugins/miot.jsplugin.zip" > miot_backup.zip

# 2. 用本目录的 main.js / plugin.json 覆盖对应文件后重新打包（保持纯 main.js 结构，勿编译为 .jsc）

# 3. 上传
curl -X POST -H "Authorization: Bearer <token>" \
  -F "file=@miot.jsplugin.zip;type=application/zip" \
  http://<host>:58091/api/v1/jsplugins/upload
```

`plugin.json` 已移除 `updateUrl` / `download_url` / `releaseSource`，避免被官方版本自动覆盖。

## 验证

```bash
# 日志应出现
[PlaylistManager] durations enriched filled=43 candidates=43 groups=1
[PlaylistManager] re-arming timer after duration enrich songId=1172 duration=182s

# 状态接口 duration 应变为真实值
curl -H "Authorization: Bearer <token>" \
  "http://<host>:58091/api/v1/jsplugin/shiyin/api/player/bootstrap"
# => "duration": 183, "position": 94.1
```

## 注意

- 本补丁修改的是官方插件，官方发布新版本后需重新应用。
- `canonical zipHash` 算法：对所有文件（排除 `plugin.json`）按相对路径排序，逐条 `sha256(path + "\n" + file_sha256 + "\n")` 后取总 SHA256。
