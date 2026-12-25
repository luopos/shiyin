# 拾音 · Shiyin

一个纯原生 Android 听书客户端：无 WebView、无 AndroidX、无 Gradle，`aapt2 + javac + d8` 直接出包。

界面不再内置任何内容源：源由用户自己添加的**在线订阅**提供，应用本身只负责解析和播放。
支持后台播放、系统媒体卡片、耳机线控、分页目录、跨页连播和离线目录缓存。

![首页](docs/screenshots/home.png)
![分页目录](docs/screenshots/directory.png)

## 内容源订阅

应用不附带、也不推荐任何具体内容源。要浏览内容，需要自己准备一个订阅 JSON：

- **我的 → 内容源 → 添加订阅**，填入订阅地址（`http://` 或 `https://`）。
  地址既可以是拾音订阅 JSON，也可以是洛雪 `.js` 音源脚本，添加时自动识别格式；
  也可以直接选本机 `.js` 文件导入。
- 下载成功后缓存在本地，之后断网也能用；**管理订阅** 里可以刷新或删除，
  订阅 JSON 与洛雪脚本在同一个清单里统一列出。
- **内容源列表统一展示**：订阅源（源1 / 源2 / 源3）排在最前，洛雪渠道紧跟其后，
  同一列表里逐个点开即可「立即测试这个源 / 手动屏蔽 / 恢复」。
- 订阅清单和首页推荐均写入本地，自动更新周期统一为 24 小时。周期内不重新请求
  清单或推荐接口；首页切页复用原页面，重启恢复上次推荐。图片及播放等请求独立进行。
- 超过周期后在使用应用时后台静默更新，仍先显示旧推荐。失败保留旧内容并等下一周期，
  避免反复启动或切页重复重试。**刷新全部订阅** / 单项 **立即刷新** 可随时强制更新。
- 推荐按内容源分别缓存，单个源失败不会清空其它板块；源配置改变后重新获取对应推荐。
- 目录自适应：配了 `chapters.paged` 但上游接口忽略分页参数、一次返回整本目录时，自动按每页 50 集在本地切片，页码、总集数与跨页连续性保持一致。
- 分类支持根分类、子分类筛选及分类书目分页；分类树本地保存 24 小时，失败保留旧分类。
  首次升级 2.8 会后台补刷一次订阅结构，之后继续沿用更新周期。
- 删除订阅会同时移除它提供的源，书架里对应的书将无法继续播放。

订阅格式（`format` 可省略，但写了就必须是 `shiyin-sources`）：

```json
{
  "format": "shiyin-sources",
  "version": 1,
  "name": "我的源",
  "sources": [
    {
      "id": "demo",
      "name": "演示源",
      "desc": "说明文字",
      "headers": { "Referer": "https://example.com/" },
      "search": {
        "url": "https://example.com/api/search?kw={kw}&page={page}",
        "items": "data.list",
        "fields": { "id": "id", "title": "name", "author": "author" }
      },
      "categories": {
        "url": "https://example.com/api/cats",
        "items": "data.cats",
        "fields": { "id": "id", "name": "name", "children": "children" },
        "page": {
          "url": "https://example.com/api/list?cat={cat}&page={page}",
          "items": "data.list",
          "fields": { "id": "id", "title": "name" },
          "hasMore": "data.has_more"
        }
      },
      "detail": {
        "url": "https://example.com/api/book/{id}",
        "meta": "data.book",
        "fields": { "id": "id", "title": "name", "cover": "cover" },
        "chapters": {
          "items": "data.chapters",
          "fields": { "id": "id", "title": "name" },
          "paged": {
            "url": "https://example.com/api/chapters?id={id}&pn={page}",
            "items": "data.list",
            "total": "data.total",
            "hasMore": "data.has_more"
          }
        }
      },
      "play": {
        "url": "https://example.com/api/play?cid={chapterId}",
        "field": "data.url"
      }
    }
  ]
}
```

约定：

