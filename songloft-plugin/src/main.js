/**
 * 听书音源 - Songloft JS Plugin (声明式订阅引擎版)
 *
 * 移植自 luopos/shiyin 的 JsonSource 引擎：订阅 shiyin-sources v1 JSON，
 * 播放源由订阅内容驱动，首页推荐由独立的平台接口提供。
 *
 * 订阅管理：add / remove / list / refresh，缓存在 songloft.storage，24h 自动刷新。
 * 订阅来源：用户在「订阅源」中自行添加（DEFAULT_SUB_URL 留空表示不预置默认订阅）。断网用缓存兜底。
 *
 * 播放：入库 URL 指向本插件 /stream（publicPaths 免 JWT），
 * 每次播放实时按订阅 play 模板取新链并 302 跳转，规避上游 m4a 直链 24h 过期。
 * sid 格式 <source>|<bookId>|<chapter> 保持不变，兼容已入库歌曲。
 */

// 预置订阅地址留空：不内置任何第三方订阅，安装后由使用者自行添加
const DEFAULT_SUB_URL = ''
const STORAGE_SUBS = 'shiyin.subs.v1'          // JSON: [{url, body, savedAt}]
const STORAGE_BASE = 'shiyin.public_base'       // 手动覆盖的对外基地址
const SUB_TTL_MS = 24 * 60 * 60 * 1000
const UA = 'Mozilla/5.0 (Linux; Android 7.1.2) AppleWebKit/537.36 Chrome/120.0 Mobile Safari/537.36'

// ============ 通用工具 ============

function json(statusCode, obj) {
  return {
    statusCode: statusCode,
    headers: { 'Content-Type': 'application/json; charset=utf-8' },
    body: JSON.stringify(obj),
  }
}

function html(statusCode, s) {
  return { statusCode: statusCode, headers: { 'Content-Type': 'text/html; charset=utf-8' }, body: s }
}

function parseQuery(qs) {
  const out = {}
  if (!qs) return out
  String(qs).split('&').forEach(function (kv) {
    if (!kv) return
    const i = kv.indexOf('=')
    const k = i < 0 ? kv : kv.slice(0, i)
    const v = i < 0 ? '' : kv.slice(i + 1)
    try {
      out[decodeURIComponent(k)] = decodeURIComponent(v.replace(/\+/g, ' '))
    } catch (e) {
      out[k] = v
    }
  })
  return out
}

async function getText(url, timeoutMs, headers) {
  const h = Object.assign({ 'User-Agent': UA, 'Accept': '*/*' }, headers || {})
  h['X-Fetch-Timeout-Ms'] = String(timeoutMs || 12000)
  const resp = await fetch(url, { method: 'GET', headers: h })
  if (!resp.ok) throw new Error('HTTP ' + resp.status + ' @ ' + url)
  return await resp.text()
}

async function getJSON(url, timeoutMs, headers) {
  const text = await getText(url, timeoutMs, headers)
  try {
    return JSON.parse(text)
  } catch (e) {
    throw new Error('非 JSON 响应: ' + text.slice(0, 120))
  }
}

// ============ 声明式引擎（移植 JsonSource） ============

// 模板变量展开：{kw} {page} {page0} {page1} {id} {cat} {chapterId}
// 所有变量都做 URL 编码（章节 id 里的 # 不编码会被当 fragment 截断）
function expand(template, vars) {
  if (template == null) return ''
  let out = String(template)
  for (const k of Object.keys(vars)) {
    out = out.split('{' + k + '}').join(vars[k] == null ? '' : String(vars[k]))
  }
  return out
}

function encode(s) {
  try { return encodeURIComponent(s == null ? '' : String(s)) } catch (e) { return String(s == null ? '' : s) }
}

function makeVars(o) {
  o = o || {}
  const pn = Number(o.page == null ? 1 : o.page) || 1
  return {
    kw: encode(o.kw || ''),
    page: encode(o.page == null ? 1 : o.page),
    page0: encode(o.page0 == null ? (Number(o.page || 1) - 1) : o.page0),
    page1: encode(o.page1 == null ? (Number(o.page || 1) + 1) : o.page1),
    // pagePrefix 含 '/', 不能 URL 编码: 第 1 页为 ''，第 n 页为 'n/'
    pagePrefix: pn > 1 ? (pn + '/') : '',
    id: encode(o.id || ''),
    cat: encode(o.cat || ''),
    chapterId: encode(o.chapterId || ''),
  }
}

// 点路径取值: data.list.0.name, 纯数字段为数组下标, 取不到返回 undefined
function pick(root, path) {
  if (root == null || !path) return root
  let cur = root
  const segs = String(path).split('.')
  for (let i = 0; i < segs.length; i++) {
    const seg = segs[i]
    if (cur == null) return undefined
    if (Array.isArray(cur)) {
      const idx = Number(seg)
      if (!Number.isInteger(idx) || idx < 0 || idx >= cur.length) return undefined
      cur = cur[idx]
    } else if (typeof cur === 'object') {
      cur = cur[seg]
    } else {
      return undefined
    }
  }
  return cur
}

function str(root, path) {
  const v = pick(root, path)
  if (v == null) return ''
  return String(v)
}

function arr(root, path) {
  const v = pick(root, path)
  return Array.isArray(v) ? v : []
}

function intVal(root, path, fallback) {
  const s = str(root, path)
  if (!s) return fallback
  const n = Number(s)
  return Number.isFinite(n) ? n : fallback
}

// 用 fields 映射把一条 item 转成 Book/Chapter
function mapFields(item, fields) {
  const out = {}
  if (!item || typeof item !== 'object') return out
  const f = fields || {}
  const keys = ['id', 'title', 'author', 'narrator', 'cover', 'desc', 'status', 'songNum',
    'name', 'icon', 'children', 'duration', 'paid', 'label']
  for (let i = 0; i < keys.length; i++) {
    const k = keys[i]
    const p = f[k] !== undefined ? f[k] : k
    out[k] = str(item, p)
  }
  return out
}

// fetch JSON with headers + timeout
async function fetchJSON(url, headers, timeoutMs) {
  const h = Object.assign({
    'User-Agent': UA,
    'Accept': 'application/json, */*',
  }, headers || {})
  h['X-Fetch-Timeout-Ms'] = String(timeoutMs || 12000)
  const resp = await fetch(url, { method: 'GET', headers: h })
  if (!resp.ok) throw new Error('HTTP ' + resp.status + ' @ ' + String(url).slice(0, 120))
  const text = await resp.text()
  try { return JSON.parse(text) } catch (e) { throw new Error('非 JSON: ' + String(text).slice(0, 100)) }
}

// ---------- JsonSource 引擎(移植自 JsonSource.java) ----------
// spec = 单个源配置对象, globalHeaders = 订阅级 headers

function sourceId(spec) { return str(spec, 'id') }
function sourceName(spec) { return str(spec, 'name') || str(spec, 'id') }

function sourceHeaders(spec) {
  const h = {}
  const hs = spec && spec.headers
  if (hs && typeof hs === 'object') {
    Object.keys(hs).forEach(function (k) { h[k] = String(hs[k]) })
  }
  return h
}

function expandUrl(block, vars) {
  return expand(String((block && block.url) || ''), vars)
}

// ---------- 本地搜索规则（与 Android 版 SearchRules.java 对齐） ----------
// 订阅的 search.rules 下发规则，由插件在宿主本地直连执行，按顺序降级。

const HTML_VOID = { area: 1, base: 1, br: 1, col: 1, embed: 1, hr: 1, img: 1, input: 1, link: 1, meta: 1, param: 1, source: 1, track: 1, wbr: 1 }

