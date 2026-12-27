# 拾音 · Shiyin

一个纯原生 Android 听书客户端：无 WebView、无 AndroidX、无 Gradle，`aapt2 + javac + d8` 直接出包。

**支持落雪（LX Music）音源脚本** —— 直接导入 `.js` 音源即可获得酷我 / QQ音乐 / 网易云 / 酷狗 / 咪咕 / 喜马拉雅 等播放渠道，
与自己的订阅源并存使用；脚本在 App 本地沙箱执行，支持多源竞速与音质自适应回退。

首页采用独立于已安装音源的综合推荐：普通模式并发获取懒人听书与听友平台的推荐，清理书名中的营销词，青少年模式单独生成儿童综合书单（普通/青少年各自缓存互不污染）；推荐与洛雪等播放源解耦，只装洛雪内容入口时首页照样有内容。点击推荐按书名进入跨源搜索，让订阅源和洛雪渠道都能找到可播放版本。同时支持离线整本下载与独立下载音质/容量上限、儿童友好 UI、青少年模式、网络自适应音质、后台播放、系统媒体卡片、耳机线控、分页目录、跨页连播和离线目录缓存。

**三端功能更新**

- **封面缓存 7 天**。首页、搜索、书架、详情和播放器复用本地封面，手机和 TV 的播放通知也使用同一份缓存。从下载成功起计算，查看不会续期，过期后下次加载时更新。手机和 TV 各保留最多 64 MiB，超出上限时优先清理旧图。Songloft 网页使用浏览器本地存储，图源限制跨域读取时直接显示原图。
- **统一订阅管理**：手机「管理订阅」改为可滚动的独立条目行，每条带「订阅 / 洛雪」类型标签、标题、地址/渠道和更新时间，整行点击刷新或删除；TV「我的」页改为可聚焦卡片行，遥控器按 OK 打开刷新/删除；Songloft 插件订阅列表也改为带类型标签、源数量、更新时间和操作按钮的卡片。
- **青少年模式搜索放开**：手机与 TV 青少年模式的首页仍只显示儿童书单，但搜索池包含全部可搜索源，结果不再按青少年白名单裁剪，避免搜不到内容。
- **TV 推荐与封面同步**：TV 首页使用与手机同源的综合推荐，内置兜底快照也带真实封面；推荐缓存升级，弱网或平台超时会重试。
- **手机离线听书**：在详情页点「下载离线」下载整本（每集上限 30 MB，建议使用 Wi-Fi）。通过「我的 → 离线缓存」查看已下载集数、选集播放或清理空间。离线下载音质在「我的 → 离线下载音质」单独设置，默认容量上限 10 GB，优先使用存储卡；即使移除了原音源，也可以从这里打开已下载的章节。TV 版暂未提供下载管理入口。

### 截图

| 手机首页 · 综合推荐 | 手机管理订阅 · 独立条目行 |
| --- | --- |
| <img src="docs/screenshots/home.png" width="300" alt="手机首页，分类推荐与真实封面"> | <img src="docs/screenshots/subscriptions.png" width="300" alt="手机管理订阅，每条订阅独立显示"> |
| **TV 首页 · 综合推荐** | **TV 我的 · 订阅卡片与操作** |
| <img src="docs/screenshots/tv-home.png" width="520" alt="TV 首页，综合推荐与真实封面"> | <img src="docs/screenshots/tv-subscriptions.png" width="520" alt="TV 订阅卡片，遥控器可聚焦并按 OK 操作"> |
| **手机播放页 · 示例章节** | **分页目录 · 示例第 2 页** |
| <img src="docs/screenshots/player.png" width="300" alt="手机播放页"> | <img src="docs/screenshots/directory-page-2.png" width="300" alt="每页 50 集，第 2 页从第 51 集开始"> |

---

## 目录