- 模板变量：`{kw}`（自动 URL 编码）、`{page}`、`{page0}`、`{page1}`、`{id}`、`{cat}`、`{chapterId}`。
- 路径用点号分隔，纯数字段表示数组下标，例如 `data.list.0.name`；取不到时按空串处理。
- `fields` 把输出字段映射到 JSON 路径，不写则用同名字段。
- `search` / `categories` / `detail` / `play` 都是可选的：没有 `search` 就不出现在搜索页，没有 `paged` 就整本取回后本地每 50 集切片。
- 引擎只发 HTTP 请求和读 JSON，**不执行任何脚本**。

### 本地搜索规则（`search.rules`）

订阅只负责下发「规则」，搜索请求由 App **在本机直接执行**，不再必须先经过订阅服务器。

适用场景：源站只对直连友好（经服务器中转时会遇到证书链拒绝、出口 IP 限制或限流）。
放到本地执行后，每个用户走自己的网络出口，也不容易一起被限制。

**兼容与回退顺序**：

1. 订阅里 `search.rules` 非空 → App 按顺序在本地逐条尝试，第一条返回**非空结果**的规则生效。
2. 某条规则网络超时、返回非 2xx、解析报错、返回体里带非空 `error` 字段，或结果为空 → 自动换下一条。
3. 所有本地规则都没拿到结果 → 回退到 `search.url`（原有代理接口，作为最后兜底）。
4. 不认识的 `search.rules` 字段的旧版 App 会直接忽略它，只走 `search.url`，互不冲突。

**模板变量**（用于 `url`）：`{kw}`（自动 URL 编码）、`{page}`（1 起）、`{page0}`（页码-1）、`{page1}`（页码+1）、`{pagePrefix}`（第 1 页为空串，第 n 页为 `n/`）。

**规则字段**：

| 字段 | 说明 |
| --- | --- |
| `type` | `"html"` 或 `"json"`，默认 `json` |
| `url` | 请求地址模板 |
| `headers` | 可选，请求头，与源级 `headers` 合并（同名以规则内为准） |
| `itemSelector` | 仅 `html`：每条结果的 CSS 选择器（jsoup 语法） |
| `items` | 仅 `json`：结果数组的点路径，默认 `items` |
| `fields` | 字段映射（见下） |

`fields` 支持的键：`id`、`title`（必需）、`author`、`narrator`、`cover`、`desc`。

- **`json` 规则的字段值**：字符串，JSON 点路径（如 `"data.name"`），可省略写同名字段。
- **`html` 规则的字段值**：对象 `{ "selector": "...", "attr": "...", "regex": "..." }`
  - `selector`：相对当前结果条目查找的选择器；不写或写 `"@"` 表示条目自身。
  - `attr`：可选，取该属性值（如 `href`、`src`）；不写则取元素文本。
  - `regex`：可选，对取到的值再做一次正则提取，取第一个分组（无分组则取整体）；匹配不到该条跳过此字段。

> 规则引擎仍然**不执行任何脚本**，只做 HTTP 请求、JSON 解析与 CSS 选择器匹配。

#### 示例（虚构域名，仅演示写法）

下面示例中的 `example.com`、`api.example.com` 均为演示用域名，请替换成你自己的接口地址。

**示例 1：JSON 接口 + 失败降级 + 代理兜底**

```json
{
  "id": "demo",
  "name": "示例源",
  "desc": "本地规则示例",
  "headers": { "Referer": "https://example.com/" },
  "search": {
    "url": "https://proxy.example.com/search?kw={kw}&page={page}",
    "items": "items",
    "fields": { "id": "id", "title": "title", "author": "author", "cover": "cover" },
    "rules": [
      {
        "type": "json",
        "url": "https://api.example.com/v1/search?keyword={kw}&page={page}",
        "items": "data.list",
        "fields": {
          "id": "bookId",
          "title": "name",
          "author": "authorName",
          "cover": "coverUrl"
        }
      },
      {
        "type": "json",
        "url": "https://backup.example.com/search?q={kw}&pn={page0}",
        "items": "result.books",
        "fields": {
          "id": "id",
          "title": "title",
          "author": "author",
          "cover": "pic"
        }
      }
    ]
  }
}
```

上面这个例子里：先直连 `api.example.com`；失败则试 `backup.example.com`（注意它的页码参数用的是从 0 开始的 `{page0}`）；两者都没结果时，回退到 `search.url` 指向的 `proxy.example.com`。

