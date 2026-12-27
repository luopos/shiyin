const assert = require('node:assert/strict')
const fs = require('node:fs')
const vm = require('node:vm')
const { indexedDB } = require('fake-indexeddb')
const source = fs.readFileSync('src/main.js', 'utf8')
const storage = new Map()
const day = 86400000
let now = Date.now(), hostHits = 0, webHits = 0, apiHits = 0
const clock = { now: () => now }
function startHost() {
  const host = { Date: clock, btoa, songloft: { storage, log: console, plugin: {
    getHostUrl: () => 'https://example.org', getToken: () => ''
  } }, fetch: async () => {
    hostHits++
    return { ok: true, arrayBuffer: async () => Uint8Array.of(1, 2, 3).buffer }
  } }
  vm.runInNewContext(source, host)
  return host
}
let host = startHost()
function reload() {
  const page = { Date: clock, URL, indexedDB, fetch: async url => {
    if (url.startsWith('https://')) {
      webHits++
      return { ok: true, blob: async () => new Blob(['fixture'], {type:'image/png'}) }
    }
    apiHits++
    const response = await host.handlePlayerCover({ query: url.split('?')[1] })
    return { json: async () => JSON.parse(response.body) }
  } }
  const script = host.pageIndex().split('<script>')[1].split('async function pGet')[0]
  vm.runInNewContext(script, page)
  return page
}
async function load(page) {
  const img = { addEventListener() {} }
  await page.remoteCover(img, 'https://example.org/a.png')
  assert.match(img.src, /^blob:/)
  img.onload()
  assert.match(await page.coverOf(1), /^data:image/)
}
async function run() {
  const page = reload()
  await Promise.all([load(page), load(page)])
  assert.deepEqual([webHits, apiHits, hostHits], [1,1,1])
  now += 6 * day
  host = startHost()
  await load(reload())
  assert.deepEqual([webHits, apiHits, hostHits], [1,1,1])
  await page.coverStore('p1', null)
  await load(reload())
  assert.deepEqual([webHits, apiHits, hostHits], [1,2,1])
  now += day
  await load(page)
  assert.deepEqual([webHits, apiHits, hostHits], [2,3,2])
  await Promise.all([reload().coverOfSong(1), reload().coverOfSong(1)])
  assert.equal(hostHits, 3)
  console.log('PASS cover coalescing, reload, host restart, song isolation and seven-day expiry')
}
run().catch(e => { console.error(e); process.exitCode = 1 })