function decodeEntities(s) {
  return String(s == null ? '' : s)
    .replace(/&nbsp;/g, ' ').replace(/&amp;/g, '&').replace(/&lt;/g, '<')
    .replace(/&gt;/g, '>').replace(/&#39;|&apos;/g, "'").replace(/&quot;/g, '"')
    .replace(/&#(\d+);/g, function (_, n) { return String.fromCharCode(Number(n)) })
}

// 解析 HTML 为节点树。节点: { tag, attrs, children, parent }
function parseHtml(html) {
  const root = { tag: '#root', attrs: {}, children: [] }
  const stack = [root]
  const text = String(html || '')
    .replace(/<!--[\s\S]*?-->/g, '')
    .replace(/<script[\s\S]*?<\/script>/gi, '')
    .replace(/<style[\s\S]*?<\/style>/gi, '')
  const re = /<\s*(\/?)\s*([a-zA-Z][a-zA-Z0-9:-]*)((?:[^>"']|"[^"]*"|'[^']*')*?)\s*(\/?)\s*>/g
  let m, lastIndex = 0
  while ((m = re.exec(text)) !== null) {
    // 文本节点（纯文本也挂到 children 上，以 {tag:null,text} 表示）
    const t = text.slice(lastIndex, m.index)
    if (t) stack[stack.length - 1].children.push({ tag: null, text: t, children: [], parent: stack[stack.length - 1] })
    lastIndex = re.lastIndex
    const closing = m[1] === '/'
    const tag = m[2].toLowerCase()
    const selfClose = m[4] === '/' || HTML_VOID[tag] === 1
    if (closing) {
      for (let i = stack.length - 1; i > 0; i--) {
        if (stack[i].tag === tag) { stack.length = i; break }
      }
      continue
    }
    const attrs = {}
    const attrStr = m[3] || ''
    const are = /([a-zA-Z_:][-a-zA-Z0-9_:.]*)\s*(?:=\s*(?:"([^"]*)"|'([^']*)'|([^\s"'>]+)))?/g
    let am
    while ((am = are.exec(attrStr)) !== null) {
      attrs[am[1].toLowerCase()] = am[2] != null ? decodeEntities(am[2]) : am[3] != null ? decodeEntities(am[3]) : (am[4] != null ? decodeEntities(am[4]) : '')
    }
    const el = { tag: tag, attrs: attrs, children: [], parent: stack[stack.length - 1] }
    stack[stack.length - 1].children.push(el)
    if (!selfClose) stack.push(el)
  }
  const rest = text.slice(lastIndex)
  if (rest) stack[stack.length - 1].children.push({ tag: null, text: rest, children: [], parent: stack[stack.length - 1] })
  return root
}

// 单个简单选择器匹配: tag / .class / #id / [attr=val] / tag.class
function matchSimple(el, s) {
  if (!el || !el.tag || el.tag === '#root') return false
  const parts = String(s).match(/([.#][^.#\[]+|\[[^\]]+\]|^[a-zA-Z][a-zA-Z0-9-]*|\*)/g) || []
  for (let i = 0; i < parts.length; i++) {
    const p = parts[i]
    if (p === '*') continue
    if (p[0] === '.') {
      const cls = (el.attrs['class'] || '').split(/\s+/)
      if (cls.indexOf(p.slice(1)) < 0) return false
    } else if (p[0] === '#') {
      if ((el.attrs['id'] || '') !== p.slice(1)) return false
    } else if (p[0] === '[') {
      const body = p.slice(1, -1)
      const eq = body.indexOf('=')
      if (eq < 0) { if (!(body in el.attrs)) return false }
      else {
        const k = body.slice(0, eq).trim()
        const v = body.slice(eq + 1).trim().replace(/^['"]|['"]$/g, '')
        if (el.attrs[k] !== v) return false
      }
    } else {
      if (el.tag !== p.toLowerCase()) return false
    }
  }
  return true
}

// 后代选择器（空格分隔）+ 子代 '>' 的简化实现：自右向左逐级找祖先
function matchSelector(el, selector) {
  const tokens = String(selector).trim().split(/\s+/)
  if (!tokens.length || !selector) return false
  let idx = tokens.length - 1
  if (!matchSimple(el, tokens[idx])) return false
  let cur = el.parent
  idx--
  while (idx >= 0) {
    let found = null
    while (cur) {
      if (matchSimple(cur, tokens[idx])) { found = cur; break }
      cur = cur.parent
    }
    if (!found) return false
    cur = found.parent
    idx--
  }
  return true
}

function collectElements(node, out) {
  out = out || []
  for (let i = 0; i < (node.children || []).length; i++) {
    const c = node.children[i]
    if (!c.tag) continue
    out.push(c)
    collectElements(c, out)
  }
  return out
}

function queryAll(root, selector) {
  const all = collectElements(root)
  return all.filter(function (el) { return matchSelector(el, selector) })
}

function queryFirst(node, selector) {
  // 相对某个条目内部查找；selector 为 '@' 或空时取自身
  if (!selector || selector === '@') return node
  const r = queryAll(node, selector)
  return r.length ? r[0] : null
}

function innerText(node) {
  if (!node) return ''
  if (node.tag === null) return decodeEntities(node.text || '')
  let s = ''
  for (let i = 0; i < (node.children || []).length; i++) s += innerText(node.children[i])
  return s
}

function cleanText(s) {
  return String(s == null ? '' : s).replace(/<[^>]+>/g, ' ').replace(/\s+/g, ' ').trim()
}

function normalizeCover(u) {
  const s = String(u || '').trim()
  if (s.startsWith('//')) return 'https:' + s
  return s.replace(/^http:\/\/([^/]*bookpic[^/]*)\//, 'https://$1/')
}

async function runSearchRules(spec, rules, keyword, page, timeoutMs) {
  const baseHeaders = sourceHeaders(spec)
  const vars = makeVars({ kw: keyword, page: page || 1 })
  let lastErr = '没有可用规则'
  for (let i = 0; i < rules.length; i++) {
    const r = rules[i]
    if (!r || !r.url) continue
    try {
      const url = expand(String(r.url), vars)
      const headers = Object.assign({}, baseHeaders, r.headers || {})
      headers['Accept'] = headers['Accept'] || '*/*'
      const text = await getText(url, timeoutMs || 12000, headers)
      const type = String(r.type || 'json').toLowerCase()
      const out = []
      if (type === 'html') {
        const root = parseHtml(text)
        const sel = String(r.itemSelector || '')
        if (!sel) throw new Error('html 规则缺少 itemSelector')
        const items = queryAll(root, sel)
        const f = r.fields || {}
        for (let j = 0; j < items.length; j++) {
          const el = items[j]
          const pickField = function (key) {
            const fs = f[key]
            if (!fs || typeof fs !== 'object') return ''
            const target = queryFirst(el, fs.selector == null ? '' : String(fs.selector))
            if (!target) return ''
            let raw = fs.attr ? (target.attrs[fs.attr] != null ? target.attrs[fs.attr] : '') : innerText(target)
            if (fs.regex && raw) {
              try {
                const m = new RegExp(fs.regex).exec(raw)
                if (!m) return ''
                raw = m[1] !== undefined ? m[1] : m[0]
              } catch (e) { return '' }
            }
            return String(raw || '').trim()
          }
          const title = cleanText(pickField('title'))
          if (!title) continue
          out.push({
            id: pickField('id'), title: title,
            author: cleanText(pickField('author')), narrator: cleanText(pickField('narrator')),
            cover: normalizeCover(pickField('cover')), desc: cleanText(pickField('desc')),
            status: '', songNum: '', source: sourceId(spec),
          })
        }
      } else {
        let root
        try { root = JSON.parse(text) } catch (e) { throw new Error('非 JSON 响应') }
        if (root && root.error) throw new Error('上游返回 error: ' + String(root.error).slice(0, 80))
        const items = arr(root, r.items || 'items')
        const fields = r.fields || {}
        for (let j = 0; j < items.length; j++) {
          const m = mapFields(items[j], fields)
          if (m.title) {
            m.cover = normalizeCover(m.cover)
            m.source = sourceId(spec)
            out.push(m)
          }
        }
      }
      if (out.length) return out
      lastErr = '规则 ' + i + ' 无结果'
    } catch (e) {
      lastErr = String((e && e.message) || e)
    }
  }
  throw new Error('所有本地规则失败：' + lastErr)
}

// 搜索 -> 书列表：优先订阅下发的本地 rules，全部失败回退到 url
async function srcSearch(spec, keyword, page, timeoutMs) {
  const block = spec.search
  if (!block) return []
  if (Array.isArray(block.rules) && block.rules.length) {
    try {
      const local = await runSearchRules(spec, block.rules, keyword, page || 1, timeoutMs)
      if (local && local.length) return local
    } catch (e) {
      songloft.log.warn('[shiyin] local rules failed, fallback to url: ' + ((e && e.message) || e))
    }
  }
  if (!block.url) return []
  const vars = makeVars({ kw: keyword, page: page || 1 })
  const url = expandUrl(block, vars)
  const root = await fetchJSON(url, sourceHeaders(spec), timeoutMs)
  const items = arr(root, block.items || '')
  const fields = block.fields || {}
  const out = []
  for (let i = 0; i < items.length; i++) {
    const m = mapFields(items[i], fields)
    if (m.title) {
      m.source = sourceId(spec)
      out.push(m)
    }
  }
  return out
}

// 详情 -> {book, chapters, total, hasMore}  page 由调用方给
async function srcDetail(spec, bookId, page, timeoutMs) {
  const block = spec.detail
  if (!block || !block.url) throw new Error('该源未配置 detail')
  const pg = page == null ? 1 : page
  const vars = makeVars({ id: bookId, page: pg, page0: Number(pg) - 1, page1: Number(pg) + 1 })
  const url = expandUrl(block, vars)
  const root = await fetchJSON(url, sourceHeaders(spec), timeoutMs)

  const metaObj = pick(root, block.meta || '')
  const fields = block.fields || {}
  let book = {}
  if (metaObj && typeof metaObj === 'object') {
    book = mapFields(metaObj, fields)
  }

  // 章节: 优先 paged(服务端分页), 否则 items(整本)
  let chapters = []
  let total = -1
  let hasMore = false
  let networkPaged = false
  const chBlock = block.chapters || {}
  const paged = chBlock.paged
  if (paged && paged.url) {
    networkPaged = true
    const pv = makeVars({ id: bookId, page: pg, page0: Number(pg), page1: Number(pg) + 1 })
    const purl = expandUrl(paged, pv)
    const proot = await fetchJSON(purl, sourceHeaders(spec), timeoutMs)
    const citems = arr(proot, paged.items || '')
    const cf = paged.fields || chBlock.fields || {}
    for (let i = 0; i < citems.length; i++) {
      const m = mapFields(citems[i], cf)
      if (m.id || m.title) chapters.push(m)
    }
    total = intVal(proot, paged.total || '', -1)
    hasMore = paged.hasMore ? str(proot, paged.hasMore) === 'true' || str(proot, paged.hasMore) === '1' : (total < 0 ? citems.length >= 50 : chapters.length < total)
  } else {
    const citems = arr(root, chBlock.items || '')
    const cf = chBlock.fields || {}
    for (let i = 0; i < citems.length; i++) {
      const m = mapFields(citems[i], cf)
      if (m.id || m.title) chapters.push(m)
    }
    total = chapters.length
  }
  return { book: book, chapters: chapters, total: total, hasMore: hasMore, networkPaged: networkPaged }
}

// 播放 -> m4a 直链
async function srcAudio(spec, chapterId, bookId, timeoutMs) {
  const block = spec.play
  if (!block || !block.url) throw new Error('该源未配置 play')
  const vars = makeVars({ chapterId: chapterId, id: bookId })
  const url = expandUrl(block, vars)
  const root = await fetchJSON(url, sourceHeaders(spec), timeoutMs)
  const field = block.field || ''
  const value = field ? str(root, field) : (str(root, 'url') || str(root, 'data.url'))
  if (!value) throw new Error('play 未返回地址: ' + JSON.stringify(root).slice(0, 160))
  return value
}

// ---------- Subscriptions 订阅管理(移植自 Subscriptions.java) ----------
// 常量 DEFAULT_SUB_URL / STORAGE_BASE / SUB_TTL_MS 见文件顶部

const MAX_BYTES = 1024 * 1024

let SUBS = { urls: [], cache: {} }
let SOURCES = []   // 运行时解析出的源 [{spec, fromUrl}]

function saveSubs() {
  songloft.storage.set(STORAGE_SUBS, JSON.stringify(SUBS))
}

function loadSubs() {
  try {
    const raw = songloft.storage.get(STORAGE_SUBS)
    if (raw) {
      const d = JSON.parse(raw)
      if (d && Array.isArray(d.urls)) {
        SUBS = { urls: d.urls, cache: d.cache && typeof d.cache === 'object' ? d.cache : {} }
      }
    }
  } catch (e) {
    songloft.log.warn('[shiyin] load subs failed: ' + e.message)
  }
  // 首次：仅在配置了预置订阅时才预置；留空则不添加任何默认订阅
  if (!SUBS.urls.length && DEFAULT_SUB_URL) {
    SUBS.urls = [DEFAULT_SUB_URL]
    saveSubs()
  }
}

// 解析订阅 body -> 源数组 (不抛异常给单个坏源)
function parseSubscription(body) {
  const text = String(body || '').trim()
  if (!text) throw new Error('订阅内容为空')
  let doc
  try { doc = JSON.parse(text) } catch (e) { throw new Error('订阅不是合法 JSON') }
  let items
  if (Array.isArray(doc)) {
    items = doc
  } else {
    if (doc.format && doc.format !== 'shiyin-sources') throw new Error('不认识的订阅格式: ' + doc.format)
    items = doc.sources
    if (!items && doc.id && doc.name) items = [doc]
  }
  if (!Array.isArray(items) || !items.length) throw new Error('订阅里没有内容源')
  const out = []
  for (let i = 0; i < items.length; i++) {
    const spec = items[i]
    if (!spec || !sourceId(spec) || !spec.search && !spec.detail && !spec.play) continue
    out.push(spec)
  }
  if (!out.length) throw new Error('订阅里没有可用源')
  return out
}

// 下载一个订阅 URL 的 body(校验大小/JSON)
async function downloadSubscription(url) {
  const u = String(url || '').trim()
  if (!/^https?:\/\//i.test(u)) throw new Error('订阅地址必须 http(s)')
  const resp = await fetch(u, { method: 'GET', headers: { 'User-Agent': UA, 'X-Fetch-Timeout-Ms': '15000' } })
  if (!resp.ok) throw new Error('下载失败 HTTP ' + resp.status)
  const body = await resp.text()
  if (!body) throw new Error('订阅内容为空')
  if (body.length > MAX_BYTES) throw new Error('订阅内容过大')
  parseSubscription(body)   // 先校验再落缓存，坏订阅不覆盖旧缓存
  return body
}

// 用缓存重建 SOURCES(不联网)
function reloadSources() {
  const list = []
  for (let i = 0; i < SUBS.urls.length; i++) {
    const url = SUBS.urls[i]
    const c = SUBS.cache[url]
    if (!c || !c.body) continue
    let specs = []
    try { specs = parseSubscription(c.body) } catch (e) { continue }
    for (let j = 0; j < specs.length; j++) list.push({ spec: specs[j], fromUrl: url })
  }
  SOURCES = list
  songloft.log.info('[shiyin] reload sources=' + list.length + ' (' + list.map(function (s) { return sourceId(s.spec) }).join(',') + ')')
}

// 安装/刷新单个订阅
async function installSub(url) {
  const body = await downloadSubscription(url)
  const idx = SUBS.urls.indexOf(url)
  if (idx < 0) SUBS.urls.push(url)
  SUBS.cache[url] = { body: body, savedAt: Date.now() }
  saveSubs()
  reloadSources()
  return parseSubscription(body).length
}

// 刷新所有过期订阅(启动后台调用)，静默失败保留缓存
async function refreshStale() {
  let n = 0
  for (let i = 0; i < SUBS.urls.length; i++) {
    const url = SUBS.urls[i]
    const c = SUBS.cache[url]
    if (c && c.savedAt && Date.now() - c.savedAt < SUB_TTL_MS) continue
    try {
      const body = await downloadSubscription(url)
      SUBS.cache[url] = { body: body, savedAt: Date.now() }
      n++
    } catch (e) {
      songloft.log.warn('[shiyin] refresh stale failed ' + url + ': ' + e.message)
    }
  }
  if (n) { saveSubs(); reloadSources() }
  return n
}

function findSource(id) {
  for (let i = 0; i < SOURCES.length; i++) {
    if (sourceId(SOURCES[i].spec) === id) return SOURCES[i].spec
  }
  return null
}

// ============ 基地址解析(兼容旧逻辑) ============

function bareIp(s) {
  let v = String(s == null ? '' : s).trim()
  v = v.replace(/^https?:\/\//i, '').replace(/\/.*$/, '').replace(/:\d+$/, '')
  return v
}
function portOf(s) {
  const m = String(s == null ? '' : s).match(/:(\d+)(?:\/|$)/)
  return m ? m[1] : ''
}
async function resolvePublicBase() {
  const saved = await songloft.storage.get(STORAGE_BASE)
  if (saved) return String(saved).replace(/\/+$/, '')
  let host = ''
  try { host = String(await songloft.plugin.getHostUrl() || '') } catch (e) {}
  let addrs = []
  try { addrs = await songloft.plugin.getNetworkAddresses() } catch (e) {}
  const hostIp = bareIp(host)
  const hostLoop = !hostIp || /^(localhost|127\.0\.0\.1|0\.0\.0\.0|::1)$/i.test(hostIp)
  const port = portOf(host) || '58091'
  if (!hostLoop && /^\d+\.\d+\.\d+\.\d+$/.test(hostIp)) return 'http://' + hostIp + ':' + port
  const list = Array.isArray(addrs) ? addrs : []
  const ips = list.map(bareIp).filter(function (a) { return /^\d+\.\d+\.\d+\.\d+$/.test(a) })
  let ip = ''
  for (let i = 0; i < ips.length; i++) if (/^192\.168\./.test(ips[i])) { ip = ips[i]; break }
  if (!ip) for (let i = 0; i < ips.length; i++) if (/^10\./.test(ips[i]) || /^172\.(1[6-9]|2\d|3[01])\./.test(ips[i])) { ip = ips[i]; break }
  if (!ip && ips.length) ip = ips[0]
  return 'http://' + (ip || '127.0.0.1') + ':' + port
}

// ============ sid 解析(保持兼容) ============
// <source>|<bookId>|<chapter>   chapter 可能是纯集号(旧)或完整 chapterId(含#)
function parseSid(sid) {
  const parts = String(sid || '').split('|')
  if (parts.length < 3) return null
  const source = parts[0]
  const bookId = parts[1]
  const chapter = parts.slice(2).join('|')
  if (!source || !bookId || !chapter) return null
  return { source: source, bookId: bookId, chapter: chapter }
}

// 取播放直链: sid.chapter 原样作为 {chapterId}; 若纯数字且源需要 bookId#n 则兜底
async function resolveAudioUrl(p) {
  const spec = findSource(p.source)
  if (!spec) throw new Error('未知源: ' + p.source + '(订阅已移除?)')
  let cid = p.chapter
  // 纯数字集号: 先按原样试; 失败再拼 <bookId>#<n>(lrts 老数据格式)
  let lastErr = null
  try { return await srcAudio(spec, cid, p.bookId, 12000) } catch (e) { lastErr = e }
  if (/^\d+$/.test(cid)) {
    try { return await srcAudio(spec, p.bookId + '#' + cid, p.bookId, 12000) } catch (e2) { lastErr = e2 }
  }
  throw lastErr || new Error('取链失败')
}

// ============ 入库 ============

function shortName(t) {
  let s = String(t || '').replace(/（\d+回）|\(\d+回\)/g, '').trim()
  const parts = s.split(/[|｜]/).map(function (x) { return x.trim() }).filter(Boolean)
  // 只取第一段会把「奶龙上学记|快乐一年级」和「奶龙上学记|陪春二年级」压成同名，
  // ensurePlaylist 按名字复用同一歌单 → 两本书互相覆盖。保留前两段即可区分。
  s = parts.slice(0, 2).join(' ')
  if (s.length > 32) s = s.slice(0, 32)
  return s || '听书'
}

/** 歌单唯一键：标题可能重名（同系列不同分册），必须带 source + bookId。 */
function playlistKey(source, bookId) {
  return source + ':' + bookId
}

/** 只找/建歌单，返回 {id,name}。建歌单带唯一 tag，供幂等匹配。 */
async function resolvePlaylist(host, token, name, key) {
  const auth = { 'Authorization': 'Bearer ' + token, 'Content-Type': 'application/json' }
  const tag = '[shiyin ' + key + ']'
  let pid = 0
  try {
    const lr = await fetch(host + '/api/v1/playlists', { headers: auth, method: 'GET' })
    const ld = await lr.json()
    const lst = ld.playlists || ld.data || []
    if (key) {
      for (let i = 0; i < lst.length; i++) {
        const p = lst[i]
        if (p && p.type === 'radio' && String(p.description || '').indexOf(tag) >= 0) { pid = p.id; break }
      }
    }
    if (!pid) {
      for (let i = 0; i < lst.length; i++) {
        const p = lst[i]
        if (p && p.name === name && p.type === 'radio' &&
            !String(p.description || '').startsWith('[shiyin ')) { pid = p.id; break }
      }
    }
  } catch (e) {}
  if (!pid) {
    const cr = await fetch(host + '/api/v1/playlists', {
      method: 'POST', headers: auth,
      body: JSON.stringify({ name: name, type: 'radio',
        description: (key ? tag + ' ' : '') + '听书订阅引擎自动生成' }),
    })
    const text = await cr.text()
    if (!cr.ok) throw new Error('建歌单失败 HTTP ' + cr.status + ': ' + text.slice(0, 160))
    let cd = {}
    try { cd = JSON.parse(text) } catch (e) {}
    pid = cd.id
    if (!pid) throw new Error('建歌单未返回 id')
  }
  return { id: pid, name: name }
}

async function ensurePlaylist(host, token, name, songIds, key) {
  const pl = await resolvePlaylist(host, token, name, key)
  const auth = { 'Authorization': 'Bearer ' + token, 'Content-Type': 'application/json' }
  const ar = await fetch(host + '/api/v1/playlists/' + pl.id + '/songs', {
    method: 'POST', headers: auth, body: JSON.stringify({ song_ids: songIds }),
  })
  const text = await ar.text()
  if (!ar.ok) throw new Error('加歌失败 HTTP ' + ar.status + ': ' + text.slice(0, 160))
  let ad = {}
  try { ad = JSON.parse(text) } catch (e) {}
  return { id: pl.id, name: pl.name, added: ad.added || 0, skipped: ad.skipped || 0 }
}

async function importChapters(spec, bookId, opts) {
  const source = sourceId(spec)
  // 1. 详情第一页(page=1 通用; paged 源第一页由引擎用 page=1)
  let d = await srcDetail(spec, bookId, 1, 15000)
  let chapters = d.chapters.slice()
  if (!chapters.length) throw new Error('该书没有章节')

  // 2. 分页补齐: paged 源按 hasMore/total 翻页
  if (d.networkPaged) {
    let page = 2
    const want = Number(d.book.songNum || d.total || 0)
    while (d.hasMore && page <= 100 && (!want || chapters.length < want)) {
      try {
        const nd = await srcDetail(spec, bookId, page, 15000)
        if (!nd.chapters.length) break
        chapters = chapters.concat(nd.chapters)
        d.hasMore = nd.hasMore
        page++
      } catch (e) { break }
    }
  }

  const limit = Number(opts && opts.limit) || 0
  const start = Number(opts && opts.start) || 1
  if (limit > 0) chapters = chapters.slice(0, limit)

  const base = await resolvePublicBase()
  const book = d.book || {}
  const title = book.title || bookId
  const artist = book.narrator || book.author || sourceName(spec)
  const cover = book.cover || ''
  const items = []
  for (let i = 0; i < chapters.length; i++) {
    const c = chapters[i]
    const fullId = String(c.id || '')
    const hash = fullId.indexOf('#') >= 0 ? fullId.split('#').pop() : fullId
    const sidChapter = fullId && /[^\d]/.test(fullId) ? fullId : (fullId || String(start + i))
    const sid = source + '|' + bookId + '|' + sidChapter
    const no = hash || String(start + i)
    const ep = '第' + ('000' + no).slice(-3) + '集'
    items.push({
      title: title + ' ' + ep + (c.title && String(c.title).indexOf('集') < 0 ? ' ' + c.title : ''),
      artist: artist,
      album: title,
      url: base + '/api/v1/jsplugin/shiyin/stream?id=' + encodeURIComponent(sid),
      cover_url: cover,
      radio_mode: 'audio_only',
    })
  }

  const host = (await songloft.plugin.getHostUrl()).replace(/\/$/, '')
  const token = await songloft.plugin.getToken()
  const authH = { 'Content-Type': 'application/json', 'Authorization': 'Bearer ' + token }
  const pKey = playlistKey(source, bookId)
  const pName = shortName(title)
  let playlist = null
  try{  playlist = await resolvePlaylist(host, token, pName, pKey) } catch (e) {}

  // 幂等：宿主 /songs/radio 不去重（dedup_key/source_url 都无视），
  // 所以在插件侧按「已有歌曲 title」做指纹，重复导入只补缺失章节。
  const existingTitles = new Set()
  if (playlist && playlist.id) {
    try {
      const er = await fetch(host + '/api/v1/playlists/' + playlist.id + '/songs?limit=2000', { headers: authH })
      const ed = await er.json()
      const ess = (ed && (ed.songs || ed.data)) || []
      for (let i = 0; i < ess.length; i++) if (ess[i] && ess[i].title) existingTitles.add(ess[i].title)
    } catch (e) {}
  }
  const fresh = items.filter(function (it) { return !existingTitles.has(it.title) })
  const skippedExisting = items.length - fresh.length

  const BATCH = 25
  let imported = 0
  const errors = []
  const songIds = []
  for (let i = 0; i < fresh.length; i += BATCH) {
    const chunk = fresh.slice(i, i + BATCH)
    try {
      const r = await fetch(host + '/api/v1/songs/radio', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json', 'Authorization': 'Bearer ' + token, 'X-Fetch-Timeout-Ms': '120000' },
        body: JSON.stringify(chunk),
      })
      const text = await r.text()
      if (!r.ok) { errors.push('批次 ' + (i / BATCH + 1) + ' HTTP ' + r.status + ': ' + text.slice(0, 160)); continue }
      let res = {}
      try { res = JSON.parse(text) } catch (e) {}
      imported += Number(res.count || 0)
      const ss = res.songs || []
      for (let j = 0; j < ss.length; j++) if (ss[j] && ss[j].id) songIds.push(ss[j].id)
    } catch (e) { errors.push('批次 ' + (i / BATCH + 1) + ': ' + e.message) }
  }

  if (songIds.length && playlist && !(opts && opts.noPlaylist)) {
    try {
      const ar = await fetch(host + '/api/v1/playlists/' + playlist.id + '/songs', {
        method: 'POST', headers: authH, body: JSON.stringify({ song_ids: songIds }),
      })
      const at = await ar.text()
      if (!ar.ok) errors.push('加歌到歌单 HTTP ' + ar.status + ': ' + at.slice(0, 120))
    } catch (e) { errors.push('加歌到歌单: ' + e.message) }
  }
  return {
    ok: errors.length === 0, book: title, artist: artist, source: source,
    total: chapters.length, imported: imported, skipped_existing: skippedExisting,
    playlist: playlist || undefined,
    base: base, sources: SOURCES.length, errors: errors.length ? errors : undefined,
  }
}

// ==== 小爱音箱播放器代理后端（player-backend）====
// ==== 小爱音箱播放器代理后端（team-lead 直写）====
// 粘贴位置：main.js 的 `// ============ 路由处理 ============` 之前
const STORAGE_AUTOPLAY = 'shiyin.player.autoplay'
// 设备账号不写死：从 miot /accounts 动态取第一个 managed 设备。
let DEV_CACHE = { at: 0, value: null }

async function hostBaseToken() {
  const host = String(await songloft.plugin.getHostUrl()).replace(/\/+$/, '')
  const token = await songloft.plugin.getToken()
  return { host: host, token: token }
}

async function miotFetch(path, method, body, query) {
  const h = await hostBaseToken()
  let url = h.host + '/api/v1/jsplugin/miot/api' + path
  const qs = []
  if (query) {
    Object.keys(query).forEach(function (k) {
      const v = query[k]
      if (v !== undefined && v !== null && v !== '') qs.push(encodeURIComponent(k) + '=' + encodeURIComponent(String(v)))
    })
  }
  if (qs.length) url += (url.indexOf('?') >= 0 ? '&' : '?') + qs.join('&')
  const opts = {
    method: method || 'GET',
    headers: {
      'Authorization': 'Bearer ' + h.token,
      'Content-Type': 'application/json',
      'Accept': 'application/json',
      'X-Fetch-Timeout-Ms': '15000'
    }
  }
  if (body) opts.body = JSON.stringify(body)
  let text = ''
  try {
    const r = await fetch(url, opts)
    text = await r.text()
    let d = null
    try { d = JSON.parse(text) } catch (e) { throw new Error('返回非 JSON（HTTP ' + r.status + '）: ' + text.slice(0, 80)) }
    if (!r.ok) throw new Error('HTTP ' + r.status + ': ' + String(d.error || text).slice(0, 120))
    return d || {}
  } catch (e) {
    throw new Error(path + ' 调用失败: ' + (e && e.message))
  }
}

async function hostApi(path) {
  const h = await hostBaseToken()
  const r = await fetch(h.host + path, {
    method: 'GET',
    headers: {
      'Authorization': 'Bearer ' + h.token,
      'Accept': 'application/json',
      'X-Fetch-Timeout-Ms': '15000'
    }
  })
  const text = await r.text()
  if (!r.ok) throw new Error('宿主 HTTP ' + r.status + ': ' + text.slice(0, 100))
  try { return JSON.parse(text) } catch (e) { throw new Error('宿主返回非 JSON') }
}

async function getPlayerDevice() {
  if (DEV_CACHE.value && Date.now() - DEV_CACHE.at < 120000) return DEV_CACHE.value
  let acc = '', dev = '', name = '小爱音箱', mode = 'order', volume = 0
  try {
    const d = await miotFetch('/accounts', 'GET')
    const list = (d && d.data) || []
    for (let i = 0; i < list.length; i++) {
      const a = list[i]
      const ds = a.devices || []
      for (let j = 0; j < ds.length; j++) {
        const x = ds[j]
        if (x.managed) {
          acc = String(a.id || a.account || '')
          dev = String(x.device_id || '')
          name = String(x.alias || x.name || '小爱音箱')
          mode = String(x.play_mode || 'order')
          volume = Number(x.volume) || 0
          break
        }
      }
      if (dev) break
    }
  } catch (e) { songloft.log.warn('[player] accounts: ' + e.message) }
  const value = { account_id: acc, device_id: dev, name: name, play_mode: mode, volume: volume }
  DEV_CACHE = { at: Date.now(), value: value }
  return value
}

function shortEpisode(title, index) {
  const s = String(title || '')
  let m = s.match(/第\s*0*(\d+)\s*集/)
  if (m) return '第' + m[1] + '集'
  m = s.match(/(\d+)\s*$/)
  if (m) return '第' + m[1] + '集'
  return s.length > 16 ? s.slice(0, 16) + '\u2026' : (s || ('\u7b2c' + (index + 1) + '\u96c6'))
}

async function resolveBooks() {
  const d = await hostApi('/api/v1/playlists?limit=200')
  const list = (d && (d.playlists || d.data)) || []
  const out = []
  for (let i = 0; i < list.length; i++) {
    const p = list[i]
    if (!p || p.type !== 'radio' || !(Number(p.song_count) > 0)) continue
    out.push({ id: Number(p.id), name: String(p.name || ''), description: String(p.description || ''),
      cover_url: String(p.cover_url || ''), song_count: Number(p.song_count) })
  }
  return out
}

async function getAutoplay() {
  try {
    let v = songloft.storage.get(STORAGE_AUTOPLAY)
    if (v && typeof v.then === 'function') v = await v
    if (v == null) return true
    const o = typeof v === 'string' ? JSON.parse(v) : v
    return !o || o.enabled !== false
  } catch (e) { return true }
}

async function handlePlayerBootstrap(req) {
  try {
    const dev = await getPlayerDevice()
    const q = { account_id: dev.account_id, device_id: dev.device_id }
    let state = null
    let online = false
    try {
      const s = await miotFetch('/player/status', 'GET', null, q)
      if (s.success) { state = s.data; online = true }
    } catch (e) { songloft.log.warn('[player] status: ' + e.message) }
    const books = await resolveBooks()
    let latest = null
    for (let i = 0; i < books.length; i++) {
      try {
        const pr = await miotFetch('/playlists/' + books[i].id + '/progress', 'GET', null, q)
        const p = (pr && pr.success) ? pr.data : null
        books[i].progress = p
        if (p && p.updated_at && (!latest || Number(p.updated_at) > Number(latest.updated_at))) latest = p
      } catch (e) { books[i].progress = null }
    }
    return json(200, {
      ok: true,
      device: {
        account_id: dev.account_id, device_id: dev.device_id, name: dev.name,
        volume: state && state.volume != null ? state.volume : dev.volume,
        play_mode: state ? state.play_mode : dev.play_mode,
        online: online
      },
      state: state,
      progress: latest,
      books: books,
      autoplay: await getAutoplay()
    })
  } catch (e) {
    return json(200, { ok: false, error: e && e.message })
  }
}

async function handlePlayerBooks(req) {
  try { return json(200, { ok: true, books: await resolveBooks() }) }
  catch (e) { return json(200, { ok: false, error: e && e.message }) }
}

async function handlePlayerEpisodes(req) {
  try {
    const q = parseQuery(req.query)
    const pid = Number(q.playlist_id || 0)
    if (!pid) return json(400, { ok: false, error: '缺少 playlist_id' })
    const d = await hostApi('/api/v1/playlists/' + pid + '/songs?limit=1000')
    const arr = (d && (d.songs || d.data)) || []
    const eps = []
    for (let i = 0; i < arr.length; i++) {
      const s = arr[i]
      eps.push({ index: i, id: s.id, title: String(s.title || ''),
        shortTitle: shortEpisode(s.title, i), artist: String(s.artist || ''),
        duration: Number(s.duration) || 0, cover_url: String(s.cover_url || '') })
    }
    return json(200, { ok: true, playlist_id: pid, total: eps.length, episodes: eps })
  } catch (e) { return json(200, { ok: false, error: e && e.message }) }
}

async function handlePlayerControl(req) {
  let b = {}
  try { b = JSON.parse(req.body || '{}') } catch (e) {}
  const action = String(b.action || '')
  try {
    const dev = await getPlayerDevice()
    const q = { account_id: dev.account_id, device_id: dev.device_id }
    let path = ''
    const body = { account_id: dev.account_id, device_id: dev.device_id }
    if (action === 'play_episode') {
      const pid = Number(b.playlist_id || 0)
      if (!pid) return json(400, { ok: false, error: '缺少 playlist_id' })
      body.playlist_id = pid
      body.play_mode = (await getAutoplay()) ? 'order' : 'singlePlay'
      if (b.song_id) body.song_id = Number(b.song_id)
      if (b.index !== undefined && b.index !== null && b.index !== '') body.start_index = Number(b.index)
      path = '/player/play'
    } else if (action === 'toggle') path = '/player/toggle'
    else if (action === 'pause') path = '/player/toggle'
    else if (action === 'stop') path = '/player/stop'
    else if (action === 'next') path = '/player/next'
    else if (action === 'previous') path = '/player/previous'
    else if (action === 'seek') { body.position = Number(b.position || 0); path = '/player/seek' }
    else if (action === 'volume') { body.volume = Math.max(0, Math.min(100, Number(b.volume || 0))); path = '/mina/volume' }
    else if (action === 'speed') { body.speed = Number(b.speed || 1); path = '/player/speed' }
    else if (action === 'mode') { body.play_mode = String(b.play_mode || 'order'); path = '/player/mode' }
    else return json(400, { ok: false, error: '未知 action: ' + action })
    const d = await miotFetch(path, 'POST', body)
    if (d && d.success === false) return json(200, { ok: false, error: d.error || '控制失败' })
    return json(200, { ok: true, data: (d && d.data) || {} })
  } catch (e) { return json(200, { ok: false, error: e && e.message }) }
}

async function handlePlayerAutoplay(req) {
  let b = {}
  try { b = JSON.parse(req.body || '{}') } catch (e) {}
  const enabled = b.enabled !== false
  try {
    await songloft.storage.set(STORAGE_AUTOPLAY, JSON.stringify({ enabled: enabled }))
    // 开关要真生效：有活跃歌单时立刻切 MIoT 播放模式
    const dev = await getPlayerDevice()
    const q = { account_id: dev.account_id, device_id: dev.device_id }
    let applied = false
    try {
      const s = await miotFetch('/player/status', 'GET', null, q)
      if (s.success && s.data && Number(s.data.playlist_id) > 0) {
        await miotFetch('/player/mode', 'POST', {
          account_id: dev.account_id, device_id: dev.device_id,
          play_mode: enabled ? 'order' : 'singlePlay'
        })
        applied = true
      }
    } catch (e) { songloft.log.warn('[player] apply mode: ' + e.message) }
    return json(200, { ok: true, enabled: enabled, applied: applied })
  } catch (e) { return json(200, { ok: false, error: e && e.message }) }
}

const COVER_TTL = 7 * 86400000
const coverJobs = new Map()
function coverSlot(key) { return "cover.v1." + key[0] + (Number(key.slice(1)) % 128) }
async function handlePlayerCover(req) {
  try {
    const q = parseQuery(req.query)
    const pid = Number(q.playlist_id || 0)
    const sid = Number(q.song_id || 0)
    if (!pid && !sid) return json(400, { ok: false, error: '缺少 playlist_id 或 song_id' })
    const key = pid ? 'p' + pid : 's' + sid
    if (!Number.isSafeInteger(pid || sid) || (pid || sid) <= 0) throw Error("无效的封面 ID")
    if (coverJobs.has(key)) return await coverJobs.get(key)
    const task = readPlayerCover(key, pid, sid)
    coverJobs.set(key, task)
    try { return await task } finally {
      if (coverJobs.get(key) === task) coverJobs.delete(key)
    }
  } catch (e) { return json(200, { ok: false, error: e.message }) }
}

async function readPlayerCover(key, pid, sid) {
  try {
    const slot = coverSlot(key)
    try {
      const saved = JSON.parse(await songloft.storage.get(slot))
      if (saved && saved.key === key && saved.url) {
        const age = Date.now() - saved.at
        if (age >= 0 && age < COVER_TTL) return json(200, { ok: true, data_url: saved.url, ttl_ms: COVER_TTL - age })
      }
    } catch (e) { /* Missing or unavailable storage */ }
    const h = await hostBaseToken()
    const path = pid ? '/api/v1/playlists/' + pid + '/cover' : '/api/v1/songs/' + sid + '/cover'
    const r = await fetch(h.host + path, {
      method: 'GET',
      headers: { 'Authorization': 'Bearer ' + h.token, 'X-Fetch-Timeout-Ms': '15000' }
    })
    if (!r.ok) return json(200, { ok: false, error: '封面 HTTP ' + r.status })
    let ct = 'image/jpeg'
    try { ct = r.headers.get('content-type') || ct } catch (e) {}
    const buf = await r.arrayBuffer()
    ct = ct.split(";")[0].trim()
    if (ct === "application/octet-stream") ct = "image/jpeg"
    if (!/^image[/][a-z0-9.+-]+$/i.test(ct)) throw Error("无效的封面格式")
    const bytes = new Uint8Array(buf)
    let raw = ''
    if (!bytes.length || bytes.length > 8388608) throw Error("封面大小异常")
    const CH = 0x8000
    for (let i = 0; i < bytes.length; i += CH) {
      raw += String.fromCharCode.apply(null, bytes.subarray(i, i + CH))
    }
    const url = 'data:' + ct + ';base64,' + btoa(raw)
    const at = Date.now()
    if (bytes.length <= 524288 && coverJobs.has(key)) {
      try { await songloft.storage.set(slot, JSON.stringify({ key, at, url })) } catch (e) {}
    }
    return json(200, { ok: true, data_url: url, ttl_ms: COVER_TTL })
  } catch (e) {
    return json(200, { ok: false, error: e && e.message })
  }
}

async function handlePlayerRemove(req) {
  let b = {}
  try { b = JSON.parse(req.body || '{}') } catch (e) {}
  const pid = Number(b.playlist_id || 0)
  if (!pid) return json(400, { ok: false, error: '缺少 playlist_id' })
  const mode = String(b.mode || 'shelf')
  try {
    const h = await hostBaseToken()
    let removedSongs = 0
    if (mode === 'all') {
      const d = await hostApi('/api/v1/playlists/' + pid + '/songs?limit=1000')
      const arr = (d && (d.songs || d.data)) || []
      for (let i = 0; i < arr.length; i++) {
        try {
          const r = await fetch(h.host + '/api/v1/songs/' + arr[i].id, {
            method: 'DELETE',
            headers: { 'Authorization': 'Bearer ' + h.token, 'X-Fetch-Timeout-Ms': '15000' }
          })
          if (r.ok) removedSongs++
        } catch (e) {}
      }
    }
    const r = await fetch(h.host + '/api/v1/playlists/' + pid, {
      method: 'DELETE',
      headers: { 'Authorization': 'Bearer ' + h.token, 'X-Fetch-Timeout-Ms': '15000' }
    })
    const text = await r.text()
    if (!r.ok) return json(200, { ok: false, error: '删除歌单 HTTP ' + r.status + ': ' + text.slice(0, 100) })
    let d = {}
    try { d = JSON.parse(text) } catch (e) {}
    coverJobs.delete("p" + pid)
    try { await songloft.storage.set(coverSlot("p" + pid), "") } catch (e) {}
    DEV_CACHE = { at: 0, value: null }
    return json(200, { ok: true, mode: mode, removed_songs: removedSongs, deleted_songs: Number(d.deleted_songs || 0) })
  } catch (e) {
    return json(200, { ok: false, error: e && e.message })
  }
}

// ============ 路由处理 ============

async function handleStream(req) {
  const q = parseQuery(req.query)
  const sid = q.id || ''
  const p = parseSid(sid)
  if (!p) return json(400, { error: '缺少或非法 id 参数，格式 <source>|<bookId>|<chapter>' })
  try {
    const u = await resolveAudioUrl(p)
    songloft.log.info('[stream] ' + sid + ' -> ' + u.slice(0, 80) + '...')
    return { statusCode: 302, headers: { 'Location': u, 'Cache-Control': 'no-store' }, body: '' }
  } catch (e) {
    songloft.log.error('[stream] 取链失败 ' + sid + ': ' + e.message)
    return json(502, { error: '取链失败: ' + e.message })
  }
}

async function handleSearch(req) {
  const q = parseQuery(req.query)
  const kw = (q.kw || q.keyword || '').trim()
  const source = q.source || ''
  const page = q.page || '1'
  if (!kw) return json(400, { error: '缺少 kw 参数' })
  const specs = source ? [findSource(source)].filter(Boolean) : SOURCES.map(function (s) { return s.spec })
  if (!specs.length) return json(400, { error: '没有可用源，请先添加订阅' })
  const out = []
  const errs = []
  for (let i = 0; i < specs.length; i++) {
    try {
      const items = await srcSearch(specs[i], kw, page, 12000)
      for (let j = 0; j < items.length; j++) out.push(items[j])
    } catch (e) { errs.push(sourceId(specs[i]) + ': ' + e.message) }
  }
  return json(200, { ok: true, count: out.length, items: out, errors: errs.length ? errs : undefined })
}

// ===== 语音点播：书名归一化 + 书架匹配 =====
// MIoT 规则引擎会先把「播放听书」「我想听的是」这类前缀吃掉再转发 keyword，
// 所以这里不能再要求 keyword 自带「听书/评书」前缀（旧逻辑导致所有听书点播 404 让位洛雪）。
// 改用书架匹配认领：用户点播的书几乎都在书架里，命中后零网络请求直接返回 stream URL。
function normBookName(s) {
  return String(s || '').toLowerCase()
    .replace(/[|：:·•\-—_,，。！？!?'"（）()【】\[\]\s]/g, '')
    .replace(/^(?:的|了|是|给我|我想听|我要听|我想听的是|请播放|播放|来一段|来一集|放)/, '')
    .replace(/(全集|广播剧|有声书|有声小说|听书|评书|精品|完整版)$/i, '')
}
// 子序列匹配：kw 的每个字按顺序出现在 name 里（「奶龙上学记二年级」→「奶龙上学记惊喜二年级」）
// 纯音乐点播特征：这些词出现时让位洛雪，不抢
function looksLikeMusic(kw) {
  return /(晴天|歌曲|精选|合集|专辑|单曲|原唱|翻唱|周杰伦|薛之谦|牛仔|流行|音乐|mv|现场版|演唱会)/i.test(kw)
}

function subseq(kw, name) {
  if (!kw) return false
  let j = 0
  for (let i = 0; i < name.length && j < kw.length; i++) if (name[i] === kw[j]) j++
  return j === kw.length
}
function bookScore(kw, bookName) {
  const n = normBookName(bookName)
  if (!n) return 0
  if (kw === n) return 100
  if (n.indexOf(kw) >= 0) return 80 - (n.length - kw.length)
  if (kw.indexOf(n) >= 0 && n.length >= 3) return 70
  // 短词不做子序列，避免「晴天」误抢音乐
  if (kw.length >= 4 && subseq(kw, n)) return 50 - (n.length - kw.length)
  return 0
}
// 从书架书构造 topone 命中结果（不触发 srcDetail，毫秒级）
async function toponeFromBook(book, base) {
  const d = await hostApi('/api/v1/playlists/' + book.id + '/songs?limit=1000')
  const songs = (d && (d.songs || d.data)) || []
  if (!songs.length) return null
  const song = songs[0]
  let sid = ''
  const m = String(song.source_url || '').match(/[?&]id=([^&]+)/)
  if (m) try { sid = decodeURIComponent(m[1]) } catch (e) { sid = m[1] }
  if (!sid) {
    // 兜底：从 playlist description 取 source:bookId
    const dm = String(book.description || '').match(/\[shiyin\s+([^\]]+)\]/)
    if (dm) sid = dm[1] + '|1'
  }
  if (!sid) return null
  return {
    title: String(song.title || book.name),
    artist: String(song.artist || '有声书'),
    album: book.name,
    cover_url: String(song.cover_url || book.cover_url || ''),
    duration: Number(song.duration) || 0,
    url: base + '/api/v1/jsplugin/shiyin/stream?id=' + encodeURIComponent(sid),
    plugin_entry_path: 'shiyin',
    source_data: JSON.stringify({ playlist_id: book.id, sid: sid, fromShelf: true }),
  }
}

// MIoT external-search topone: POST {keyword} -> {code, data}
// 书架匹配优先；未命中才走源搜索；纯音乐词让位洛雪。
async function handleTopOne(req) {
  let body = {}
  try { body = JSON.parse(req.body || '{}') } catch (e) {}
  let keyword = String(body.keyword || '').replace(/\s+/g, ' ').trim()
  if (!keyword) return json(200, { code: 404, msg: 'empty keyword' })
  // 兼容少数未剥离前缀的场景
  keyword = keyword.replace(/^(?:(?:请给我|给我|我想听的是|我想听|我要听|播放|放)\s*)?(听书|有声书|有声小说|评书)[：:\s]*/i, '').trim()
  if (!keyword) return json(200, { code: 404, msg: 'empty book keyword' })

  const kw = normBookName(keyword)
  if (!kw) return json(200, { code: 404, msg: 'empty keyword' })

  try {
    // 1) 书架匹配（毫秒级，无外网请求）
    const books = await resolveBooks()
    let best = null
    let bestScore = 0
    for (let i = 0; i < books.length; i++) {
      const sc = bookScore(kw, books[i].name)
      if (sc > bestScore) { bestScore = sc; best = books[i] }
    }
    if (best) {
      const base = await resolvePublicBase()
      const data = await toponeFromBook(best, base)
      if (data) {
        songloft.log.info('[shiyin] topone shelf hit: ' + keyword + ' -> ' + best.name + ' (score ' + bestScore + ')')
        return json(200, { code: 0, msg: 'success', data: data })
      }
    }

    // 2) 书架未命中：做一次轻量源搜索兜底。听书源几乎不会有歌曲名，
    //    搜不到就返回 404 让位洛雪；命中才认领，避免吞掉纯音乐点播。

    if (looksLikeMusic(keyword)) return json(200, { code: 404, msg: 'music query, defer to lxmusic' })

    let hit = null
    let spec = null
    for (let i = 0; i < SOURCES.length && !hit; i++) {
      const s = SOURCES[i].spec
      try {
        const items = await srcSearch(s, keyword, 1, 9000)
        // 相关性过滤：结果标题要和关键词有足够重合，避免误吞音乐点播
        var good = items.find(function (it) {
          var t = normBookName(it.title || '')
          var k = normBookName(keyword)
          if (!t || !k) return false
          if (t.indexOf(k) >= 0 || k.indexOf(t) >= 0) return true
          var same = 0
          for (var ci = 0; ci < k.length; ci++) if (t.indexOf(k[ci]) >= 0) same++
          return k.length >= 2 && same / k.length >= 0.6
        })
        if (good) { hit = good; spec = s }
      } catch (e) {}
    }
    if (!hit) return json(200, { code: 404, msg: 'no audiobook found' })

    const d = await srcDetail(spec, hit.id, 1, 9000)
    const book = d.book || hit
    const chapter = d.chapters[0]
    if (!chapter) return json(200, { code: 404, msg: 'book has no playable chapter' })

    const sid = sourceId(spec) + '|' + hit.id + '|' + (String(chapter.id || '1'))
    const base = await resolvePublicBase()
    const chapterTitle = chapter.title || ('第' + String(chapter.id || '1').split('#').pop() + '集')
    const title = (book.title || hit.title || keyword) + ' ' + chapterTitle
    return json(200, {
      code: 0, msg: 'success',
      data: {
        title: title,
        artist: book.narrator || book.author || '有声书',
        album: book.title || hit.title || keyword,
        cover_url: book.cover || hit.cover || '',
        duration: Number(chapter.duration) || 0,
        url: base + '/api/v1/jsplugin/shiyin/stream?id=' + encodeURIComponent(sid),
        plugin_entry_path: 'shiyin',
        source_data: JSON.stringify({ source: sourceId(spec), bookId: hit.id, chapterId: chapter.id }),
      },
    })
  } catch (e) {
    songloft.log.warn('[shiyin] topone failed: ' + e.message)
    return json(200, { code: 404, msg: 'search failed: ' + e.message })
  }
}

async function handleDetail(req) {
  const q = parseQuery(req.query)
  const source = q.source || (SOURCES[0] ? sourceId(SOURCES[0].spec) : '')
  const id = q.id
  const page = q.page || '1'
  if (!id) return json(400, { error: '缺少 id 参数' })
  const spec = findSource(source)
  if (!spec) return json(400, { error: '未知源: ' + source })
  try {
    const d = await srcDetail(spec, id, page, 15000)
    return json(200, { ok: true, source: source, book: d.book, chapters: d.chapters,
      total: d.total, hasMore: d.hasMore, networkPaged: d.networkPaged })
  } catch (e) { return json(502, { error: e.message }) }
}

async function handleImport(req) {
  let body = {}
  try { body = JSON.parse(req.body || '{}') } catch (e) {}
  const source = body.source || (SOURCES[0] ? sourceId(SOURCES[0].spec) : '')
  const bookId = body.id || body.bookId
  if (!bookId) return json(400, { error: '缺少 id' })
  const spec = findSource(source)
  if (!spec) return json(400, { error: '未知源: ' + source })
  try {
    const r = await importChapters(spec, bookId, { limit: body.limit, start: body.start })
    return json(200, r)
  } catch (e) {
    songloft.log.error('[import] ' + e.message)
    return json(500, { error: e.message })
  }
}

// 订阅管理: GET 列表 / POST {action:add|remove|refresh|setbase, url?}
async function handleSubscriptions(req) {
  if (req.method === 'POST') {
    let body = {}
    try { body = JSON.parse(req.body || '{}') } catch (e) {}
    const action = body.action || 'add'
    try {
      if (action === 'add') {
        const url = String(body.url || '').trim()
        if (!url) return json(400, { ok: false, error: '缺少 url' })
        const n = await installSub(url)
        return json(200, { ok: true, msg: '订阅已添加，' + n + ' 个源', urls: SUBS.urls, sourceCount: SOURCES.length })
      }
      if (action === 'remove') {
        const url = String(body.url || '').trim()
        SUBS.urls = SUBS.urls.filter(function (u) { return u !== url })
        delete SUBS.cache[url]
        saveSubs(); reloadSources()
        return json(200, { ok: true, msg: '已移除', urls: SUBS.urls, sourceCount: SOURCES.length })
      }
      if (action === 'refresh') {
        const url = body.url ? String(body.url).trim() : ''
        let n = 0
        if (url) { n = await installSub(url) }
        else {
          for (let i = 0; i < SUBS.urls.length; i++) {
            try { await installSub(SUBS.urls[i]); n++ } catch (e) { songloft.log.warn('[sub] refresh fail: ' + e.message) }
          }
        }
        return json(200, { ok: true, msg: '刷新完成 ' + n + ' 个订阅', sourceCount: SOURCES.length })
      }
      if (action === 'setbase') {
        const b = String(body.base || '').trim().replace(/\/+$/, '')
        if (!b) await songloft.storage.del ? songloft.storage.del(STORAGE_BASE) : songloft.storage.set(STORAGE_BASE, '')
        else songloft.storage.set(STORAGE_BASE, b)
        return json(200, { ok: true, msg: '基地址已设', base: b || (await resolvePublicBase()) })
      }
      return json(400, { ok: false, error: '未知 action' })
    } catch (e) {
      return json(200, { ok: false, error: e.message })
    }
  }
  // GET: 列订阅 + 源清单
  const subs = SUBS.urls.map(function (u) {
    const c = SUBS.cache[u]
    let cnt = 0
    if (c && c.body) { try { cnt = parseSubscription(c.body).length } catch (e) {} }
    return { url: u, savedAt: c ? c.savedAt : 0, sources: cnt, stale: !c || !c.savedAt || Date.now() - c.savedAt > SUB_TTL_MS }
  })
  const sourceList = SOURCES.map(function (s) {
    const sp = s.spec
    return { id: sourceId(sp), name: sourceName(sp), desc: sp.desc || '',
      searchable: !!(sp.search && sp.search.url), fromUrl: s.fromUrl }
  })
  return json(200, { ok: true, subs: subs, sources: sourceList, sourceCount: SOURCES.length,
    base: await resolvePublicBase() })
}

// ============ 管理页面 ============

function pageIndex() {
  return `<!DOCTYPE html>
<html lang="zh-CN">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1,viewport-fit=cover">
<meta name="theme-color" content="#0B0E14">
<title>拾音TV</title>
<style>
/* 配色 1:1 抄自 luopos/shiyin src/com/shiyin/app/util/Ui.java */
:root{
  --bg:#0B0E14;--bg2:#141922;--bg3:#1C2230;
  --amber:#F5A524;--amber2:#FFC24B;--teal:#4FD1C5;
  --text:#E9EEF7;--dim:#8A96A8;--dim2:#5C6675;--red:#F0555A;
  --focus:#26324A;--card:#121722;--divider:#202634;--line:#2A3242;
  --rail:184px;
}
*{box-sizing:border-box;-webkit-tap-highlight-color:transparent}
html,body{margin:0;height:100%}
body{background:var(--bg);color:var(--text);
  font:15px/1.5 -apple-system,BlinkMacSystemFont,"Segoe UI",Roboto,"PingFang SC","Microsoft YaHei",sans-serif}
button{font:inherit;color:inherit;background:none;border:0;cursor:pointer}
#app{display:flex;height:100vh;overflow:hidden}

/* ---------- 导航栏：竖屏顶部横排 / 宽屏左侧竖栏（对应 TvMainActivity.buildNavRail 两分支） ---------- */
.nav{background:var(--bg2);flex:0 0 auto;display:flex}
.nav-brand{font-weight:700;color:var(--amber);letter-spacing:.5px}
.nav-badge{font-size:14px;color:var(--text);background:var(--bg3);border-radius:6px;padding:2px 8px;margin-left:6px}
.nav-item{display:flex;align-items:center;border-radius:12px;color:var(--dim);transition:background .12s,color .12s}
.nav-item .ico{text-align:center}
.nav-item.on{background:#202839;color:var(--amber)}
.nav-item.on .ico{color:var(--amber)}
.nav-item:active{background:var(--focus);color:var(--text);box-shadow:inset 0 0 0 2px var(--amber)}

/* 竖屏：单行 brand + 搜索 + tabs */
@media (max-width:767px){
  #app{flex-direction:column}
  .nav{flex-direction:row;align-items:center;padding:8px 8px;gap:0}
  .nav-brand{font-size:18px;padding-right:4px;flex:0 0 auto}
  .nav-search{width:40px;height:40px;display:grid;place-items:center;font-size:17px;color:var(--dim);border-radius:10px;margin-right:4px;flex:0 0 auto}
  .nav-search:active{background:var(--amber);color:var(--bg)}
  .nav-item{flex:1 1 0;min-width:0;flex-direction:column;justify-content:center;padding:6px 4px;min-height:52px;margin-right:2px}
  .nav-item .ico{font-size:17px;line-height:1.1}
  .nav-item .lbl{font-size:12px;white-space:nowrap}
}
/* 宽屏：左侧 184px 竖栏 */
@media (min-width:768px){
  .nav{flex-direction:column;width:var(--rail);padding:18px 12px}
  .nav-brand{font-size:26px}
  .nav-sub{display:flex;align-items:center;margin-top:2px}
  .nav-search{display:flex;align-items:center;min-height:52px;padding:8px 12px;margin-top:10px;
    border-radius:10px;background:var(--bg3);box-shadow:inset 0 0 0 1px var(--line);color:var(--dim);font-size:16px}
  .nav-search:active{background:var(--amber);color:var(--bg);box-shadow:none}
  .nav-gap{height:14px}
  .nav-item{flex-direction:row;padding:11px 12px;min-height:58px;margin-bottom:4px;gap:0}
  .nav-item .ico{font-size:20px;width:36px}
  .nav-item .lbl{font-size:17px;padding-left:12px}
  .nav-fill{flex:1}
  .nav-hint{font-size:14px;color:var(--dim2);line-height:1.7;padding-left:8px}
}
@media (max-width:767px){ .nav-sub,.nav-gap,.nav-fill,.nav-hint{display:none} }

/* ---------- 内容区 ---------- */
.content{flex:1;min-width:0;overflow-y:auto;overflow-x:hidden;background:var(--bg)}
.page{display:none}
.page.on{display:block}
.pad{padding:0 24px}

/* 页头：TvMainActivity.pageHeader */
.ph{padding:20px 24px 6px}
.ph h1{margin:0;font-size:26px;font-weight:700;color:var(--text);line-height:1.25}
.ph p{margin:4px 0 0;font-size:14px;color:var(--dim2)}

/* sectionTitle：4x20 琥珀竖条 + 18px bold */
.st{display:flex;align-items:center;padding:22px 24px 10px}
.st i{display:block;width:4px;height:20px;border-radius:2px;background:var(--amber);flex:0 0 auto}
.st b{flex:1;margin-left:10px;font-size:18px;font-weight:700;color:var(--text)}
.st em{font-style:normal;font-size:14px;color:var(--text);padding:8px 18px;min-height:48px;display:flex;align-items:center;border-radius:22px}
.st em:active{background:var(--focus);box-shadow:inset 0 0 0 2px var(--amber)}

/* ---------- 书卡：TvWidgets.bookCard 128x168 ---------- */
.cards{display:flex;gap:6px;overflow-x:auto;padding:0 18px 4px;scrollbar-width:none}
.cards::-webkit-scrollbar{display:none}
.cards.wrap{display:grid;grid-template-columns:repeat(auto-fill,128px);gap:6px;overflow:visible;justify-content:start}
@media (max-width:767px){.cards.wrap{grid-template-columns:repeat(2,minmax(0,1fr))}}
@media (min-width:768px) and (max-width:1100px){.cards.wrap{grid-template-columns:repeat(3,minmax(0,1fr))}}
.card{width:128px;padding:8px 8px 12px;border-radius:14px;background:var(--card);
  transition:background .12s,box-shadow .12s;text-align:left;flex:0 0 auto}
.card:active{background:var(--focus);box-shadow:0 0 0 2px var(--amber)}
.card .cv{position:relative;width:100%;height:168px;border-radius:8px;overflow:hidden;background:var(--bg3);
  display:grid;place-items:center;font-size:34px;font-weight:700;color:#3C4A63}
.card .cv img{width:100%;height:100%;object-fit:cover;display:block}
.card .tt{margin-top:10px;font-size:15px;font-weight:700;color:var(--text);min-height:40px;
  line-height:20px;display:-webkit-box;-webkit-line-clamp:2;-webkit-box-orient:vertical;overflow:hidden}
.card .ss{margin-top:3px;font-size:14px;color:var(--dim);white-space:nowrap;overflow:hidden;text-overflow:ellipsis}
.card .pg{position:absolute;left:0;right:0;bottom:0;height:3px;background:rgba(0,0,0,.45)}
.card .pg i{display:block;height:100%;background:var(--amber)}

/* ---------- 书行：TvWidgets.bookRow ---------- */
.row{display:flex;align-items:center;padding:12px 22px;min-height:96px;border-radius:14px;width:100%;text-align:left;
  transition:background .12s,box-shadow .12s}
.row:active{background:var(--focus);box-shadow:0 0 0 2px var(--amber)}
.row .cv{width:56px;height:76px;border-radius:8px;overflow:hidden;background:var(--bg3);flex:0 0 auto;
  display:grid;place-items:center;font-size:22px;font-weight:700;color:#3C4A63}
.row .cv img{width:100%;height:100%;object-fit:cover;display:block}
.row .col{flex:1;min-width:0;margin-left:16px}
.row .t1{font-size:17px;font-weight:700;color:var(--text);white-space:nowrap;overflow:hidden;text-overflow:ellipsis}
.row .t2{margin-top:4px;font-size:14px;color:var(--dim);white-space:nowrap;overflow:hidden;text-overflow:ellipsis}
.row .t3{margin-top:4px;font-size:14px;color:var(--dim2);white-space:nowrap;overflow:hidden;text-overflow:ellipsis}
.row .arr{font-size:20px;color:var(--dim2);padding-left:10px}
.row.flat{padding:12px 22px;min-height:60px}
.subrow{display:flex;align-items:flex-start;gap:12px;padding:13px 16px;border-radius:14px;background:var(--bg3);margin-bottom:8px}
.subrow .badge{flex:0 0 auto;font-size:12px;font-weight:700;padding:4px 9px;border-radius:8px;line-height:1.3}
.subrow .badge.json{color:var(--amber);background:rgba(245,165,36,.16)}
.subrow .badge.lx{color:#8B6FD6;background:rgba(139,111,214,.16)}
.subrow .body{flex:1;min-width:0}
.subrow .t1{font-size:15px;font-weight:700;color:var(--text);word-break:break-all;line-height:1.35}
.subrow .t2{margin-top:4px;font-size:12.5px;color:var(--dim2);word-break:break-all;line-height:1.4}
.subrow .acts{flex:0 0 auto;display:flex;flex-direction:column;gap:6px}
.subrow .acts .btn{padding:0 14px;min-height:36px;font-size:13px}


/* ---------- 按钮：TvWidgets.button / chip ---------- */
.btn{display:inline-flex;align-items:center;justify-content:center;font-size:16px;padding:12px 26px;
  min-height:52px;min-width:120px;border-radius:26px;background:var(--bg3);color:var(--text)}
.btn:active{background:var(--focus);box-shadow:inset 0 0 0 2px var(--amber)}
.btn.pri{background:var(--amber);color:var(--bg);font-weight:700}
.btn.pri:active{background:var(--amber2);box-shadow:inset 0 0 0 3px var(--text)}
.btn.sm{font-size:14px;padding:9px 18px;min-height:44px;min-width:0}
.chip{font-size:15px;padding:10px 20px;min-height:48px;border-radius:24px;background:var(--bg3);color:var(--text);
  display:inline-flex;align-items:center;white-space:nowrap;margin-right:10px}
.chip.on{background:var(--amber);color:var(--bg)}
.chip:active{background:var(--focus);box-shadow:inset 0 0 0 2px var(--amber)}

/* ---------- 输入 ---------- */
.inp{font:inherit;font-size:16px;padding:10px 14px;border-radius:10px;background:var(--bg3);
  border:1px solid var(--line);color:var(--text);outline:none;min-width:0}
.inp:focus{border-color:var(--amber)}
.sbox{display:flex;align-items:center;gap:10px;padding:0 24px}

/* ---------- 详情页：TvDetailActivity ---------- */
.dt-head{display:flex;align-items:center;padding:12px 26px 0;font-size:13px}
.dt-head .b{color:var(--amber);font-weight:700}
.dt-head .s{color:var(--dim);padding-left:6px}
.dt-head .g{flex:1}
.dt-head .h{font-size:11px;color:var(--dim2)}
.dt-body{display:flex;gap:0;padding:6px 26px 0}
.dt-l{width:40%;padding:4px 18px 0 0}
.dt-r{width:60%}
@media (max-width:860px){
  .dt-body{flex-direction:column;padding:6px 16px 0}
  .dt-l,.dt-r{width:100%;padding:0}
}
.info{display:flex;padding:10px}
.info .big{width:120px;height:160px;flex:0 0 auto;border-radius:10px;overflow:hidden;background:var(--bg3);
  display:grid;place-items:center;font-size:40px;font-weight:700;color:#3C4A63}
.info .big img{width:100%;height:100%;object-fit:cover;display:block}
.info .meta{flex:1;min-width:0;margin-left:14px}
.info .ti{font-size:19px;font-weight:700;color:var(--text);line-height:1.35;
  display:-webkit-box;-webkit-line-clamp:3;-webkit-box-orient:vertical;overflow:hidden}
.info .wh{margin-top:8px;font-size:12.5px;color:var(--dim);display:-webkit-box;-webkit-line-clamp:2;-webkit-box-orient:vertical;overflow:hidden}
.info .stt{margin-top:6px;font-size:11.5px;color:var(--dim2)}
.info .src{margin-top:6px;font-size:11px;color:var(--teal)}
.desc{padding:8px 10px}
.desc .lb{font-size:11px;font-weight:700;color:var(--amber)}
.desc .tx{margin-top:5px;font-size:12px;color:var(--dim);line-height:1.7;
  display:-webkit-box;-webkit-line-clamp:4;-webkit-box-orient:vertical;overflow:hidden}
.desc .tx.open{-webkit-line-clamp:unset}
.dh{display:flex;align-items:center;padding:0 10px 6px}
.dh i{display:block;width:4px;height:20px;border-radius:2px;background:var(--amber)}
.dh b{margin-left:10px;font-size:15px;font-weight:700;color:var(--text)}
.dh em{font-style:normal;margin-left:auto;font-size:11.5px;color:var(--dim2)}
.dlist{padding:0 10px}
/* 章节行：TvDetailActivity 目录行 */
.ep{display:flex;align-items:center;padding:9px 10px;border-radius:8px;width:100%;text-align:left;margin-bottom:2px;
  transition:background .1s,box-shadow .1s}
.ep:active{background:var(--focus);box-shadow:0 0 0 2px var(--amber)}
.ep .no{width:38px;flex:0 0 auto;font-size:11.5px;color:var(--dim2);font-variant-numeric:tabular-nums}
.ep .tt{flex:1;min-width:0;font-size:14px;color:var(--text);white-space:nowrap;overflow:hidden;text-overflow:ellipsis}
.ep .du{font-size:10.5px;color:var(--dim2);padding-left:8px;font-variant-numeric:tabular-nums}
.ep.cur{background:#1A1408;box-shadow:inset 0 0 0 1.5px var(--amber)}
.ep.cur .no{color:var(--amber)}
.ep.cur .tt{color:var(--amber)}

/* ---------- 播放页：TvPlayerActivity ---------- */
.pl-head{display:flex;align-items:center;padding:10px 26px 0;font-size:13px}
.pl-head .b{color:var(--amber);font-weight:700}
.pl-head .s{color:var(--dim);padding-left:6px}
.pl-head .g{flex:1}
.pl-head .h{font-size:11px;color:var(--dim2)}
.pl-body{display:flex;padding:8px 26px 10px}
.pl-l{width:44%;padding-right:18px}
.pl-r{width:56%}
@media (max-width:860px){
  .pl-body{flex-direction:column;padding:8px 16px 20px}
  .pl-l,.pl-r{width:100%;padding:0}
}
.pl-cv{width:100%;max-width:300px;aspect-ratio:3/4;border-radius:10px;overflow:hidden;background:var(--bg3);
  display:grid;place-items:center;font-size:64px;font-weight:700;color:#3C4A63;margin:0 auto}
.pl-cv img{width:100%;height:100%;object-fit:cover;display:block}
.pl-ti{margin-top:10px;font-size:17px;font-weight:700;color:var(--text);text-align:center;
  display:-webkit-box;-webkit-line-clamp:2;-webkit-box-orient:vertical;overflow:hidden}
.pl-ch{margin-top:6px;font-size:13.5px;color:var(--amber);text-align:center}
.pl-stt{margin-top:6px;font-size:12px;color:var(--dim);text-align:center}
.pl-ft{margin-top:6px;font-size:11px;color:var(--dim2);text-align:center}
.prog{display:flex;align-items:center;gap:10px;margin-top:18px}
.prog .t{width:52px;font-size:12px;color:var(--dim);font-variant-numeric:tabular-nums;flex:0 0 auto}
.prog .t.r{text-align:right}
.bar{flex:1;height:4px;border-radius:2px;background:#232B3A;overflow:hidden}
.bar i{display:block;height:100%;background:var(--amber);width:0;transition:width .4s linear}
.ctrls{display:flex;align-items:center;justify-content:center;gap:20px;margin-top:22px}
.cb{width:56px;height:56px;border-radius:50%;background:var(--bg3);display:grid;place-items:center;color:var(--text)}
.cb svg{width:24px;height:24px;fill:currentColor}
.cb:active{background:var(--focus);box-shadow:inset 0 0 0 2px var(--amber)}
.cb.main{width:76px;height:76px;background:var(--amber);color:var(--bg);font-weight:700}
.cb.main svg{width:32px;height:32px}
.cb.main:active{background:var(--amber2);box-shadow:inset 0 0 0 3px var(--text)}
.pl-tip{margin-top:10px;font-size:10.5px;color:var(--dim2);padding-left:8px}
.pl-x{display:flex;flex-wrap:wrap;gap:10px;margin-top:16px}
.pill{display:inline-flex;align-items:center;gap:8px;font-size:13px;padding:9px 16px;border-radius:20px;
  background:var(--bg3);color:var(--dim);box-shadow:inset 0 0 0 1px var(--line)}
.pill.on{background:#2A1E08;color:var(--amber);box-shadow:inset 0 0 0 1.5px var(--amber)}
.pill select,.pill input[type=checkbox]{background:transparent;border:0;color:inherit;font:inherit}
.pill select option{background:var(--bg2);color:var(--text)}
.vol{display:flex;align-items:center;gap:10px;margin-top:14px;color:var(--dim)}
.vol svg{width:18px;height:18px;fill:currentColor;flex:0 0 auto}
.vol input{flex:1;accent-color:var(--amber)}
.near{margin-top:20px}
.near .hh{display:flex;align-items:center;padding:0 0 6px}
.near .hh span{font-size:11.5px;color:var(--dim)}
.near .hh .g{flex:1}
.near .hh button{font-size:12.5px;padding:7px 16px;border-radius:16px;color:var(--text)}
.near .hh button:active{background:var(--focus);box-shadow:inset 0 0 0 1.5px var(--amber)}
.nlist{max-height:46vh;overflow-y:auto}

/* ---------- 空态/加载 ---------- */
.empty{padding:48px 32px 24px;text-align:center;font-size:16px;color:var(--dim);line-height:1.8}
.loading{padding:48px 0;text-align:center;font-size:16px;color:var(--dim)}
/* 搜索进度条：后端一次性返回无流式进度，用不确定条纹 + 模拟爬升给反馈 */
.searchprog{padding:20px 2px 8px}
.searchprog .sp-txt{display:flex;align-items:center;gap:9px;font-size:13px;color:var(--dim);margin-bottom:11px}
.searchprog .sp-spin{width:14px;height:14px;border:2px solid var(--bg3);border-top-color:var(--amber);border-radius:50%;flex:0 0 auto;animation:sp-rot .8s linear infinite}
@keyframes sp-rot{to{transform:rotate(360deg)}}
.searchprog .sp-label{flex:1;min-width:0;white-space:nowrap;overflow:hidden;text-overflow:ellipsis}
.searchprog .sp-pct{font-variant-numeric:tabular-nums;color:var(--amber);flex:0 0 auto}
.searchprog .sp-bar{height:6px;border-radius:3px;background:var(--bg3);overflow:hidden}
.searchprog .sp-fill{position:relative;height:100%;width:0;border-radius:3px;background:linear-gradient(90deg,var(--amber),var(--amber2));transition:width .25s ease}
.searchprog .sp-fill::after{content:'';position:absolute;inset:0;background-image:linear-gradient(45deg,rgba(0,0,0,.18) 25%,transparent 25%,transparent 50%,rgba(0,0,0,.18) 50%,rgba(0,0,0,.18) 75%,transparent 75%,transparent);background-size:16px 16px;animation:sp-stripe .6s linear infinite}
@keyframes sp-stripe{to{background-position:16px 0}}
.divider{height:1px;background:var(--divider);margin:8px 20px}

/* ---------- 底部迷你条（Tv 无此控件，按 Ui 配色自绘） ---------- */
.mini{position:fixed;left:0;right:0;bottom:0;z-index:40;display:none;align-items:center;gap:12px;
  padding:10px 16px calc(10px + env(safe-area-inset-bottom));background:rgba(20,25,34,.96);
  border-top:1px solid var(--divider);backdrop-filter:blur(12px)}
.mini.on{display:flex}
.mini .cv{width:46px;height:46px;border-radius:8px;overflow:hidden;background:var(--bg3);flex:0 0 auto;
  display:grid;place-items:center;font-weight:700;color:#3C4A63}
.mini .cv img{width:100%;height:100%;object-fit:cover;display:block}
.mini .col{flex:1;min-width:0;text-align:left}
.mini .t1{font-size:14px;font-weight:700;color:var(--text);white-space:nowrap;overflow:hidden;text-overflow:ellipsis}
.mini .t2{font-size:11px;color:var(--dim);white-space:nowrap;overflow:hidden;text-overflow:ellipsis}
.mini .mb{width:40px;height:40px;border-radius:50%;background:var(--bg3);display:grid;place-items:center;flex:0 0 auto}
.mini .mb svg{width:18px;height:18px;fill:var(--text)}
.mini .mb.main{background:var(--amber)}
.mini .mb.main svg{fill:var(--bg)}

/* ---------- 操作表 ---------- */
.sheet{position:fixed;inset:0;z-index:60;background:rgba(0,0,0,.6);display:none;align-items:flex-end;justify-content:center}
.sheet.on{display:flex}
.sheet-body{width:100%;max-width:560px;background:var(--bg2);border-radius:18px 18px 0 0;
  padding:12px 12px calc(14px + env(safe-area-inset-bottom));display:flex;flex-direction:column;gap:8px}
.sheet-title{text-align:center;color:var(--dim);font-size:13px;padding:8px 0 4px;
  white-space:nowrap;overflow:hidden;text-overflow:ellipsis}
.sheet-item{border-radius:12px;padding:14px;background:var(--bg3);color:var(--text);font-weight:600;text-align:center}
.sheet-item:active{background:var(--focus);box-shadow:inset 0 0 0 2px var(--amber)}
.sheet-item.danger{background:#3A1E24;color:#FF9DB0}
.sheet-item.danger:active{box-shadow:inset 0 0 0 2px var(--red)}

/* ---------- 内容源卡片 ---------- */
.panel{background:var(--bg2);border-radius:14px;padding:14px;margin:0 24px 12px}
.panel .pt{font-size:16px;font-weight:700;margin-bottom:10px;color:var(--text)}
.panel .rr{display:flex;gap:8px;flex-wrap:wrap}
.search-group{display:flex;align-items:center;gap:10px;margin:18px 0 10px;padding:0 4px 8px;border-bottom:1px solid var(--divider)}
.search-group-name{flex:1;min-width:0;font-size:16px;font-weight:700;color:var(--text);overflow:hidden;text-overflow:ellipsis;white-space:nowrap}
.search-group-count{font-size:12px;color:var(--dim)}
.search-group-only{color:var(--amber);min-height:36px;padding:6px 12px}
.res{display:flex;padding:12px;border-radius:12px;background:var(--bg3);margin-bottom:8px;gap:12px}
.res .cv{width:52px;height:72px;border-radius:8px;overflow:hidden;background:var(--bg2);flex:0 0 auto}
.res .cv img{width:100%;height:100%;object-fit:cover;display:block}
.res .col{flex:1;min-width:0}
.res .t1{font-size:15px;font-weight:700;color:var(--text)}
.res .t2{margin-top:4px;font-size:12.5px;color:var(--dim);white-space:nowrap;overflow:hidden;text-overflow:ellipsis}
.res .rr{margin-top:8px}
pre{white-space:pre-wrap;word-break:break-all;font-size:11px;color:var(--dim);margin:8px 0 0;max-height:220px;overflow:auto}
.tag{display:inline-block;font-size:11px;padding:1px 7px;border-radius:99px;background:var(--bg2);color:var(--dim);margin-right:6px}
.tag.ok{color:var(--teal)}.tag.warn{color:var(--amber)}
</style>
</head>
<body>
<div id="app">
  <nav class="nav">
    <div class="nav-brand">拾音</div>
    <div class="nav-sub"><span class="nav-badge">TV</span></div>
    <button class="nav-search" id="nav-search" title="搜索">🔍</button>
    <div class="nav-gap"></div>
    <button class="nav-item on" data-tab="find"><span class="ico">⌂</span><span class="lbl">首页</span></button>
    <button class="nav-item" data-tab="shelf"><span class="ico">▥</span><span class="lbl">书架</span></button>
    <button class="nav-item" data-tab="mine"><span class="ico">⚙</span><span class="lbl">我的</span></button>
    <div class="nav-fill"></div>
    <div class="nav-hint">OK 确认<br>← → 移动<br>BACK 返回</div>
  </nav>

  <main class="content" id="content">

    <!-- ===== 书架 ===== -->
    <section class="page" id="pg-shelf">
      <div class="ph"><h1>书架</h1><p>点按打开 · 长按管理</p></div>
      <div id="shelf-recent"></div>
      <div id="shelf-main"></div>
      <div style="height:110px"></div>
    </section>

    <!-- ===== 首页（内容源） ===== -->
    <section class="page on" id="pg-find">
      <div class="ph"><h1>首页</h1><p>订阅源 · 搜索 · 导入曲库</p></div>
      <div class="st"><i></i><b>搜索 · 导入</b></div>
      <div class="sbox">
        <select id="src" class="inp" style="min-width:110px"><option value="">全部源</option></select>
        <input id="kw" class="inp" style="flex:1" placeholder="书名 / 作者">
        <button id="btn" class="btn sm pri">搜索</button>
      </div>
      <div id="out" style="padding:14px 24px 0"></div>
      <div id="recommendations"></div>
      <div class="st"><i></i><b>订阅源</b></div>
      <div class="panel">
        <div class="rr">
          <input id="suburl" class="inp" style="flex:1;min-width:150px" placeholder="sources.json 地址">
          <button id="addsub" class="btn sm">添加</button>
          <button id="refreshall" class="btn sm">刷新全部</button>
        </div>
        <div id="sublist" style="margin-top:10px"></div>
      </div>
      <div style="height:40px"></div>
    </section>

    <!-- ===== 我的（设备） ===== -->
    <section class="page" id="pg-mine">
      <div class="ph"><h1>我的</h1><p>播放设备与播放设置</p></div>
      <div class="st"><i></i><b>播放设备</b></div>
      <div id="devbox"></div>
      <div class="st"><i></i><b>关于</b></div>
      <div class="row flat" style="padding:12px 22px">
        <div class="col" style="margin-left:0">
          <div class="t1">拾音TV · Songloft 插件版</div>
          <div class="t3">界面复刻 luopos/shiyin TV 端 · 声音由小爱音箱输出</div>
        </div>
      </div>
      <div style="height:40px"></div>
    </section>

    <!-- ===== 详情 ===== -->
    <section class="page" id="pg-book">
      <div class="dt-head">
        <span class="b">拾音TV</span><span class="s">详情</span>
        <span class="g"></span>
        <span class="h">点按章节开始播放</span>
      </div>
      <div class="dt-body">
        <div class="dt-l">
          <div class="info">
            <div class="big" id="bk-cover"><span>书</span></div>
            <div class="meta">
              <div class="ti" id="bk-name">—</div>
              <div class="wh" id="bk-who"></div>
              <div class="stt" id="bk-status"></div>
              <div class="src" id="bk-src"></div>
            </div>
          </div>
          <div class="desc">
            <div class="lb">简介</div>
            <div class="tx" id="bk-desc"></div>
          </div>
          <div style="display:flex;gap:10px;padding:12px 10px 0">
            <button class="btn pri" id="bk-play" style="flex:1">继续播放</button>
            <button class="btn" id="bk-menu">管理</button>
          </div>
        </div>
        <div class="dt-r">
          <div class="dh"><i></i><b>目录</b><em id="bk-count"></em></div>
          <div class="dlist" id="bk-eps"></div>
        </div>
      </div>
      <div style="height:40px"></div>
    </section>

    <!-- ===== 播放 ===== -->
    <section class="page" id="pg-play">
      <div class="pl-head">
        <span class="b">拾音TV</span><span class="s">播放</span>
        <span class="g"></span>
        <span class="h">上一集 / 下一集 切集</span>
      </div>
      <div class="pl-body">
        <div class="pl-l">
          <div class="pl-cv" id="pl-cover"><span>听</span></div>
          <div class="pl-ti" id="pl-title">—</div>
          <div class="pl-ch" id="pl-ch"></div>
          <div class="pl-stt" id="pl-sub"></div>
          <div class="pl-ft" id="pl-foot"></div>
        </div>
        <div class="pl-r">
          <div class="prog">
            <span class="t" id="pl-cur">00:00</span>
            <span class="bar"><i id="pl-bar-i"></i></span>
            <span class="t r" id="pl-dur">00:00</span>
          </div>
          <div class="ctrls">
            <button class="cb" id="pl-prev"><svg viewBox="0 0 24 24"><path d="M6 5h2v14H6zM19 5v14L9 12z"/></svg></button>
            <button class="cb main" id="pl-toggle"><svg id="pl-toggle-icon" viewBox="0 0 24 24"><path d="M8 5v14l11-7z"/></svg></button>
            <button class="cb" id="pl-next"><svg viewBox="0 0 24 24"><path d="M16 5h2v14h-2zM5 5v14l10-7z"/></svg></button>
          </div>
          <div class="pl-tip">听书是电台类型，不支持拖动进度，请用上一集 / 下一集或选集。</div>
          <div class="pl-x">
            <label class="pill" id="pill-speed">倍速
              <select id="pl-speed">
                <option value="0.75">0.75x</option><option value="1" selected>1.0x</option>
                <option value="1.25">1.25x</option><option value="1.5">1.5x</option><option value="2">2.0x</option>
              </select>
            </label>
            <label class="pill" id="pill-auto"><input id="pl-auto" type="checkbox" checked> 自动连播</label>
          </div>
          <div class="vol">
            <svg viewBox="0 0 24 24"><path d="M4 9v6h4l5 5V4L8 9H4z"/></svg>
            <input id="pl-vol" type="range" min="0" max="100" value="22">
            <span id="pl-vol-v" style="font-size:12px;color:var(--dim);width:28px;text-align:right">22</span>
          </div>
          <div class="near">
            <div class="hh"><span>附近章节</span><span class="g"></span>
              <button id="pl-back">‹ 返回详情</button></div>
            <div class="nlist" id="pl-near"></div>
          </div>
        </div>
      </div>
      <div style="height:40px"></div>
    </section>

  </main>
</div>

<div id="sheet" class="sheet">
  <div class="sheet-body">
    <div class="sheet-title" id="sheet-title">书籍</div>
    <button id="rm-shelf" class="sheet-item">从书架移除（保留音频）</button>
    <button id="rm-all" class="sheet-item danger">删除书籍和音频</button>
    <button id="rm-cancel" class="sheet-item">取消</button>
  </div>
</div>

<div id="mini" class="mini">
  <div class="cv" id="mini-cover"><span>听</span></div>
  <div class="col" id="mini-open">
    <div class="t1" id="mini-title">—</div>
    <div class="t2" id="mini-sub"></div>
  </div>
  <button class="mb main" id="mini-toggle"><svg id="mini-toggle-icon" viewBox="0 0 24 24"><path d="M8 5v14l11-7z"/></svg></button>
  <button class="mb" id="mini-next"><svg viewBox="0 0 24 24"><path d="M16 5h2v14h-2zM5 5v14l10-7z"/></svg></button>
</div>

<script>
var base='/api/v1/jsplugin/shiyin';
var PB=base+'/api/player';
var pBooks=[],pState=null,pEps={},pCovers={},pCurBook=0,pAuto=true,pBusy=false,pPage='find',pTab='find';

function esc(s){return String(s==null?'':s).replace(/[&<>"]/g,function(c){return {'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;'}[c]})}
function fmtTime(ts){if(!ts)return '从未';var a=Date.now()-ts;if(a<0)return '刚刚';var m=Math.floor(a/60000);if(m<1)return '刚刚';if(m<60)return m+'分钟前';var h=Math.floor(m/60);if(h<24)return h+'小时前';return Math.floor(h/24)+'天前'}
function pTime(s){s=Number(s)||0;var m=Math.floor(s/60),x=Math.floor(s%60);return ('0'+m).slice(-2)+':'+('0'+x).slice(-2)}
function el(t,c){var e=document.createElement(t);if(c)e.className=c;return e}
var coverTTL=${COVER_TTL},coverDB,coverPending=new Map();
function openCovers(){
  if(!coverDB)coverDB=new Promise(function(resolve){
    try{
      var req=indexedDB.open('shiyin-covers-v1',1);
      req.onupgradeneeded=function(){req.result.createObjectStore('images').createIndex('until','until')};
      req.onsuccess=function(){resolve(req.result)};
      req.onerror=req.onblocked=function(){resolve(null)};
    }catch(e){resolve(null)}
  });
  return coverDB;
}
async function coverStore(key,value){
  var db=await openCovers();
  if(!db)return;
  var write=value!==undefined;
  return new Promise(function(resolve){
    try{
      var tx=db.transaction('images',write?'readwrite':'readonly'),store=tx.objectStore('images');
      tx.onabort=tx.onerror=function(){resolve()};
      if(!write){var read=store.get(key);read.onsuccess=function(){resolve(read.result)};return}
      tx.oncomplete=function(){resolve()};
      if(!value){store.delete(key);return}
      store.put(value,key);
      var count=store.count();
      count.onsuccess=function(){
        var extra=count.result-256;
        store.index('until').openKeyCursor().onsuccess=function(e){
          var cursor=e.target.result;
          if(cursor&&(cursor.key<=Date.now()||extra>0)){store.delete(cursor.primaryKey);extra--;cursor.continue()}
        };
      };
    }catch(e){resolve()}
  });
}
async function cachedCover(key,download){
  if(coverPending.has(key))return coverPending.get(key);
  var task=(async function(){
    var saved=await coverStore(key),now=Date.now();
    if(saved&&saved.until>now&&saved.until<=now+coverTTL)return saved;
    var entry=await download();
    if(entry&&entry.until>Date.now()&&coverPending.get(key)===task)await coverStore(key,entry);
    return entry;
  })();
  coverPending.set(key,task);
  try{return await task}finally{if(coverPending.get(key)===task)coverPending.delete(key)}
}
async function remoteCover(img,url){
  if(typeof indexedDB==='undefined'||!/^https?:/i.test(url)){img.src=url;return}
  try{
    var key='url:'+url;
    var entry=await cachedCover(key,async function(){
      var r=await fetch(url,{referrerPolicy:'no-referrer',cache:'no-store',credentials:'omit'});
      if(!r.ok)throw Error('HTTP '+r.status);
      var blob=await r.blob();
      if(!blob.size||blob.size>8388608||blob.type.indexOf('image/')!==0)throw Error('invalid cover');
      return {image:blob,until:Date.now()+coverTTL};
    });
    var local=URL.createObjectURL(entry.image);
    img.onload=function(){URL.revokeObjectURL(local)};
    img.addEventListener('error',function(){URL.revokeObjectURL(local);coverStore(key,null)},{once:true});
    img.src=local;
  }catch(e){img.src=url}
}
async function playerCover(key,query){
  if(pCovers[key]&&pCovers[key].until>Date.now())return pCovers[key].image;
  try{
    var entry=await cachedCover(key,async function(){
      var start=Date.now(),r=await fetch(PB+'/cover?'+query,{cache:'no-store'}),d=await r.json();
      if(d.ok&&d.data_url)return {image:d.data_url,until:start+Math.min(coverTTL,Number(d.ttl_ms)||0)};
    });
    if(entry){
      if(Object.keys(pCovers).length>=64)pCovers={};
      pCovers[key]=entry;
      return entry.image;
    }
  }catch(e){}
  return '';
}
function coverOf(pid){return playerCover('p'+pid,'playlist_id='+pid)}
function coverOfSong(sid){return playerCover('s'+sid,'song_id='+sid)}
async function pGet(path){var r=await fetch(PB+path);var d;try{d=await r.json()}catch(e){throw new Error('HTTP '+r.status+' 非 JSON')}if(!r.ok||!d.ok)throw new Error(d.error||('HTTP '+r.status));return d}
async function pPost(path,body){var r=await fetch(PB+path,{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify(body||{})});var d;try{d=await r.json()}catch(e){throw new Error('HTTP '+r.status+' 非 JSON')}if(!r.ok||!d.ok)throw new Error(d.error||('HTTP '+r.status));return d}

function setToggle(node,playing){if(!node)return;node.innerHTML=playing?'<path d="M6 5h4v14H6zM14 5h4v14h-4z"/>':'<path d="M8 5v14l11-7z"/>'}

/* ---------- 页面切换 ---------- */
function showPage(p){
  pPage=p;
  var ks=['shelf','find','mine','book','play'];
  for(var i=0;i<ks.length;i++){var e=document.getElementById('pg-'+ks[i]);if(e)e.className='page'+(ks[i]===p?' on':'')}
  var mini=document.getElementById('mini');
  mini.className='mini'+((p==='play'||!pState||!((pState.current_song||{}).title||pState.playlist_name))?'':' on');
  document.getElementById('content').scrollTop=0;
}
function setTab(k){
  pTab=k;
  var ns=document.querySelectorAll('.nav-item');
  for(var i=0;i<ns.length;i++)ns[i].className='nav-item'+(ns[i].getAttribute('data-tab')===k?' on':'');
  if(k==='shelf')showPage('shelf');
  else if(k==='find'){showPage('find');loadSubs()}
  else showPage('mine');
}
var _ns=document.querySelectorAll('.nav-item');
for(var _i=0;_i<_ns.length;_i++){(function(n){n.onclick=function(){setTab(n.getAttribute('data-tab'))}})(_ns[_i])}
document.getElementById('nav-search').onclick=function(){setTab('find');setTimeout(function(){var k=document.getElementById('kw');if(k)k.focus()},60)};

/* ---------- 书架 ---------- */
function bookCard(b){
  var ep=b.progress&&b.progress.song_index!=null?Number(b.progress.song_index)+1:0;
  var n=document.createElement('button');n.className='card';n.setAttribute('data-id',b.id);
  n.innerHTML='<div class="cv" id="bc-'+b.id+'"><span>'+esc((b.name||'?').slice(0,1))+'</span></div>'+
    '<div class="tt">'+esc(b.name)+'</div>'+
    '<div class="ss">'+b.song_count+' 集'+(ep?' · 第'+ep+'集':'')+'</div>';
  n.onclick=function(){openBook(Number(b.id))};
  bindLong(n,b);
  coverOf(b.id).then(function(u){if(u){var t=document.getElementById('bc-'+b.id);if(t)t.innerHTML='<img src="'+u+'">'}});
  return n;
}
function bookRow(b,sub){
  var n=document.createElement('button');n.className='row';n.setAttribute('data-id',b.id);
  var ep=b.progress&&b.progress.song_index!=null?Number(b.progress.song_index)+1:0;
  var t3=sub||((b.song_count||0)+' 集'+(ep?' · 听到第'+ep+'集':''));
  n.innerHTML='<div class="cv" id="rc-'+b.id+'"><span>'+esc((b.name||'?').slice(0,1))+'</span></div>'+
    '<div class="col"><div class="t1">'+esc(b.name)+'</div>'+
    '<div class="t2">'+(b.description?esc(b.description.slice(0,28)):'听书')+'</div>'+
    '<div class="t3">'+esc(t3)+'</div></div><div class="arr">›</div>';
  n.onclick=function(){openBook(Number(b.id))};
  bindLong(n,b);
  coverOf(b.id).then(function(u){if(u){var t=document.getElementById('rc-'+b.id);if(t)t.innerHTML='<img src="'+u+'">'}});
  return n;
}
function bindLong(node,b){
  var timer=null;
  function cancel(){if(timer){clearTimeout(timer);timer=null}}
  node.addEventListener('touchstart',function(){cancel();timer=setTimeout(function(){timer=null;openSheet(b.id,b.name)},650)},{passive:true});
  node.addEventListener('touchend',cancel);
  node.addEventListener('touchmove',cancel);
  node.addEventListener('touchcancel',cancel);
  node.addEventListener('contextmenu',function(ev){ev.preventDefault();openSheet(b.id,b.name)});
}
function sectionTitle(box,title,extra){
  var d=el('div','st');
  d.innerHTML='<i></i><b>'+esc(title)+'</b>'+(extra?'<em>'+esc(extra)+'</em>':'');
  box.appendChild(d);
  return d;
}
function renderShelf(){
  var recentBox=document.getElementById('shelf-recent');
  var mainBox=document.getElementById('shelf-main');
  recentBox.innerHTML='';mainBox.innerHTML='';
  if(!pBooks.length){
    mainBox.innerHTML='<div class="empty">书架还是空的<br>到「首页」搜索并导入一本听书</div>';
    return;
  }
  var playingPid=pState&&Number(pState.playlist_id)>0?Number(pState.playlist_id):0;
  var recent=[];
  for(var i=0;i<pBooks.length;i++){
    if(pBooks[i].progress&&pBooks[i].progress.song_index!=null)recent.push(pBooks[i]);
  }
  if(recent.length){
    sectionTitle(recentBox,'继续收听');
    for(var r=0;r<recent.length;r++)recentBox.appendChild(bookRow(recent[r]));
  }
  sectionTitle(mainBox,'我的书架',pBooks.length+' 本');
  var grid=el('div','cards wrap');
  grid.style.padding='0 18px 4px';
  for(var j=0;j<pBooks.length;j++)grid.appendChild(bookCard(pBooks[j]));
  mainBox.appendChild(grid);
}

/* ---------- 详情 ---------- */
async function openBook(pid){
  pCurBook=pid;
  var b=null;for(var i=0;i<pBooks.length;i++)if(pBooks[i].id===pid)b=pBooks[i];
  showPage('book');
  var nm=b?b.name:'';
  document.getElementById('bk-name').textContent=nm||'书籍';
  document.getElementById('bk-who').textContent=b?(b.description?b.description.slice(0,40):'听书 · 共 '+b.song_count+' 集'):'';
  var ep=b&&b.progress&&b.progress.song_index!=null?Number(b.progress.song_index)+1:0;
  document.getElementById('bk-status').textContent=b?((b.song_count||0)+' 集'+(ep?' · 听到第 '+ep+' 集':'')):'';
  document.getElementById('bk-src').textContent='本地曲库';
  document.getElementById('bk-desc').className='tx';
  document.getElementById('bk-desc').textContent=b?(b.description||'暂无简介'):'';
  document.getElementById('bk-count').textContent=b?('共 '+b.song_count+' 集'):'';
  var cv=document.getElementById('bk-cover');
  cv.innerHTML='<span>'+esc((nm||'书').slice(0,1))+'</span>';
  coverOf(pid).then(function(u){if(u)cv.innerHTML='<img src="'+u+'">'});
  var list=document.getElementById('bk-eps');
  list.innerHTML='<div class="loading">正在载入目录…</div>';
  try{
    if(!pEps[pid]){var d=await pGet('/episodes?playlist_id='+pid+'&page=1&size=300');pEps[pid]=d.episodes||[]}
    renderEps(pid);
  }catch(e){list.innerHTML='<div class="empty">加载失败：'+esc(e.message)+'</div>'}
}
document.getElementById('bk-desc').onclick=function(){this.className=this.className==='tx open'?'tx':'tx open'};

function renderEps(pid){
  var list=document.getElementById('bk-eps'),eps=pEps[pid]||[];
  var curPid=pState&&Number(pState.playlist_id)===pid?Number(pState.current_index||0):-1;
  var h='';
  for(var i=0;i<eps.length;i++){
    var e=eps[i];
    h+='<button class="ep'+(i===curPid?' cur':'')+'" data-i="'+i+'" data-s="'+e.id+'">'+
       '<span class="no">'+('00'+(i+1)).slice(-2)+'</span>'+
       '<span class="tt">'+esc(e.shortTitle||e.title)+'</span>'+
       '<span class="du">'+(e.duration?pTime(e.duration):'')+'</span></button>';
  }
  list.innerHTML=h||'<div class="empty">没有章节</div>';
  var rows=list.querySelectorAll('.ep');
  for(var j=0;j<rows.length;j++)rows[j].onclick=function(){playEp(pid,Number(this.getAttribute('data-i')),Number(this.getAttribute('data-s')))};
}

async function playEp(pid,idx,sid){
  if(!confirm('从第 '+(idx+1)+' 集开始播放？会在小爱音箱上出声'))return;
  await ctl('play_episode',{playlist_id:pid,index:idx,song_id:sid});
}
async function ctl(action,extra){
  if(pBusy)return;pBusy=true;
  try{var d=await pPost('/control',Object.assign({action:action},extra||{}));if(!d.ok)alert('操作失败：'+(d.error||'未知'));setTimeout(loadPlayer,350)}
  catch(e){alert('操作失败：'+e.message)}
  finally{pBusy=false}
}

/* ---------- 播放页 ---------- */
async function renderNear(){
  var box=document.getElementById('pl-near');
  var pid=pState?Number(pState.playlist_id):0;
  if(pid>0&&!pEps[pid]){
    box.innerHTML='<div class="loading" style="padding:14px 0;font-size:13px">载入目录…</div>';
    try{var d=await pGet('/episodes?playlist_id='+pid+'&page=1&size=300');pEps[pid]=d.episodes||[]}catch(e){}
  }
  var eps=pEps[pid]||[];
  if(!eps.length){box.innerHTML='<div class="empty" style="padding:16px 0;font-size:13px">当前不是书架里的书</div>';return}
  var cur=Number(pState.current_index||0);
  var from=Math.max(0,cur-3),to=Math.min(eps.length,cur+8);
  var h='';
  for(var i=from;i<to;i++){
    h+='<button class="ep'+(i===cur?' cur':'')+'" data-i="'+i+'" data-s="'+eps[i].id+'">'+
       '<span class="no">'+('00'+(i+1)).slice(-2)+'</span>'+
       '<span class="tt">'+esc(eps[i].shortTitle||eps[i].title)+'</span></button>';
  }
  box.innerHTML=h;
  var rows=box.querySelectorAll('.ep');
  for(var j=0;j<rows.length;j++)rows[j].onclick=function(){playEp(pid,Number(this.getAttribute('data-i')),Number(this.getAttribute('data-s')))};
}

async function loadPlayer(){
  try{
    var d=await pGet('/bootstrap');
    pBooks=d.books||[];pState=d.state||null;pAuto=!!d.autoplay;
    var dev=d.device||{},s=pState||{},cur=s.current_song||{};
    var has=!!(cur.title||s.playlist_name);
    var mini=document.getElementById('mini');
    mini.className='mini'+((has&&pPage!=='play')?' on':'');
    if(has){
      document.getElementById('mini-title').textContent=cur.title||'—';
      document.getElementById('mini-sub').textContent=(cur.artist||'')+(s.playlist_name?' · '+s.playlist_name:'');
      setToggle(document.getElementById('mini-toggle-icon'),!!s.is_playing);
    }
    document.getElementById('pl-title').textContent=cur.title||'—';
    document.getElementById('pl-ch').textContent=(s.playlist_name||'');
    document.getElementById('pl-sub').textContent=(cur.artist||'')||'—';
    document.getElementById('pl-foot').textContent=has?('播放模式 '+((s.play_mode||'')||'默认')+(pAuto?' · 自动连播开':' · 自动连播关')):'还没有播放内容';
    var pos=Number(s.position)||0,dur=Number(s.duration)||0;
    document.getElementById('pl-bar-i').style.width=(dur?Math.min(100,Math.round(pos/dur*100)):0)+'%';
    document.getElementById('pl-cur').textContent=pTime(pos);
    document.getElementById('pl-dur').textContent=pTime(dur);
    setToggle(document.getElementById('pl-toggle-icon'),!!s.is_playing);
    var vol=document.getElementById('pl-vol');
    if(document.activeElement!==vol){var v=(dev.volume!=null?dev.volume:s.volume);vol.value=v==null?0:v;document.getElementById('pl-vol-v').textContent=vol.value}
    document.getElementById('pl-auto').checked=pAuto;
    document.getElementById('pill-auto').className='pill'+(pAuto?' on':'');
    var pcover=document.getElementById('pl-cover');
    var mcover=document.getElementById('mini-cover');
    var apply=function(u){if(u){pcover.innerHTML='<img src="'+u+'">';mcover.innerHTML='<img src="'+u+'">'}};
    if(Number(s.playlist_id)>0)coverOf(Number(s.playlist_id)).then(apply);
    else if(cur.id)coverOfSong(Number(cur.id)).then(apply);
    renderShelf();
    if(pPage==='book')renderEps(pCurBook);
    if(pPage==='play')renderNear();
    renderDev(dev,s);
  }catch(e){
    document.getElementById('shelf-main').innerHTML='<div class="empty">播放器离线：'+esc(e.message)+'</div>';
  }
}

function renderDev(dev,s){
  var box=document.getElementById('devbox');
  if(!box)return;
  var nm=dev.alias||dev.name||'—';
  var on=dev.online?'在线':'离线';
  var vol=(dev.volume!=null?dev.volume:(s&&s.volume)||0);
  box.innerHTML=
    '<div class="row flat" style="padding:14px 22px"><div class="col" style="margin-left:0">'+
      '<div class="t1">'+esc(nm)+'</div>'+
      '<div class="t2">'+esc(on)+' · 音量 '+vol+'</div>'+
      '<div class="t3">account '+esc(dev.account_id||'—')+'</div>'+
    '</div><div class="arr">›</div></div>';
}

/* ---------- 移除 ---------- */
var pRemoveId=0,pRemoveName='';
function openSheet(pid,name){pRemoveId=pid;pRemoveName=name||'';document.getElementById('sheet-title').textContent=name?('《'+name+'》'):'书籍';document.getElementById('sheet').className='sheet on'}
function closeSheet(){document.getElementById('sheet').className='sheet'}
async function doRemove(mode){
  if(!pRemoveId)return;
  var pid=pRemoveId;
  var msg=(mode==='all')?('删除《'+pRemoveName+'》及其全部音频？不可恢复'):('从书架移除《'+pRemoveName+'》？音频会保留在曲库');
  if(!confirm(msg))return;
  try{
    var d=await pPost('/remove',{playlist_id:pid,mode:mode});
    if(!d.ok)throw new Error(d.error||'失败');
    closeSheet();
    pBooks=pBooks.filter(function(b){return b.id!==pid});
    delete pEps[pid];delete pCovers["p"+pid];coverPending.delete("p"+pid);await coverStore("p"+pid,null);
    setTab('shelf');renderShelf();loadPlayer();
  }catch(e){alert('移除失败：'+e.message)}
}
document.getElementById('bk-menu').onclick=function(){
  var b=null;for(var i=0;i<pBooks.length;i++)if(pBooks[i].id===pCurBook)b=pBooks[i];
  openSheet(pCurBook,b?b.name:'');
};
document.getElementById('rm-shelf').onclick=function(){doRemove('shelf')};
document.getElementById('rm-all').onclick=function(){doRemove('all')};
document.getElementById('rm-cancel').onclick=closeSheet;
document.getElementById('sheet').onclick=function(e){if(e.target===this)closeSheet()};

/* ---------- 播放控制绑定 ---------- */
document.getElementById('bk-play').onclick=function(){
  var eps=pEps[pCurBook]||[];
  if(!eps.length)return;
  var idx=0;
  if(pState&&Number(pState.playlist_id)===pCurBook)idx=Number(pState.current_index||0);
  playEp(pCurBook,idx,eps[idx].id);
};
document.getElementById('pl-back').onclick=function(){if(pCurBook)openBook(pCurBook);else setTab('shelf')};
document.getElementById('pl-down');
document.getElementById('mini-open').onclick=function(){showPage('play');renderNear()};
document.getElementById('mini-toggle').onclick=function(e){e.stopPropagation();ctl('toggle')};
document.getElementById('mini-next').onclick=function(e){e.stopPropagation();ctl('next')};
document.getElementById('pl-toggle').onclick=function(){ctl('toggle')};
document.getElementById('pl-prev').onclick=function(){ctl('previous')};
document.getElementById('pl-next').onclick=function(){ctl('next')};
document.getElementById('pl-speed').onchange=function(){ctl('speed',{speed:Number(this.value)});document.getElementById('pill-speed').className='pill on'};
document.getElementById('pl-vol').oninput=function(){document.getElementById('pl-vol-v').textContent=this.value};
document.getElementById('pl-vol').onchange=function(){ctl('volume',{volume:Number(this.value)})};
document.getElementById('pl-auto').onchange=function(){
  var v=this.checked;
  document.getElementById('pill-auto').className='pill'+(v?' on':'');
  fetch(PB+'/autoplay',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({enabled:v})})
    .then(function(r){return r.json()}).then(function(d){if(!d.ok)alert('设置失败：'+d.error)}).catch(function(e){alert(e.message)});
};

/* ==== 内容源：订阅 / 搜索 / 导入 ==== */
var out=document.getElementById('out');
var pSearchTimer=null,pSearchVal=0;
function searchProgStart(label){
  if(pSearchTimer){clearInterval(pSearchTimer);pSearchTimer=null}
  pSearchVal=0;
  out.innerHTML='<div class="searchprog">'+
    '<div class="sp-txt"><span class="sp-spin"></span><span class="sp-label" id="sp-label">'+esc(label)+'</span><span class="sp-pct" id="sp-pct">0%</span></div>'+
    '<div class="sp-bar"><div class="sp-fill" id="sp-fill"></div></div></div>';
  pSearchTimer=setInterval(function(){
    pSearchVal+=Math.max(0.5,(92-pSearchVal)*0.055);
    if(pSearchVal>92)pSearchVal=92;
    var v=Math.round(pSearchVal);
    var f=document.getElementById('sp-fill'),t=document.getElementById('sp-pct');
    if(f)f.style.width=v+'%';
    if(t)t.textContent=v+'%';
  },150);
}
function searchProgFinish(label){
  if(pSearchTimer){clearInterval(pSearchTimer);pSearchTimer=null}
  var f=document.getElementById('sp-fill'),t=document.getElementById('sp-pct'),l=document.getElementById('sp-label');
  if(f)f.style.width='100%';
  if(t)t.textContent='100%';
  if(l&&label)l.textContent=label;
}
async function loadSubs(){
  try{
    var r=await fetch(base+'/api/subscriptions');
    var d;
    try{d=await r.json()}catch(e){throw new Error('接口返回非 JSON（HTTP '+r.status+'）')}
    if(!r.ok||!d.ok)throw new Error('加载订阅失败：HTTP '+r.status+' '+(d.error||d.msg||''));
    var sel=document.getElementById('src');var cur=sel.value;
    sel.innerHTML='<option value="">全部源</option>';
    (d.sources||[]).forEach(function(s){var o=document.createElement('option');o.value=s.id;o.textContent=s.name+' ('+s.id+')'+(s.searchable?'':' [无搜索]');sel.appendChild(o)});
    sel.value=cur;
    var box=document.getElementById('sublist');box.innerHTML='';
    (d.subs||[]).forEach(function(s){
      var c=el('div','subrow');
      var isLx=/[.][j]s([?]|$)/i.test(s.url||'');
      c.innerHTML='<span class="badge '+(isLx?'lx':'json')+'">'+(isLx?'洛雪':'订阅')+'</span>'+
        '<div class="body"><div class="t1">'+esc(s.url)+'</div>'+
        '<div class="t2">'+(s.sources||0)+' 个源 · '+fmtTime(s.savedAt)+
        (s.stale?' · 待刷新':' · 已更新')+'</div></div>'+
        '<div class="acts"><button class="btn sm" data-act="refresh">刷新</button>'+
        '<button class="btn sm" data-act="del" style="background:#3A1E24;color:#FF9DB0">删除</button></div>';
      c.querySelector('[data-act=refresh]').onclick=async function(){await subAction('refresh',s.url);loadSubs()};
      c.querySelector('[data-act=del]').onclick=async function(){if(confirm('移除订阅 '+s.url+'?')){await subAction('remove',s.url);loadSubs()}};
      box.appendChild(c);
    });
    if(!(d.subs||[]).length)box.innerHTML='<div class="t3" style="font-size:13px;color:var(--dim2)">还没有订阅，先添加一个 sources.json 地址</div>';
  }catch(e){document.getElementById('sublist').innerHTML='<div class="t3" style="color:var(--red);font-size:13px">错误：'+esc(e.message)+'</div>'}
}
async function subAction(action,url){
  try{await fetch(base+'/api/subscriptions',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({action:action,url:url})})}catch(e){alert(e.message)}
}
document.getElementById('addsub').onclick=async function(){
  var u=document.getElementById('suburl').value.trim();if(!u)return;
  this.disabled=true;await subAction('add',u);this.disabled=false;
  document.getElementById('suburl').value='';loadSubs();
};
document.getElementById('refreshall').onclick=async function(){this.disabled=true;await subAction('refresh','');this.disabled=false;loadSubs()};
document.getElementById('btn').onclick=doSearch;
document.getElementById('kw').onkeydown=function(e){if(e.key==='Enter')doSearch()};
async function doSearch(){
  var kw=document.getElementById('kw').value.trim();if(!kw)return;
  var src=document.getElementById('src').value;
  searchProgStart(src?('正在搜索内容源 '+src+' …'):'正在搜索全部内容源 …');
  try{
    var u=base+'/api/search?kw='+encodeURIComponent(kw)+(src?'&source='+encodeURIComponent(src):'');
    var r=await fetch(u);var d=await r.json();
    if(!d.ok)throw new Error(d.error||'失败');
    searchProgFinish(d.items.length?('找到 '+d.items.length+' 条结果'):'搜索完成，没有结果');
    if(!d.items.length){
      setTimeout(function(){out.innerHTML='<div class="empty" style="padding:24px 0;font-size:14px">没有结果'+(d.errors?' · '+esc(d.errors.join('; ')):'')+'</div>'},320);
      return;
    }
    setTimeout(function(){ out.innerHTML='';
    var groups=Object.create(null), groupOrder=[];
    (d.items||[]).forEach(function(it){
      var key=String(it.source||src||'未知来源');
      if(!groups[key]){groups[key]=[];groupOrder.push(key)}
      groups[key].push(it);
    });
    groupOrder.forEach(function(sourceId){
      var heading=el('div','search-group');
      heading.innerHTML='<div class="search-group-name">'+esc(sourceId)+'</div><span class="search-group-count">'+groups[sourceId].length+' 本</span>'+
        (src===sourceId?'':'<button class="btn sm search-group-only" type="button">只看</button>');
      var only=heading.querySelector('.search-group-only');
      if(only)only.onclick=function(){document.getElementById('src').value=sourceId;doSearch()};
      out.appendChild(heading);
      groups[sourceId].forEach(function(it){
      var c=el('div','res');
      var cover=it.cover?'<div class="cv"><img referrerpolicy="no-referrer" onerror="this.remove()"></div>':'<div class="cv"></div>';
      var srcTag='';
      c.innerHTML=cover+'<div class="col"><div class="t1">'+srcTag+esc(it.title)+'</div>'+
        '<div class="t2">'+esc(it.author||'')+(it.narrator?' · 播讲 '+esc(it.narrator):'')+(it.songNum?' · 共 '+esc(it.songNum)+' 集':'')+'</div>'+
        '<div class="rr"><button class="btn sm" data-act="detail">查看章节</button>'+
        '<button class="btn sm pri" data-act="import">导入全本</button></div><div class="detail"></div></div>';
      if(it.cover)remoteCover(c.querySelector("img"),it.cover);
      c.querySelector('[data-act=detail]').onclick=function(){loadDetail(c,it.source||src,it.id)};
      c.querySelector('[data-act=import]').onclick=function(e){doImport(e.target,it.source||src,it.id,it.title)};
      out.appendChild(c);
      });
    });},320);
  }catch(e){
    if(pSearchTimer){clearInterval(pSearchTimer);pSearchTimer=null}
    out.innerHTML='<div class="empty" style="padding:24px 0;font-size:14px">错误：'+esc(e.message)+'</div>';
  }
}
async function loadDetail(card,src,id){
  var box=card.querySelector('.detail');box.innerHTML='<div class="t2">加载中…</div>';
  try{
    var r=await fetch(base+'/api/detail?source='+encodeURIComponent(src)+'&id='+encodeURIComponent(id));var d=await r.json();
    if(!d.ok)throw new Error(d.error||'失败');
    var chs=d.chapters||[];
    box.innerHTML='<div class="t2">共 '+chs.length+' 集'+(d.networkPaged?'（服务端分页）':'')+'</div><pre>'+
      chs.slice(0,30).map(function(c){return esc(c.title||c.id)+(c.paid?' [付费]':'')}).join('\\n')+(chs.length>30?'\\n…':'')+'</pre>';
  }catch(e){box.innerHTML='<div class="t2">错误：'+esc(e.message)+'</div>'}
}
async function doImport(btn,src,id,title){
  if(!confirm('把《'+title+'》全部章节导入曲库？'))return;
  btn.disabled=true;btn.textContent='导入中…';
  try{
    var r=await fetch(base+'/api/import',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({source:src,id:id})});
    var d=await r.json();if(!d.ok)throw new Error(d.error||'失败');
    btn.textContent='已导入 '+d.imported+' 集';btn.className='btn sm';loadSubs();
  }catch(e){btn.disabled=false;btn.textContent='重试导入';alert('导入失败：'+e.message)}
}

function cleanRecommendationTitle(raw){
  var s=String(raw||'').trim()
    .replace(/[【】\\[\\]（）(){}<>《》]/g,' ')
    .replace(/(?:[\\s·•|｜：:,-]*(?:全集|完结|全本|有声书|多人有声剧|精品|畅听|全网热播))+$/,'')
    .trim();
  var parts=s.split(/\\s*[|｜丨：:]\\s*/);
  var primary=parts.length?parts[0]:'';
  return primary.replace(/(?:高清|免费|正版|全集|完结|全本|爆款|精品|有声书|多人有声剧|有声小说|全网热播|强烈推荐|热播中|畅听|已完结|精选|主播|演播|作者|原著)/gi,' ')
    .replace(/\\s+/g,' ')
    .replace(/^[\\s:：,，、·•・-]+|[\\s:：,，、·•・-]+$/g,'').trim().slice(0,36);
}
function renderRecommendations(groups){
  var seen=Object.create(null), count=0, fragment=document.createDocumentFragment();
  groups.forEach(function(group){
    var list=el('div','panel');
    group.items.forEach(function(item){
      var title=cleanRecommendationTitle(item.title), key=title.toLowerCase();
      if(!key||seen[key])return;
      seen[key]=true;
      var button=el('button','row'), cover=el('span','cv'), col=el('span','col');
      cover.style.background='linear-gradient(140deg,#2b4c7e,#478f94)';
      cover.style.color='white';
      function fallback(){cover.textContent=title.slice(0,2)}
      if(item.cover&&item.cover.indexOf('https://')===0){
        var img=el('img');img.loading='lazy';img.alt='';img.referrerPolicy='no-referrer';
        img.onerror=fallback;cover.appendChild(img);remoteCover(img,item.cover);
      }else fallback();
      var text=el('div','t1');text.textContent=title;col.appendChild(text);
      if(item.author){var sub=el('div','t2');sub.textContent=item.author;col.appendChild(sub)}
      button.appendChild(cover);button.appendChild(col);
      button.onclick=function(){
        document.getElementById('kw').value=title;document.getElementById('src').value='';
        doSearch();document.getElementById('btn').focus();document.getElementById('content').scrollTop=0;
      };
      list.appendChild(button);count++;
    });
    if(!list.childElementCount)return;
    sectionTitle(fragment,group.label,'按书名搜索全部源');fragment.appendChild(list);
  });
  if(!count)return false;
  var box=document.getElementById('recommendations');box.innerHTML='';box.appendChild(fragment);
  return true;
}
async function loadRecommendations(){
  var key='shiyin-home-v1', cached=false;
  try{cached=renderRecommendations(JSON.parse(localStorage.getItem(key)||'[]'))}catch(e){}
  if(!cached)renderRecommendations([
    ['经典名著','三国演义','西游记','红楼梦','水浒传','茶馆','骆驼祥子'],
    ['悬疑推理','福尔摩斯探案集','盗墓笔记','鬼吹灯','无人生还','东方快车谋杀案'],
    ['历史人文','史记','资治通鉴','明朝那些事儿','上下五千年','曾国藩']
  ].map(function(group){return {label:group[0],items:group.slice(1).map(function(title){return {title:title}})}}));
  try{
    var r=await fetch(base+'/api/recommendations');
    if(!r.ok)return;
    var d=await r.json();
    if(d.ok&&renderRecommendations(d.sections))localStorage.setItem(key,JSON.stringify(d.sections));
  }catch(e){}
}
loadRecommendations();
setTab('find');
loadPlayer();
setInterval(function(){if(!document.hidden)loadPlayer()},5000);
</script>
</body>
</html>`
}


// ============ 生命周期 ============

globalThis.onInit = async function () {
  loadSubs()
  reloadSources()
  songloft.log.info('[shiyin] init, ' + SOURCES.length + ' sources from ' + SUBS.urls.length + ' subscriptions')
  // 后台刷新过期订阅(不阻塞启动)
  refreshStale().catch(function (e) { songloft.log.warn('[shiyin] refreshStale: ' + e.message) })
}

globalThis.onHTTPRequest = async function (req) {
  const path = (req.path || '/').replace(/\/+$/, '') || '/'
  try {
    if (path === '/' || path === '' || path === '/index.html') return html(200, pageIndex())
    if (path === '/stream') return await handleStream(req)
    if (path === '/api/search/topone' && req.method === 'POST') return await handleTopOne(req)
    if (path === '/api/search') return await handleSearch(req)
    if (path === '/api/detail') return await handleDetail(req)
    if (path === '/api/import') return await handleImport(req)
    if (path === '/api/subscriptions') return await handleSubscriptions(req)
    if (path === '/api/sources') return json(200, { ok: true, count: SOURCES.length,
      sources: SOURCES.map(function (s) { return { id: sourceId(s.spec), name: sourceName(s.spec), desc: s.spec.desc || '' } }) })
    if (path === '/api/base') return json(200, { ok: true, base: await resolvePublicBase() })
    if (path === '/api/recommendations') {
      // 首页推荐与已安装音源完全独立，从平台聚合接口实时抓取；同源代理规避跨域。
      const API = 'https://stock99.kdns.fr/shiyin/api/'
      const settled = await Promise.allSettled([
        getJSON(API + 'lrts/home', 11000),
        getJSON(API + 'tingyou/home', 11000)
      ])
      const sections = []
      settled.forEach(function (r) {
        if (r.status !== 'fulfilled') return
        const d = r.value
        const push = function (label, items) {
          if (!Array.isArray(items) || !items.length) return
          const books = items.filter(function (it) { return it && typeof it.title === 'string' && it.title.trim() })
            .slice(0, 8).map(function (it) {
              return { title: it.title, cover: String(it.cover || ''), author: String(it.author || '') }
            })
          if (books.length) sections.push({ label: label || '推荐精选', items: books })
        }
        if (d && Array.isArray(d.sections)) {
          d.sections.forEach(function (s) { push(s && s.label, s && s.items) })
        }
        if (d && Array.isArray(d.items)) push('推荐精选', d.items)
      })
      return json(200, { ok: true, sections: sections })
    }
    if (path === '/api/player/bootstrap' && req.method === 'GET') return await handlePlayerBootstrap(req)
    if (path === '/api/player/books' && req.method === 'GET') return await handlePlayerBooks(req)
    if (path === '/api/player/episodes' && req.method === 'GET') return await handlePlayerEpisodes(req)
    if (path === '/api/player/control' && req.method === 'POST') return await handlePlayerControl(req)
    if (path === '/api/player/autoplay' && req.method === 'POST') return await handlePlayerAutoplay(req)
    if (path === '/api/player/cover' && req.method === 'GET') return await handlePlayerCover(req)
    if (path === '/api/player/remove' && req.method === 'POST') return await handlePlayerRemove(req)
    return json(404, { error: 'not found: ' + path })
  } catch (e) {
    songloft.log.error('[shiyin] ' + path + ' 异常: ' + (e && e.message))
    return json(500, { error: (e && e.message) || 'internal error' })
  }
}