**示例 2：HTML 网页解析**

假设搜索结果页的结构大致是：

```html
<div class="result-list">
  <div class="card">
    <a class="title" href="https://example.com/book/1024.html">示例有声书</a>
    <span class="author">示例作者</span>
    <img class="cover" src="https://example.com/cover/1024.jpg">
  </div>
</div>
```

对应的规则写法：

```json
{
  "type": "html",
  "url": "https://example.com/search/{pagePrefix}{kw}",
  "headers": {
    "User-Agent": "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36",
    "Referer": "https://example.com/"
  },
  "itemSelector": ".result-list .card",
  "fields": {
    "id":     { "selector": "a.title", "attr": "href", "regex": "/(\d+)\.html" },
    "title":  { "selector": "a.title" },
    "author": { "selector": "span.author" },
    "cover":  { "selector": "img.cover", "attr": "src" }
  }
}
```

说明：

- `{pagePrefix}` 在这个 URL 里第 1 页展开为空，第 2 页起变为 `2/`、`3/`。如果目标站点的分页写法不同（例如 `?page={page}`），直接在 `url` 里用 `{page}` 即可。
- `id` 字段用 `regex` 从链接 `/1024.html` 中提取出纯数字 `1024`，后续拿这个 id 去请求 `detail` 接口。
- 很多网页搜索对 User-Agent 有要求，建议像示例一样在规则 `headers` 里显式带上浏览器 UA。

#### 本地规则与详情接口的衔接

本地搜索规则返回的每条 `Book` 会带有源 `id`（App 自动回填）。点击搜索结果后，App 仍按订阅里的 `detail`、`play` 配置去取详情和播放地址，所以这两部分可以照常指向你自己的服务接口，不受搜索本地化的影响。

#### 本地目录分页规则（`detail.chapters.paged.rules`）

章节列表同样支持「订阅只下发规则、App 本地执行」，手机与 TV 端通用：

- 配了 `detail.chapters.paged` 的源会按页拉目录（每页固定 **50** 条，`page` 从 **0** 开始）；
- `paged.rules` 非空时，App 优先在本地逐条执行，第一条返回**非空章节目录**的规则生效；
- 网络失败、非 2xx、返回非空 `error`、`apiStatus` 非 0、`status` 形如 `n1006` 或解析为空，自动换下一条；
- 所有本地规则失败时，回退到 `paged.url`；没配 `paged` 的旧订阅则回退到原有整本 `detail.url`；
- 播放中跨页继续取章节也走同一套本地规则。

**`paged.rules` URL 模板变量**：

| 变量 | 含义 |
| --- | --- |
| `{id}` / `{bookId}` | 书籍 id（已 URL 编码） |
| `{page}` / `{page0}` | 从 0 开始的页码（第 1 页为 0） |
| `{page1}` / `{pageNum}` | 从 1 开始的页码（第 1 页为 1） |
| `{pageSize}` | 固定为 `50` |

**`fields` 字段映射**（支持 `id`、`title`、`duration`、`paid`、`paidAny`）：

- 值为字符串时是 JSON 点路径（如 `"name"`）；
- `id` 的值若包含 `{...}`，会按模板拼接：优先取当前条目字段，取不到再取上下文变量（`bookId` / `id`）。例如 `"{bookId}*{section}"`；
- `paid`：布尔 `true`、非零数字或 `"1"` 视为付费；
- `paidAny`：点路径数组，任一字段为真即视为付费（适合付费标志分散在多个字段的接口）。

示例（虚构域名，仅演示写法）：

```json
{
  "detail": {
    "url": "https://proxy.example.com/detail?id={id}",
    "meta": "book",
    "fields": { "id": "id", "title": "title" },
    "chapters": {
      "items": "chapters",
      "fields": { "id": "id", "title": "title", "duration": "duration", "paid": "paid" },
      "paged": {
        "url": "https://proxy.example.com/chapters?id={id}&page={page}",
        "items": "chapters", "total": "total", "hasMore": "hasMore",
        "fields": { "id": "id", "title": "title", "duration": "duration", "paid": "paid" },
        "rules": [
          {
            "type": "json",
            "url": "https://api.example.com/book/{id}/menu?pn={page1}&size={pageSize}&sort=0",
            "headers": { "Referer": "https://example.com/" },
            "items": "data.list",
            "total": "data.total",
            "fields": {
              "id": "{bookId}*{secNo}",
              "title": "chapterName",
              "duration": "seconds",
              "paid": "price",
              "paidAny": ["vipOnly"]
            }
          }
        ]
      }
    }
  }
}
```

