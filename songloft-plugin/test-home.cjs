const assert = require('node:assert/strict')
const fs = require('node:fs')
const vm = require('node:vm')
const backend = { songloft: { log: console } }
vm.runInNewContext(fs.readFileSync('src/main.js', 'utf8'), backend)
const html = backend.pageIndex()
const script = html.split('<script>')[1].split('</script>')[0]
new vm.Script(script)
if (process.argv.includes('--sync')) fs.writeFileSync('static/index.html', html)
assert.equal(fs.readFileSync('static/index.html','utf8').replaceAll('\r\n','\n'), html)
assert.ok(require('./plugin.json').publicPaths.includes('/api/recommendations'))
const route = '/api/recommendations'
const cover = 'https://example.org/cover.jpg'
let offline = false
backend.fetch = async url => {
  if (offline) throw Error('offline')
  const data = url.endsWith('/lrts/home')
    ? { sections: [{ label: '分类一', items: [{ title: '书名一|全集', cover }, { title: '书名二' }] }] }
    : { items: [{ title: '书名二' }, { title: '测试 Stories |演播' }] }
  return { ok: true, text: async () => JSON.stringify(data) }
}
function element() {
  return { style: {}, children: [], appendChild(child) { this.children.push(child) },
    get childElementCount() { return this.children.length }, set innerHTML(value) { this.children = [] }, focus() {} }
}
const ids = {}, storage = new Map()
let searched
const page = {
  document: { createElement: element, createDocumentFragment: element, getElementById: id => ids[id] ||= element() },
  localStorage: { getItem: key => storage.get(key), setItem: (key, val) => storage.set(key, val) },
  doSearch() { searched = [ids.kw.value, ids.src.value] },
  fetch: async url => {
    assert.equal(url, '/api/v1/jsplugin/shiyin' + route)
    const result = await backend.onHTTPRequest({ path: route, method: 'GET' })
    return { ok: result.statusCode === 200, json: async () => JSON.parse(result.body) }
  }
}
vm.runInNewContext(script.slice(0,script.indexOf('async function pGet')) +
  script.slice(script.indexOf('function sectionTitle'),script.indexOf('function renderShelf')) +
  script.slice(script.indexOf('function cleanRecommendationTitle'),script.indexOf('loadRecommendations();')), page)
function rows() {
  return ids.recommendations.children[0].children.filter(el => el.className === 'panel').flatMap(el => el.children)
}
async function run() {
  await page.loadRecommendations()
  assert.equal(rows().length,3)
  assert.equal(rows()[0].children[0].children[0].src,cover)
  rows()[0].onclick()
  assert.deepEqual(searched,['书名一',''])
  rows()[2].onclick()
  assert.deepEqual(searched,['测试 Stories',''])
  offline = true
  await page.loadRecommendations()
  assert.equal(rows().length,3)
  storage.clear()
  await page.loadRecommendations()
  assert.ok(rows().length > 3)
  console.log('PASS page sync, platform proxy, individual covers, deduplication, search and offline fallback')
}
run().catch(error => { console.error(error); process.exitCode = 1 })
