# 拾音 TV · Songloft 插件版

把拾音听书的播放管理搬到网页上：书架、选集、进度、自动连播都通过浏览器操作，
声音由已安装 **MIoT 插件** 的小爱音箱输出。UI 按本仓库 `tv/` 目录的拾音 TV 端
代码 1:1 复刻（配色、卡片、焦点态、布局均取自 `Ui.java` / `TvWidgets.java`）。

这是一个 **Songloft JS 插件**，不是 Android 客户端。它与本仓库的原生 App 共享
「拾音」品牌和 TV 界面设计，但运行在 Songloft 宿主里，面向电视盒子 / 音箱场景。

## 功能

- **书架**：封面网格 +「继续收听」列表，来自宿主歌单（radio 类型）
- **详情**：书籍信息、简介、分页目录；点章节即可在小爱音箱上从该集起播
- **播放**：播放/暂停、上一集/下一集、倍速、音量、自动连播开关；电台类型不支持拖进度
- **内容源**：订阅 JSON 管理（添加/刷新/删除）、跨源搜索（结果按源分组，可一键只看某源）、查看章节、导入全本
- **移除**：从书架移除（保留音频）或彻底删除书籍和音频
- **语音点播**：`topone` 端点识别「听书/评书/有声书」前缀的小爱语音查询，自动返回首条结果
- **响应式 UI**：宽屏走 TV 端左侧导航竖栏，窄屏走顶部横排，跟 TV 代码的
  `isPortrait()` 两套分支对应

## 依赖

1. **Songloft 宿主**（≥ 2.6.0），插件入口 `entryPath = shiyin`
2. **MIoT 插件**（同宿主）提供小爱音箱播放器代理，端点前缀 `/api/v1/jsplugin/miot/api`
3. 一个听书订阅 JSON（插件不预置默认订阅，请在「首页 → 订阅源」里添加自己的订阅地址）

插件通过 Songloft 提供的 `getToken()` / `getHostUrl()` 调宿主 API，**不在源码里保存任何
token、账号或设备 ID**；小爱设备从 MIoT `/accounts` 动态取第一个 managed 设备。

## 安装

用 Songloft 插件 CLI 构建并热更新到宿主（把 host / token 换成你自己的）：

```bash
cd songloft-plugin
npm install
node test-home.cjs --sync
npm run build
npx songloft-plugin dev --host http://<宿主IP>:58091 --token <你的token> --once
```

构建会把 `src/main.js` 编译成 `main.jsc`，连同 `static/`、`plugin.json` 打成
`dist/shiyin.jsplugin.zip`。也可在 Songloft 管理界面里上传这个 zip 安装。

安装后访问：

```
http://<宿主IP>:58091/api/v1/jsplugin/shiyin/
```

## 目录结构

```
songloft-plugin/
├── plugin.json          # 插件清单：名称、版本、权限、publicPaths
├── package.json         # 构建依赖 @songloft/plugin-builder
├── src/main.js          # 插件全部逻辑：订阅引擎 + 代理后端 + pageIndex() 网页 UI
└── static/index.html    # 由 pageIndex() 生成的静态首页，供宿主根路由直出
```

`static/index.html` 必须与 `src/main.js` 里的 `pageIndex()` 保持同步。修改 UI 后重新
生成该静态页，再走一遍 build + dev 推送。

## 后端端点

`publicPaths` 声明的免鉴权端点（供网页前端直连）：

| 端点 | 说明 |
| --- | --- |
| `GET /api/player/bootstrap` | 设备 + 播放状态 + 书架 + 自动连播开关 |
| `GET /api/player/books` | 书架书目列表 |
| `GET /api/player/episodes` | 某本书的章节列表 |
| `POST /api/player/control` | 播放 / 暂停 / 切集 / 倍速 / 音量 / 从第 N 集播放 |
| `POST /api/player/autoplay` | 自动连播开关（存插件 storage） |
| `GET /api/player/cover` | 封面代理，转 base64 data URL（宿主封面接口需 token） |
| `POST /api/player/remove` | 从书架移除（保留音频）或彻底删除 |
| `GET /api/search` / `POST /api/search/topone` | 搜索 / 小爱语音点播 |
| `GET /api/detail` / `POST /api/import` | 章节详情 / 导入全本 |
| `GET /api/recommendations` | 普通模式首页的分类书目与封面，无需播放源订阅 |
| `GET /api/subscriptions` / `POST /api/subscriptions` | 订阅管理 |
| `GET /api/sources` / `GET /api/base` / `GET /stream` | 源列表 / 公网 base / 音频流代理 |

## 本地搜索规则（`search.rules`）

与手机/TV 端一致，插件的 `srcSearch` 也支持订阅下发的本地搜索规则，在 Songloft 宿主内直接执行：

1. 订阅里 `search.rules` 非空时，按顺序逐条尝试，第一条返回非空结果的规则生效；
2. 网络失败、非 2xx、非 JSON（JSON 规则）、解析为空、或返回带非空 `error` 字段 → 自动换下一条；
3. 所有本地规则都失败 → 回退 `search.url`；
4. 不带 `rules` 的订阅保持原有行为，不受影响。

插件内置了轻量 HTML 解析器与 CSS 选择器子集（支持标签、`.class`、`#id`、`[attr=val]`，以及空格分隔的后代选择器），
无需在宿主内引入 jsoup。规则字段写法与主 App 一致（`type`、`url`、`headers`、`itemSelector`、`items`、`fields`），
模板变量额外支持 `{pagePrefix}`（第 1 页为空串，第 n 页为 `n/`）。

示例（虚构域名，仅演示写法）：

```json
{
  "search": {
    "url": "https://proxy.example.com/search?kw={kw}&page={page}",
    "items": "items",
    "fields": { "id": "id", "title": "title" },
    "rules": [
      {
        "type": "html",
        "url": "https://example.com/search/{pagePrefix}{kw}",
        "headers": { "User-Agent": "Mozilla/5.0 (Windows NT 10.0; Win64; x64) Chrome/120.0.0.0 Safari/537.36" },
        "itemSelector": ".result .item",
        "fields": {
          "id": { "selector": "a.t", "attr": "href", "regex": "/(\d+)\.html" },
          "title": { "selector": "a.t" },
          "author": { "selector": "span.author" },
          "cover": { "selector": "img", "attr": "src" }
        }
      },
      {
        "type": "json",
        "url": "https://api.example.com/search?kw={kw}&page={page}",
        "items": "data.list",
        "fields": { "id": "id", "title": "name", "author": "author" }
      }
    ]
  }
}
```

## 已知限制

- 小爱音箱的电台类型不支持拖动进度，只能选集或用上一集/下一集
- 宿主 `/api/v1/songs/radio` 入库不去重，插件侧按章节标题指纹做幂等，重复导入同一本
  只补缺失章节
- 同一系列不同分册（如「奶龙上学记|一年级」和「二年级」）用
  `source:bookId` 作为歌单唯一键，避免同名覆盖
- 本插件不托管、不分发任何音视频内容，只做订阅解析和播放代理；内容来源与使用
  合法性由订阅作者和使用者负责

仓库未附带开源许可证，默认保留所有权利。