### 桌面播放器小部件与通知卡片

- **通知栏播放器**：使用 App 自带的实色深色卡片（RemoteViews），不依赖系统 ROM 的透明媒体模板，文字与封面、控制按钮始终高对比可见；锁屏、耳机与蓝牙按键仍由 MediaSession 正常响应。
- **桌面播放器小部件（仅手机版）**：长按手机桌面 → 添加小部件/窗口小工具 → 找到「拾音播放器」拖入桌面。卡片实时显示封面、书名、章节与播放进度，可直接点击上一集、播放/暂停、下一集；点卡片空白处打开播放页。进度由播放服务在播放时主动推送，未播放时不定时唤醒，省电。

### 统一本地规则引擎

搜索、目录、播放三类请求现在共用一套规则引擎（`LocalRules`），订阅只下发规则，App 在本机直连上游：

| 场景 | 规则位置 | 说明 |
| --- | --- | --- |
| 搜索 | `search.rules` | JSON 点路径或 HTML CSS 选择器 |
| 目录 | `detail.chapters.paged.rules` | 按页拉取，每页固定 50 集 |
| 播放 | `play.rules` | 多上游降级，逐条尝试直到拿到地址 |

**规则字段**：

| 字段 | 说明 |
| --- | --- |
| `type` | `json`（默认）/ `text`（响应体就是地址）/ `html` |
| `method` | `GET`（默认）/ `POST` |
| `url` | 请求地址模板 |
| `body` | POST 请求体模板（同样支持变量替换） |
| `headers` | 请求头；值里的 `{session}` 会替换为每次请求新生成的会话 UUID |
| `items` | JSON：结果数组的点路径 |
| `field` / `fieldBy` | JSON：单值字段路径 / 数组中每条记录取地址的字段名 |
| `itemSelector` | HTML：每条结果的 CSS 选择器 |
| `total` / `hasMore` | JSON：总数与是否还有更多的字段路径 |
| `errorKeys` | JSON：这些字段非空即视为失败（如上游自报的 `msg`） |
| `paidAsError` | 上游提示含「收费/购买」时按付费章节处理，给出明确提示 |
| `urlRegex` | 从响应正文用正则提取地址 |
| `fields` | 字段映射（`id`/`title`/`author`/`narrator`/`cover`/`desc`/`duration`/`paid`/`paidAny`） |

**行为**：

- 规则按顺序执行，第一条返回非空结果的生效；
- 单条规则超时上限 6 秒，某个上游挂起不会拖垮整条降级链；
- 付费章节直接给出明确提示（所有上游结论一致时不再逐条白等）；
- 字段映射里 `{key}` 先取条目自身的同名字段，取不到再取请求上下文（如 `bookId`）；
- `paidAny` 是点路径数组，任一字段为真即视为付费 —— 有些接口 `listenPrice` 恒为 0 而 `payType` 非 0 才表示付费。

模板变量：`{kw}`、`{page}`、`{page0}`、`{page1}`、`{pagePrefix}`、`{id}`、`{bookId}`、`{pageSize}`、`{chapterId}`、`{section}`、`{rid}`、`{session}`。

示例（虚构域名，仅演示写法）：