- [落雪音源支持（重点）](#落雪音源支持重点）
- [内容源订阅](#内容源订阅)
- [本地搜索规则](#本地搜索规则searchrules)
- [本地目录分页规则](#本地目录分页规则detailchapterspagedrules)
- [统一本地规则引擎](#统一本地规则引擎)
- [功能](#功能)
- [技术栈](#技术栈)
- [目录结构](#目录结构)
- [下载与 GitHub 自动编译](#下载与-github-自动编译)
- [编译](#编译)
- [测试](#测试)
- [分页是怎么做的](#分页是怎么做的)
- [Songloft 插件版](#songloft-插件版)
- [已知限制](#已知限制)
- [免责声明](#免责声明)

---

## 落雪音源支持（重点）

拾音内置 **QuickJS 沙箱**，可以在 App 本地直接运行落雪（LX Music）格式的 `.js` 音源脚本。
**不需要 Root、不需要 WebView、不需要联网中转** —— 脚本在你自己的手机上跑，网络请求也由 App 本地发出。

### 能做什么

| 能力 | 说明 |
| --- | --- |
| **导入** | 「我的 → 内容源 → 添加订阅」直接粘贴 `.js` 链接（自动识别格式），或用「洛雪脚本设置」从链接 / 本机 `.js` 文件导入 |
| **播放渠道** | 脚本声明哪些平台就自动出现哪些渠道：酷我 / QQ音乐 / 网易云 / 酷狗 / 咪咕 / 喜马拉雅 |
| **多源竞速** | 同一渠道下所有启用脚本并发解析，谁先返回有效 `http(s)` 地址就用谁，其余立即取消 |
| **音质自适应** | Wi-Fi 默认自动最高（按脚本声明优先无损 / 最高档），蜂窝独立选择优先 128 / 320；每档都会拉取音频首字节验证，不支持就自动降到下一档 |
| **播放失败自动换源** | 洛雪 / 订阅源播放失败（防盗链、格式不支持、拿不到地址）时，自动到其它可用源找同名书、对齐章节并验证可播首字节，成功后无缝切过去；所有候选源**并发**尝试、谁先可播用谁，取播放地址 6 秒单次超时、不干等挂掉的源；可在「我的 → 播放失败自动换源」关闭 |
| **精准搜索** | 只按书名匹配（标题必须含关键词），过滤「原声 / 主题曲 / 插曲 / 伴奏」等噪音，多集有声书优先 |
| **自检链路** | 一键实测「搜索 → 目录 → 取链 → 拉音频首字节」，确认脚本在本机真的能用 |
| **定时检测** | 「洛雪渠道定时检测」只测渠道（订阅源不参与）：测不通的渠道自动隐藏，测通自动放回 |

### 导入方式

```text
方式一（推荐）：我的 → 内容源 → 添加订阅 → 粘贴 https://example.com/my-source.js
方式二：        我的 → 内容源 → 洛雪脚本设置 → 从链接导入 .js 音源
方式三：        我的 → 内容源 → 洛雪脚本设置 → 从本机选择 .js 文件
```

「添加订阅」地址既可以是 **拾音订阅 JSON**，也可以是 **落雪 `.js` 音源脚本**，App 自动识别格式，
两者在「管理订阅」里统一列出，都能刷新 / 删除。
「洛雪脚本设置」弹窗标题为「洛雪音源兼容（仅 App 本地）」，内含导入入口、精准搜索开关与已导入脚本列表。

### 脚本怎么跑起来的

- **引擎**：内置 QuickJS 原生库（`libs/quickjs-classes.jar` + `libs/quickjs-jni/`），在独立线程运行脚本，不依赖系统 WebView；
  定时器、Promise/async 微任务与网络回调都在同一事件队列线程执行。
- **能力**：导入时读取脚本实际声明的平台（如 `kw` / `tx` / `wy` / `kg` / `xm` 等），
  采用「专辑搜索 → 专辑曲目目录」模式：搜索结果是一张张专辑/有声书，进入后按专辑 ID
  拉取曲目列表（带该平台的 `musicInfo`），与拾音「书 → 多集」结构一致；
  播放地址交给脚本的 `musicUrl` 处理。
- **宿主 API**：提供最小兼容面 —— `lx.on` / `lx.send` / `lx.request` / `lx.currentScriptInfo`，
  以及 `lx.EVENT_NAMES`（`request` / `inited` / `updateAlert`）。
  `lx.utils` 提供 `buffer`（`from` / `bufToString`）、`crypto`（`md5` / `aesEncrypt` / `rsaEncrypt` / `randomBytes`）
  与 `zlib`（`inflate` / `deflate`）。网络请求全部由 App 本地发出。
- **脚本信息**：从脚本头部 `@name` / `@version` / `@author` / `@description` 注释读取标题信息。

### 播放流程

```text
搜索（App 本地直连平台公开接口）
  → 得到专辑 / 有声书
    → 按专辑 ID 拉曲目列表（musicInfo）
      → 选中一集
        → 并发竞速：所有启用且声明支持该平台的脚本同时调 musicUrl
          → 拿到 http(s) 地址
            → Wi-Fi 自动最高 / 蜂窝按偏好逐档尝试，每档拉首字节验证
              → 可播放的音质 → 交给播放器
```

### 管理与状态

- **渠道与多源竞速**：搜索页渠道标签用简短播放渠道名（酷我 / QQ音乐 / 网易云 / 酷狗 / 咪咕 / 喜马拉雅），
  不带脚本名后缀，同一平台只保留一个渠道入口。
- **内容源列表统一展示**：订阅源（源1 / 源2 / 源3）排在最前，洛雪渠道紧跟其后并标「渠道」标签，
  同一列表里逐个点开即可「立即测试这个源 / 手动屏蔽 / 恢复」。
- **停用状态可见**：脚本停用后对应渠道不会出现在搜索页；「洛雪脚本设置」会明确标出
  「N 个已停用（渠道不显示）」，重新导入同一脚本默认恢复启用。
- **刷新**：脚本从链接导入时会记住来源地址，刷新即重新下载脚本并替换旧版本（同来源只保留一份）。
- **自检链路**：「洛雪脚本设置 → 点脚本 → 自检链路（搜索→目录→取链→拉流）」，
  实测通过才说明这个脚本在你这台设备上真的能用。

> 脚本声明支持某平台，不等于能解析该平台的付费或有声书章节；
> 导入后请用「自检链路」确认实际可用。仅处理脚本本身已公开提供、且使用者有权播放的资源。

---

## 内容源订阅

不安装播放源也能浏览首页推荐。要跨源搜索和播放，需要自己准备一个订阅 JSON
（或直接用上面的落雪 `.js` 音源）。

- **我的 → 内容源 → 添加订阅**，填入订阅地址（`http://` 或 `https://`）。
  地址既可以是拾音订阅 JSON，也可以是洛雪 `.js` 音源脚本，添加时自动识别格式；
  也可以直接选本机 `.js` 文件导入。
- 下载成功后缓存在本地，之后断网也能用；**管理订阅** 里可以刷新或删除，
  订阅 JSON 与洛雪脚本在同一个清单里统一列出。手机弹窗每条订阅独立成行并显示类型标签、标题、地址/渠道与更新时间；TV 端在「我的」页用可聚焦卡片行展示，按 OK 打开刷新/删除；插件端也使用卡片行并直接提供刷新/删除按钮。
- **内容源列表统一展示**：订阅源（源1 / 源2 / 源3）排在最前，洛雪渠道紧跟其后，
  同一列表里逐个点开即可「立即测试这个源 / 手动屏蔽 / 恢复」。
- 订阅清单与首页推荐分别缓存。添加、删除、刷新或屏蔽播放源都不会重置首页推荐。
- 首页有缓存时每 24 小时后台更新一次。更新失败保留旧书单，首次加载失败可在重新进入首页时重试。
- 目录自适应：配了 `chapters.paged` 但上游接口忽略分页参数、一次返回整本目录时，自动按每页 50 集在本地切片，页码、总集数与跨页连续性保持一致。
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
    "id":     { "selector": "a.title", "attr": "href", "regex": "/(\\d+)\\.html" },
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

### 本地目录分页规则（`detail.chapters.paged.rules`）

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

**界面重构（Apple HIG，儿童优先）**

- 采用浅色暖白主题与语义化色令牌（`src/com/shiyin/app/util/Ui.java`），增大标题、正文与触控目标；列表、胶囊、书卡统一圆角与留白
- 首页大标题 / 搜索入口随内容滚动，滚动后收成紧凑导航条；顶部不常驻占位条，屏幕空间留给推荐内容
- 书卡封面与推荐卡采用更宽的展示尺寸，减少儿童长书名被截断
- 对比度按 WCAG AA 校准；
  正文 14–16sp、标题 20–32sp，可点区域不小于 44×44dp
- 首页用 iOS 的 large title / inline title 结构：大标题和搜索胶囊随页面滚动，
  滚下去后收成 52dp 的紧凑导航条（标题 + 搜索按钮）
- 底部三个入口图标（首页 / 书架 / 我的）与首页书单、搜索入口全部使用矢量 drawable，不依赖系统 emoji 字体，老机型或精简 ROM 上也不会缺字变成方块；详情、搜索、播放器、设置页统一走同一套令牌
- 青少年模式提示、儿童主题卡片与首页分类书单使用清楚的图标和文案，避免只靠颜色区分操作

**首页推荐规则（综合内容、与音源解耦）**

- 手机和 TV 导航均为「首页 / 书架 / 我的」，不再保留旧的分类标签。首页按分类竖排展示，清理营销后缀、合并重名书，每类最多展示 6 行；手机首屏用「今日精选」大卡突出第一本。
- 普通模式通过聚合接口并发获取懒人听书与听友的书目和封面。无订阅、只装洛雪或有多个播放源时，推荐规则相同。
- 青少年模式首页仅请求儿童分类白名单，检查原始标题与清理后的标题；普通、青少年书单分别缓存。
- 青少年模式**不限制搜索**：搜索池包含全部可搜索源，结果不再按青少年白名单过滤，避免搜不到内容；这条规则同时适用于手机和 TV。
- 先显示本地缓存或内置快照，再用成功返回的平台数据更新。内置快照与平台同源并带真实封面，手机与 TV 一致；推荐缓存升级到 v6，平台请求超时会重试，封面拉取失败时以书名生成占位封面。
- 点击推荐或用遥控器按确认键，按书名搜索可用播放源。书架「继续收听」仍直接打开原书。
- Songloft 插件提供普通模式的动态推荐，点击书名搜索全部已配置的播放源；插件「首页 → 订阅源」的订阅列表同样改为带类型标签、源数量、更新状态和刷新/删除按钮的卡片。

**落雪音源（App 本地）**

- 内置 QuickJS 沙箱直接运行洛雪 `.js` 音源脚本，不依赖 WebView、不需要联网中转
- 导入即出渠道：酷我 / QQ音乐 / 网易云 / 酷狗 / 咪咕 / 喜马拉雅
- 同一渠道多脚本并发竞速，谁先返回有效地址就用谁
- 音质按网络自适应：Wi-Fi 默认「自动最高」，按音源声明优先试无损 / 最高档，拉流失败自动逐档降到可播音质；蜂窝网络可单独选优先 128 或 320 kbps，选定档不支持时同样自动回退。设置入口：「我的 → Wi-Fi 音质 / 蜂窝网络音质」。
- 只按书名匹配的精准搜索，过滤原声 / 主题曲 / 插曲等噪音
- 一键「自检链路」实测搜索→目录→取链→拉流

**浏览与搜索**

- 搜索历史，旧请求自动作废，不会出现「搜 A 显示 B」
- 搜索结果**只按书名匹配**：标题不含关键词的结果直接过滤掉，减少噪音
- 搜索结果按来源分区展示：每个源有独立标题与命中数量，可点「只看」立即按该源重搜；「全部源」恢复跨源搜索
- 书籍详情：封面、作者/演播、简介展开、加入书架
- 书架页「继续收听」点卡片直接进该书详情页（带「继续第 N 集」），不再绕去搜索；首页推荐仍走跨源搜索

**洛雪渠道定时检测**

- 「我的 → 内容源 → 洛雪渠道定时检测」按闹钟周期自动实测每个洛雪渠道：
  搜索 → 目录 → 取播放地址 → 拉音频首字节
- **只检测洛雪渠道**：订阅源（源1 / 源2 / 源3）不参与自动检测
- 测不通的渠道自动隐藏（搜索不再出现），后续测通会自动放出来
- 订阅源绝不自动屏蔽：想单独看某个订阅源好不好用，在内容源列表里点「立即测试这个源」
- 可切换周期（1 / 6 / 24 小时）、手动立即检测，也可对单个源手动屏蔽或恢复
- 所有渠道都测不通时判定为本机网络问题，本轮不做任何屏蔽

**分页目录 · 示例第 2 页**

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
| 第三方依赖 | `jsoup`（解析播客 RSS）、`quickjs-classes` + `quickjs-jni`（落雪脚本沙箱） |
| 包名 | `com.shiyin.app` |

不用 AndroidX 是刻意的：整个工程 55 个源文件、约 1.9 万行，加上两个 jar 就能编，
省掉 Gradle、AGP、依赖下载和一堆版本冲突。

## 目录结构

```
native/
├── AndroidManifest.xml
├── build.sh                     # 主包构建脚本
├── libs/jsoup.jar               # RSS 解析
├── libs/quickjs-classes.jar     # 落雪脚本引擎（Java 侧）
├── libs/quickjs-jni/            # 落雪脚本引擎（原生库）
├── res/                         # 图标、主题、字符串
├── docs/screenshots/            # 说明文档用截图
├── src/com/shiyin/app/
│   ├── App.java                 # 全局初始化（Cookie、Prefs、订阅源注册）
│   ├── MainActivity.java        # 首页 / 书架 / 我的
│   ├── model/                   # Book、Chapter、Cat
│   ├── net/                     # Http（带退避重试）、Api、AppUpdate
│   ├── lx/                      # 落雪（洛雪）音源兼容层
│   │   ├── LxPluginManager.java # 脚本导入、注册、竞速、音质自适应
│   │   ├── LxRuntime.java       # QuickJS 沙箱 + lx 兼容宿主
│   │   ├── LxPlatformSearch.java# 各平台公开搜索 + 精准匹配
│   │   └── LxPlatformSource.java# 渠道 Source（一个平台一个入口）
│   ├── source/                  # 源抽象 + 订阅引擎 + 分页仓库
│   │   ├── Source.java          # 源抽象 + ChapterPage 契约
│   │   ├── JsonSource.java      # 订阅源引擎（模板 + JSON 路径）
│   │   ├── LocalRules.java      # 本地规则引擎（搜索/目录/播放共用）
│   │   ├── Subscriptions.java   # 订阅下载、缓存、注册
│   │   ├── ChapterRepository.java # 分页缓存与并发合并
│   │   ├── SearchMatch.java     # 书名匹配与跨源优先级排序
│   │   ├── SourceHealth.java    # 洛雪渠道定时检测（只测渠道，测不通自动屏蔽）
│   │   ├── SourceHealthReceiver.java # 定时检测广播接收
│   │   └── Sources.java         # 源注册表（默认不含内置源）
│   ├── play/                    # Player、PlayerService、BootReceiver、SourceSwitch（自动换源）
│   ├── store/Prefs.java         # 书架、进度、设置、分页缓存
│   ├── ui/                      # 详情、播放、搜索、后台设置、适配器
│   └── util/                    # 图片加载、后台线程、UI 工具
├── tests/                       # 独立 instrumentation 测试 APK
└── tv/                          # 电视 / 车机版（包名 com.shiyin.tv，与手机版可并存）
    ├── build.sh                 # TV 构建脚本
    ├── src/com/shiyin/tv/       # TV 主界面、搜索、详情、播放
    └── tests/                   # TV 回归测试 APK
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

回归套件（各自独立入口）：

| 套件 | 覆盖 |
| --- | --- |
| `PlaybackTest` | 目录载入与缓存、播放与媒体会话、跨页连播、进度落盘、更新检查 |
| `KidModeTest` | 青少年模式白名单与目录过滤辅助逻辑（UI 搜索已放开，不再调用该过滤） |
| `LxRaceTest` | 落雪渠道短名、按平台去重、多源竞速取最快的有效地址 |
| `QualityAdaptiveTest` | 音质自适应：320k 拉流失败回退 128k、脚本报错回退其它音质、只剩 flac 时回退 flac |
| `QualityPolicyTest` | Wi-Fi 自动最高 / 固定码率、蜂窝独立偏好、音源质量声明顺序与兜底 |
| `LxOnlyHomeTest` | 单洛雪内容入口首页独立综合推荐（洛雪不造榜）、多源汇聚与标题净化、推荐点进跨源搜索、青少年独立书单，以及手机/ TV 青少年模式搜索池不再裁剪源与结果 |
| `ChapterSlicingTest` | 上游忽略分页参数返回整本目录时，本地切片后页数、总数与跨页连续性 |
| `HealthSubTest` | 落雪 JS 订阅识别与统一管理、自动屏蔽/恢复、定时检测开关与调度 |
| `SearchGroupedTest` | 搜索结果按源分区展示、源名与本数、只看该源回调 |
| `SourceSwitchTest` | 播放失败自动换源：候选排序去重、书名匹配、章节对齐、首字节探测、跳过坏源 |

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
- 配了 `paged` 但上游无视分页参数、一次返回整本目录的源：App 检测到条目数超过单页上限后
  自动在本地按页切片，页码、总集数与跨页连续性保持一致（不再报「目录分页响应异常」）。
- 缓存写在独立的 `shiyin_chapter_pages`（7 天、每书 24 页、全局 96 页），
  不覆盖旧的整本目录缓存；旧缓存在网络失败时兜底。

## Songloft 插件版

同一套内容源逻辑也做成了 [Songloft](https://songloft.com) 的 JS 插件，跑在电视盒子/群晖上，
配合小爱音箱语音点歌听书，并提供一个网页播放器（1:1 复刻 App 的 TV 界面）。插件端提供普通模式动态推荐（独立于订阅源，带真实封面）；「首页 → 订阅源」用卡片行统一管理拾音订阅 JSON 与洛雪 `.js` 订阅，带类型标签、源数量、相对更新时间和刷新/删除按钮。

目录：[`songloft-plugin/`](songloft-plugin/) —— 安装与配置见
[`songloft-plugin/README.md`](songloft-plugin/README.md)。

- 依赖宿主 Songloft `>= 2.6.0` 与 MIoT 插件（小爱音箱设备托管）
- 后端端点：搜索 / 详情 / 订阅 / 导入 / 播放器控制（选集、进度、自动连播、移除）
- 前端页面由插件根路由 `/api/v1/jsplugin/<entry>/` 直出，无需单独部署

## 已知限制

- 应用不内置内容源：不添加订阅也能浏览首页综合推荐，但搜索与播放需要自己添加订阅（或导入落雪 `.js` 音源）；没有任何可用的内容源时，搜索页为空并提示先添加订阅。
- 落雪脚本只提供 `musicUrl` 能力，搜索由 App 本地直连各平台公开接口补齐；
  脚本声明支持某平台不等于能解析该平台的付费或有声书章节。
- 订阅与音源脚本由使用者自行提供，其可用性、合法性和内容质量由作者与使用者负责。
- 部分内容源有付费/试听限制，本客户端不做任何绕过，按接口返回原样处理。
- 厂商「自启动」开关无法可靠读取，设置页只做引导，不保证后台常驻。
- 被系统「强行停止」后不会自动恢复播放。

## 免责声明

本项目仅用于 Android 客户端开发与逆向工程的学习研究，不托管、不分发任何音视频内容，
也不附带任何内容源。所有内容均来自使用者自行添加的第三方订阅或落雪音源脚本。
请勿用于商业用途；由此产生的版权或服务条款问题由使用者自行承担。
若要长期使用，建议接入自己有授权的合法内容源。

仓库未附带开源许可证，默认保留所有权利。