```json
{
  "search": {
    "url": "https://proxy.example.com/search?kw={kw}&page={page}",
    "items": "items",
    "fields": { "id": "id", "title": "title" },
    "rules": [
      {
        "type": "json",
        "method": "POST",
        "url": "https://api.example.com/v1/search",
        "headers": { "X-Session": "{session}" },
        "body": "{\"keyword\":\"{kw}\",\"page\":{page}}",
        "items": "data.list",
        "fields": { "id": "bookId", "title": "name" }
      }
    ]
  },
  "detail": {
    "url": "https://proxy.example.com/detail?id={id}",
    "meta": "book",
    "chapters": {
      "items": "chapters",
      "paged": {
        "url": "https://proxy.example.com/chapters?id={id}&page={page}",
        "items": "chapters", "total": "total",
        "rules": [
          {
            "type": "json",
            "url": "https://api.example.com/book/{id}/menu?pn={page1}&size={pageSize}",
            "items": "data.list",
            "total": "data.total",
            "fields": {
              "id": "{bookId}*{secNo}",
              "title": "chapterName",
              "duration": "seconds",
              "paidAny": ["price", "vipOnly"]
            }
          }
        ]
      }
    }
  },
  "play": {
    "url": "https://proxy.example.com/play?id={chapterId}",
    "field": "url",
    "rules": [
      {
        "type": "json",
        "url": "https://api.example.com/play/{chapterId}",
        "items": "list",
        "fieldBy": "path"
      },
      {
        "type": "text",
        "url": "https://cdn.example.com/{chapterId}.m4a"
      }
    ]
  }
}
```

## 功能

**浏览与搜索**

- 首页推荐、分类、搜索都由订阅源提供
- 跨源搜索，搜索历史，旧请求自动作废，不会出现「搜 A 显示 B」
- 搜索结果**只按书名匹配**：标题不含关键词的结果直接过滤掉，减少噪音
- 跨源结果按源优先级排序：源1 / 源2 / 源3 的结果排在洛雪渠道之前
- 书籍详情：封面、作者/演播、简介展开、加入书架

**播放源健康检测**

- 「我的 → 内容源 → 播放源定时测试」按闹钟周期自动实测每个源：
  搜索 → 目录 → 取播放地址 → 拉音频首字节
- 测不通的源自动屏蔽（首页、分类、搜索不再出现），后续测通会自动放出来
- 可切换周期（1 / 6 / 24 小时）、手动立即检测，也可对单个源手动屏蔽或恢复
- 全部源都测不通时判定为本机网络问题，本轮不做任何屏蔽

**分页目录**

- 每页固定 50 集，页尾「上一页 / 第 x/y 页 / 下一页」，点页码可输入跳转
- 有缓存先显示再后台刷新；刷新失败保留当前页，照样能播
- 打开书时按上次进度直接落到对应页并定位该行，继续播放恢复原位置
- 历史集数超过最新目录时提示「目录已更新」，不会把你甩回第一集

**播放**

- 前台服务 + `MediaSession`：通知栏/锁屏显示封面、书名、章节、进度，支持播放暂停、上一集下一集、拖动进度、停止
- 音频焦点：来电等临时打断自动暂停、恢复后续播；手动暂停主动放弃焦点
- 耳机拔出自动暂停
- 播放进度每 5 秒落盘，暂停/切页/退出都会补存
- 播放器只持有当前一页 50 集，播到页尾自动加载下一页继续，失败可重试同一目标

**后台存活**

- `mediaPlayback` 前台服务 + `WAKE_LOCK`
- 设置页提供通知权限申请、电池优化白名单入口、厂商自启动说明
- 可选「开机续听提醒」（默认关闭，只发通知不自动播放）

## 技术栈

| 项目 | 选择 |
| --- | --- |
| 语言 | Java 11 |
| UI | Android 原生 View（LinearLayout / ListView / 自绘控件） |
| 最低版本 | minSdk 24，targetSdk 33 |
| 构建 | `aapt2 → javac → jar → d8 → zipalign → apksigner`（无 Gradle） |
| 第三方依赖 | 仅 `jsoup`（解析播客 RSS） |
| 包名 | `com.shiyin.app` |

不用 AndroidX 是刻意的：整个工程 30 个源文件、约 6500 行，加上一个 400KB 的 jar 就能编，
省掉 Gradle、AGP、依赖下载和一堆版本冲突。

## 目录结构

```
native/
├── AndroidManifest.xml
├── build.sh                     # 主包构建脚本
├── assets/catalog.json          # 旧版内置分类表（订阅版不再使用）
├── libs/jsoup.jar               # 唯一的第三方依赖
├── res/                         # 图标、主题、字符串
├── docs/screenshots/            # 说明文档用截图
├── src/com/shiyin/app/
│   ├── App.java                 # 全局初始化（Cookie、Prefs、订阅源注册）
│   ├── MainActivity.java        # 首页 / 分类 / 书架 / 我的
│   ├── model/                   # Book、Chapter、Cat
│   ├── net/                     # Http（带退避重试）、Api、AppUpdate
│   ├── source/                  # 源抽象 + 订阅引擎 + 分页仓库
│   │   ├── Source.java          # 源抽象 + ChapterPage 契约
│   │   ├── JsonSource.java      # 订阅源引擎（模板 + JSON 路径）
│   │   ├── Subscriptions.java   # 订阅下载、缓存、注册
│   │   ├── ChapterRepository.java # 分页缓存与并发合并
│   │   └── Sources.java         # 源注册表（默认不含内置源）
│   ├── play/                    # Player、PlayerService、BootReceiver
│   ├── store/Prefs.java         # 书架、进度、设置、分页缓存
│   ├── ui/                      # 详情、播放、搜索、后台设置、适配器
│   └── util/                    # 图片加载、后台线程、UI 工具
└── tests/                       # 独立 instrumentation 测试 APK
```

## 下载与 GitHub 自动编译

安装包在仓库的 **Releases** 页面下载，附带 `SHA256SUMS` 校验文件。

仓库通过 `.github/workflows/android.yml` 自动构建，不需要在本机安装编译环境：

- 推送到 `main`：自动构建、校验签名并上传 APK 到对应 Actions 运行的 Artifacts（保留 30 天）。
- 手动运行：进入 **Actions → Android APK → Run workflow**。
- 推送 `v` 开头的版本标签：构建成功后自动创建或更新 GitHub Release，上传 APK 与校验文件。
- App 的「我的 → 关于 → 检查更新」会查询最新正式发布；发现新版本后可直接打开对应 Release 页面下载。
- 标签须与 `AndroidManifest.xml` 的 `versionName` 一致，例如 `v2.3` 对应 `2.3`；新版本还应递增 `versionCode`。

云端使用 JDK 17、Android SDK Platform 33 与 Build Tools 34.0.0，直接运行原有构建脚本。
会编译独立测试 APK，但不会在云端启动模拟器执行回归测试。

签名材料只保存在仓库的 **Settings → Secrets and variables → Actions**：
`SHIYIN_KEYSTORE_BASE64`（签名库的 Base64）、`SHIYIN_KEYSTORE_PASS`、`SHIYIN_KEYSTORE_ALIAS`。
当前沿用已有 APK 的开发签名，并校验公开证书指纹，确保后续构建的签名一致。
缺少签名配置时构建会失败，不会临时生成另一套签名。不要把签名库或密码提交到源码。
Fork 仓库需配置自己的 Secrets，并在工作流中更新公开证书指纹；不同签名无法覆盖安装原包。

## 编译

只需要 JDK 17、Android SDK（build-tools 含 `aapt2`/`d8`/`zipalign`/`apksigner`）和 Python 3，
**不需要 Gradle，也不需要任何外部 jar**。脚本支持用环境变量覆盖默认路径：

```bash
export ANDROID_SDK_ROOT=/path/to/android-sdk
export ANDROID_BUILD_TOOLS=$ANDROID_SDK_ROOT/build-tools/34.0.0
export ANDROID_PLATFORM=$ANDROID_SDK_ROOT/platforms/android-33
export JAVA_HOME=/path/to/jdk-17

cd native
bash build.sh
# 产物：build/signed/shiyin.apk
```

签名默认用 `~/.android/debug.keystore`，不存在会自动生成一个，保证克隆下来直接能编。
要打正式包就指定自己的 keystore：

```bash
export SHIYIN_KEYSTORE=/path/to/release.jks
export SHIYIN_KEYSTORE_PASS=******
export SHIYIN_KEYSTORE_ALIAS=your-alias
```

> 两个踩过的坑，脚本里已经绕开：
> 1. `d8.bat` 在 Git Bash 下按 Windows 工作目录解析相对路径，会报
>    `NoSuchFileException`。改成先 `jar cf program.jar`，再用
>    `java -cp d8.jar com.android.tools.r8.D8` 传绝对路径。
> 2. `core.autocrlf=true` 会把 `.sh` 提交成 CRLF，到 Linux 上直接跑不起来。
>    仓库里加了 `.gitattributes` 强制 shell/源码用 LF。

## 测试

测试是**独立 APK**，不会打进正式包：

```bash
cd native
bash build.sh            # 先出主包（测试需要主包的 classes 与 program.jar）
bash tests/build.sh      # 出 tests/build/test.apk

adb install -r build/signed/shiyin.apk
adb install -r tests/build/test.apk
adb shell am instrument -w com.shiyin.test/com.shiyin.test.PlaybackTest
```

当前 **36 项**回归覆盖：

- 目录：载入动画、缓存保留章节 ID、首批只请求第 1 页、部分缓存不冒充整本、
  翻页全局序号、末页条数、失败重试
- 播放：本地音频起播、后台进度推进、暂停/续播、seek、音频焦点抢占与恢复、
  耳机断开、进度落盘、通知栏上一集/下一集、停止释放媒体会话
- 分页播放：第 50→51 集跨页、51→50 回退、自然播完自动跨页、
  跨页请求失败后重试不回第一集、加载中暂停不自动出声、切书旧回调隔离、
  第 101 集历史定位与 seek 恢复、空队列清理

真实接口冒烟（不下载音频，只验证目录）：

```bash
adb shell am instrument -w -e live 1 com.shiyin.test/com.shiyin.test.PlaybackTest
```

## 分页是怎么做的

`Source.chapterPage(Book, int page)` 返回 `ChapterPage`：

```java
public static class ChapterPage {
    public Book meta;
    public List<Chapter> chapters = new ArrayList<>();
    public int page;            // 0 起
    public int total = -1;      // 整本集数，未知为 -1
    public boolean hasMore;
    public boolean networkPaged;  // 是否真的走了服务端分页
}
```

- 订阅里配了 `chapters.paged` 的源走服务端分页：一次只取 50 条，`total` / `hasMore` 决定还有没有下一页。
- 没配 `paged` 的源用默认实现：整本取回后本地切片，带 3 本 / 10 分钟内存缓存与同书请求合并，
  首批仍然要等一次完整请求，只是界面按 50 条分批渲染。
- 缓存写在独立的 `shiyin_chapter_pages`（7 天、每书 24 页、全局 96 页），
  不覆盖旧的整本目录缓存；旧缓存在网络失败时兜底。

## 洛雪音源兼容（App 本地）

除在线订阅外，App 本地还可以导入洛雪（LX Music）格式的 `.js` 音源脚本，作为独立的搜索与播放入口。
在线订阅只下发拾音自己的 JSON 规则，不参与脚本执行，也不把脚本塞进订阅清单。

- 入口：「我的 → 内容源 → 添加订阅」可以直接填洛雪 `.js` 链接（自动识别格式），
  也可以从「洛雪脚本设置」从链接或本地 `.js` 文件导入。
  导入多个脚本时，内容源设置页不再逐条列出重复平台行，统一收敛到渠道摘要
  （酷我、QQ音乐、网易云、酷狗、咪咕、喜马拉雅），并在内容源列表里按「渠道」标签逐行列出。
- **管理订阅** 统一列出订阅 JSON 与洛雪脚本，都能「立即刷新 / 删除」；
  洛雪脚本从链接导入时会记住来源地址，刷新即重新下载脚本并替换旧版本。
- 引擎：内置 QuickJS 原生库，在独立线程运行脚本，不依赖系统 WebView；
  定时器、Promise/async 微任务与网络回调都在同一事件队列线程执行。
- 能力：导入时读取脚本实际声明的平台（如 `kw` / `tx` / `wy` / `kg` / `xm` 等），
  采用「专辑搜索 → 专辑曲目目录」模式：搜索结果是一张张专辑/有声书，进入后按专辑 ID
  拉取曲目列表（带该平台的 `musicInfo`），与拾音「书 → 多集」结构一致；
  播放地址交给脚本的 `musicUrl` 处理。支持启用/停用/删除，以及
  「自检链路」（搜索 → 目录 → 取链 → 音频首字节拉取）。
- **渠道与多源竞速**：搜索页渠道标签用简短播放渠道名（酷我 / QQ音乐 / 网易云 / 酷狗 / 咪咕 / 喜马拉雅），
  不带脚本名后缀，同一平台只保留一个渠道入口。该渠道下所有启用且声明支持该平台的脚本并发竞速，
  谁先返回有效 `http(s)` 播放地址就用谁，其余任务立即取消；不做付费预判，有地址即用。
- **精准搜索**（默认开启，可在同一入口切换）：音乐平台模糊搜索会把同名歌曲、
  影视原声带、主题曲/插曲排在前面；精准模式只按书名匹配（标题必须含关键词），
  再按相关性打分排序，过滤「原声/主题曲/插曲/伴奏」等噪音，多集有声书优先；
  关闭后保留平台原始顺序。跨源搜索时订阅源（源1 / 源2 / 源3）的结果排在渠道结果之前。
- **停用状态可见**：洛雪脚本全部停用时，对应渠道不会出现在搜索页；「洛雪脚本设置」会明确标出
  「N 个已停用（渠道不显示）」，重新导入同一脚本默认恢复启用。
- **音质自适应回退**：不假定所有洛雪脚本都支持 320k。按「偏好码率 → 另一档有损码率（128k/320k）→ 脚本声明的其它音质（如 flac）」顺序尝试，每档解析后拉取音频首字节验证，优先用能真正拉到音频的音质；同一偏好下记住上次通过的音质，减少每次播放先撞不支持码率的延迟。
- **渠道健康检测**：洛雪渠道和其它源一样参与「播放源定时测试」，
  测不通自动屏蔽、恢复后自动放回，也可在内容源列表里手动屏蔽或恢复。
- 脚本宿主仅提供最小 `lx.request / lx.on / lx.send / lx.utils` 兼容 API，
  网络请求全部由 App 本地发出。

导入示例（仅为格式说明，音源由使用者自行提供）：

```text
我的 → 内容源 → 洛雪音源兼容（App 本地） → 从链接导入
  输入：https://example.com/sources/my-source.js
```

注意：脚本声明支持某平台，不等于能解析该平台的付费或有声书章节；
导入后请用「自检链路」确认实际可用。仅处理脚本本身已公开提供、且使用者有权播放的资源。

## Songloft 插件版

同一套内容源逻辑也做成了 [Songloft](https://songloft.com) 的 JS 插件，跑在电视盒子/群晖上，
配合小爱音箱语音点歌听书，并提供一个网页播放器（1:1 复刻 App 的 TV 界面）。

目录：[`songloft-plugin/`](songloft-plugin/) —— 安装与配置见
[`songloft-plugin/README.md`](songloft-plugin/README.md)。

- 依赖宿主 Songloft `>= 2.6.0` 与 MIoT 插件（小爱音箱设备托管）
- 后端端点：搜索 / 详情 / 订阅 / 导入 / 播放器控制（选集、进度、自动连播、移除）
- 前端页面由插件根路由 `/api/v1/jsplugin/<entry>/` 直出，无需单独部署

## 已知限制

- 应用不内置内容源，首次使用必须自己添加订阅，否则首页、分类和搜索都是空状态。
- 订阅由使用者自行提供，其可用性、合法性和内容质量由订阅作者与使用者负责。
- 部分内容源有付费/试听限制，本客户端不做任何绕过，按接口返回原样处理。
- 厂商「自启动」开关无法可靠读取，设置页只做引导，不保证后台常驻。
- 被系统「强行停止」后不会自动恢复播放。

## 免责声明

本项目仅用于 Android 客户端开发与逆向工程的学习研究，不托管、不分发任何音视频内容，
也不附带任何内容源。所有内容均来自使用者自行添加的第三方订阅。请勿用于商业用途；
由此产生的版权或服务条款问题由使用者自行承担。
若要长期使用，建议接入自己有授权的合法内容源。

仓库未附带开源许可证，默认保留所有权利。
