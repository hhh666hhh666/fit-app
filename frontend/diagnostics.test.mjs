import { test } from 'node:test'
import assert from 'node:assert/strict'
import { operation, failed } from './src/utils/diagnostics.ts'

test('同次操作复用编号，复制内容只接收完整诊断头和状态码', () => {
  const op = operation('上传照片', 'H5', '1.2.3', true)
  const id = op.headers['X-Operation-Id']
  assert.match(id, /^[a-f0-9]{32}$/)
  assert.notEqual(id, operation('上传照片', 'H5', 'dev', true).headers['X-Operation-Id'])
  const first = op.report(200, new Headers({ 'X-Request-Id': 'a'.repeat(32) }), 0)
  const second = op.report(502, { 'X-Request-ID': 'b'.repeat(32), 'X-Error-Id': 'canary', userId: 123456789 })
  assert.ok(first.includes(id) && second.includes(id))
  assert.ok(first.includes('a'.repeat(32)) && second.includes('b'.repeat(32)))
  assert.doesNotMatch(second, /canary|123456789|业务码/)
  assert.doesNotMatch(op.report(), /HTTP|业务码/)
})

test('旧协议与错误页', () => {
  const op = operation('请求', 'ANDROID', 'dev', false)
  assert.deepEqual(op.headers, {})
  assert.equal(op.report(500), '')
  for (const status of [413, 502, 504]) assert.ok(failed(status, 0))
  assert.ok(failed(200, undefined))
  assert.ok(failed(200, 503))
  for (const code of [0, 400, 401, 403, 404, 409, 1000]) assert.ok(!failed(200, code))
})

// 用项目现有编译器加载真实请求层，只替换平台 API 和图片压缩依赖。
import ts from 'typescript'
import { readFileSync } from 'node:fs'
import * as diagnostics from './src/utils/diagnostics.ts'
import * as mealUpload from './src/utils/upload-queue.ts'

function moduleUnderTest(path, modules, uni, fetch, window = {}) {
  const source = readFileSync(new URL(path, import.meta.url), 'utf8')
    .replaceAll('import.meta.env.VITE_DIAGNOSTICS_ENABLED', "'true'")
  const { outputText } = ts.transpileModule(source, {
    compilerOptions: { module: ts.ModuleKind.CommonJS, target: ts.ScriptTarget.ES2022 }
  })
  const exports = {}
  const run = new Function('exports', 'require', 'uni', 'fetch', 'location', 'window', 'XMLHttpRequest', outputText)
  run(exports, name => modules[name] ?? { remember() {}, clearReports() {} }, uni, fetch, { hostname: 'appassets.androidplatform.net' }, window, window.XMLHttpRequest)
  return exports
}

function mockDialog(dialogs) {
  return {
    querySelector: () => null,
    body: { append(dialog) { dialogs.push(dialog) } },
    createElement(tag) {
      return {
        tag, children: [], append(...items) { this.children.push(...items) },
        replaceWith(node) { this.replacement = node },
        setAttribute(name, value) { this[name] = value },
        focus() {}, select() { this.selected = true }, remove() { this.removed = true }
      }
    }
  }
}

test('三张餐照第二张失败，第三张继续，重试后释放失败项并保持诊断编号', async t => {
  const urls = ['blob:1', 'blob:2', 'blob:3']
  const released = [], uploaded = [], dialogs = [], invalidated = [], notices = []
  t.mock.method(URL, 'revokeObjectURL', url => released.push(url))
  const uni = {
    chooseImage: o => o.success({ tempFilePaths: urls }),
    getStorageSync: () => 'synthetic',
    showToast({ title }) { notices.push(title) }
  }
  const fetch = async () => ({ blob: async () => new Blob(['photo'], { type: 'image/jpeg' }) })
  class XMLHttpRequest {
    upload = {}
    headers = new Headers()
    open(method, url) { assert.equal(method, 'POST'); assert.match(url, /meal=breakfast/) }
    setRequestHeader(name, value) { this.headers.set(name, value) }
    getResponseHeader(name) { return name === 'x-request-id' ? 'd'.repeat(32) : null }
    send(body) {
      assert.ok(body.has('file') && body.has('info'))
      uploaded.push(this.headers.get('X-Operation-Id'))
      this.upload.onprogress({ lengthComputable: true, loaded: 1, total: 2 })
      const current = mealUpload.uploads.find(item => item.stage === '正在上传')
      assert.equal(current.fraction, 0.5)
      this.upload.onload()
      assert.equal(current.stage, '正在保存')
      this.status = uploaded.length === 2 ? 502 : 200
      this.responseText = this.status === 200 ? '{"code":0}' : '<html>CANARY</html>'
      this.onload()
      this.onloadend()
    }
  }
  const diagnosis = moduleUnderTest('./src/api/diagnosis.ts', {
    '@/utils/diagnostics': diagnostics, '@/utils/backStack': { pushBack: () => () => {} }
  }, uni, fetch, { document: mockDialog(dialogs), XMLHttpRequest })
  const photo = moduleUnderTest('./src/utils/photo.ts', {
    './upload-queue': mealUpload,
    '@/api/diagnosis': diagnosis, '@/api/nutrition': { getSettings: async () => ({}) },
    '@/api/base': { API_BASE: '/api' }, '@/api/cache': { invalidate: x => invalidated.push(x) },
    './photo-upload': { prepareUpload: async blob => ({ blob, info: { action: 'original' } }) }
  }, uni, fetch)
  await photo.pickAndUploadPhotos('2026-12-13', 'breakfast')
  t.after(mealUpload.resetUploads)
  await new Promise(resolve => setImmediate(resolve))
  assert.equal(notices.length, 0)
  assert.equal(uploaded.length, 3)
  assert.match(uploaded[0], /^[a-f0-9]{32}$/)
  assert.equal(new Set(uploaded).size, 1)
  assert.deepEqual(released, ['blob:1', 'blob:3'])
  assert.deepEqual(invalidated, ['diet', 'diet'])
  const second = mealUpload.uploads[1]
  assert.equal(second.stage, '上传失败')
  mealUpload.retryUpload(second)
  await new Promise(resolve => setImmediate(resolve))
  assert.equal(uploaded.length, 4)
  assert.equal(second.stage, '已保存')
  assert.deepEqual(released, ['blob:1', 'blob:3', 'blob:2'])
  assert.deepEqual(invalidated, ['diet', 'diet', 'diet'])
  assert.equal(dialogs.length, 1)
  const body = dialogs[0].children[1]
  assert.equal(body.tag, 'details')
  assert.ok(!body.open)
  assert.equal(body.children[0].tag, 'summary')
  assert.equal(body.children[0].textContent, '诊断详情')
  const rows = body.children.slice(2).map(row => row.children.map(el =>
    el.textContent ?? el.children.filter(child => typeof child === 'string').join('')
  ).join(' '))
  assert.ok(rows.includes('HTTP 502') && rows.includes('请求 ' + 'd'.repeat(32)))
  assert.doesNotMatch(JSON.stringify(dialogs[0]), /CANARY|synthetic|breakfast/)
})

test('训练超时只发一次，复制失败可选中。普通业务拒绝和登录不弹诊断', async () => {
  const calls = [], dialogs = []
  let dismissed = false, copied
  const document = mockDialog(dialogs)
  const uni = {
    getStorageSync: () => 'synthetic',
    request(o) {
      calls.push(o)
      if (o.url.endsWith('/workouts')) o.fail({ errMsg: 'request:fail timeout' })
      else o.success({ statusCode: 200, data: { code: 400, message: '输入有误' } })
    },
    showToast() {},
    setClipboardData(o) { copied = o.data; o.fail() }
  }
  const diagnosis = moduleUnderTest('./src/api/diagnosis.ts', {
    '@/utils/diagnostics': diagnostics,
    '@/utils/backStack': { pushBack: () => () => { dismissed = true } }
  }, uni, null, { document })
  const { default: request, unwrap } = moduleUnderTest('./src/api/request.ts', {
    './diagnosis': diagnosis, '@/utils/diagnostics': diagnostics, './base': { API_BASE: '/api' }
  }, uni)
  await assert.rejects(unwrap(request.post('/workouts')), /结果未确认，请先查看训练日志/)
  assert.equal(calls.length, 1)
  const dialog = dialogs[0]
  const [heading, body, actions] = dialog.children
  assert.equal(heading.textContent, '结果未确认，请先查看训练日志')
  actions.children[1].onclick()
  const textarea = body.replacement
  assert.equal(textarea.tag, 'textarea')
  assert.equal(textarea.value, copied)
  assert.ok(textarea.readOnly && textarea.selected)
  assert.equal(dialog.open, '')
  assert.match(textarea.value, /\nANDROID\n/)
  assert.doesNotMatch(textarea.value, /synthetic|HTTP|业务码/)
  actions.children[0].onclick()
  assert.ok(dismissed && dialog.removed)
  await assert.rejects(unwrap(request.post('/auth/login')), /输入有误/)
  assert.equal(calls[1].header['X-Operation-Id'], undefined)
  await assert.rejects(unwrap(request.get('/account')), /输入有误/)
  assert.equal(dialogs.length, 1)
})

test('账号页常驻提示和注销确认共用完整的删除及恢复日志告知', () => {
  const page = readFileSync(new URL('./src/pages/account/index.vue', import.meta.url), 'utf8')
  assert.match(page, /class="danger__hint">{{ deletionNotice }}<\/text>/)
  assert.match(page, /title: '确定注销？',\s+content: deletionNotice,/)
  const notice = page.match(/const deletionNotice = '([^']+)'/)[1]
  assert.equal(notice, '注销后，账号、在线业务数据和图片将立即删除，且无法恢复。同时删除已关联账号的访问记录。匿名访问和登录失败记录含完整 IP。未关联的访问记录和技术日志默认永久保存，可由管理员清理。IP 黑名单保留至解封。备份按原期限轮换。')
})

test('独立上报只发送白名单字段，换号、退出与网络错误不重试', async () => {
  const source = readFileSync(new URL('./src/api/clientReports.ts', import.meta.url), 'utf8')
    .replaceAll('import.meta.env.VITE_CLIENT_REPORTS', "'true'")
  const { outputText } = ts.transpileModule(source, {
    compilerOptions: { module: ts.ModuleKind.CommonJS, target: ts.ScriptTarget.ES2022 }
  })
  let token = ''
  const location = { origin: 'https://example.invalid', hash: '' }
  const calls = [], handlers = {}, exports = {}
  const make = new Function('exports', 'require', 'uni', 'fetch', 'location', 'window', '__APP_VERSION__', outputText)
  make(exports, () => ({ API_BASE: '/api' }), { getStorageSync: () => token }, async (url, init) => {
    calls.push({ url, init })
    throw Error('offline')
  }, location, {
    addEventListener: (name, callback) => { handlers[name] = callback }
  }, '1.0.0')
  const app = { config: {} }
  exports.installReports(app)
  const error = Error('secret')
  error.stack = 'secret\n at a (https://example.invalid/assets/main-a.js:4:8)\n at b (https://foreign.invalid/assets/x.js:1:1)'
  handlers.error({ error })
  assert.equal(calls.length, 0)
  token = 'A'
  for (let i = 0; i < 22; i++) exports.remember('保存训练')
  handlers.error({ error })
  await Promise.resolve()
  assert.equal(calls[0].url, '/api/diagnostics/client')
  const body = JSON.parse(calls[0].init.body)
  assert.equal(body.actions.length, 20)
  assert.equal(body.frames.length, 1)
  assert.doesNotMatch(calls[0].init.body, /secret|https|foreign/)
  token = 'B'
  error.stack = 'render@https://example.invalid/assets/main-a.js:8:4\nother@https://foreign.invalid/assets/x.js:1:1'
  handlers.unhandledrejection({ reason: error })
  await Promise.resolve()
  assert.deepEqual(JSON.parse(calls[1].init.body).actions, [])
  assert.deepEqual(JSON.parse(calls[1].init.body).frames,
    [{ module: 'app', asset: 'assets/main-a.js', line: 8, column: 4 }])
  location.hash = '#/pages/agent/index'
  handlers.error({ error })
  await Promise.resolve()
  assert.equal(JSON.parse(calls[2].init.body).route, 'private')
  assert.deepEqual(JSON.parse(calls[2].init.body).frames, [])
  location.hash = ''
  exports.remember('管理')
  app.config.errorHandler(error)
  assert.deepEqual(JSON.parse(calls[3].init.body).frames, [])
  exports.clearReports()
  assert.ok(calls[3].init.signal.aborted)
  token = ''
  handlers.error({ error })
  await Promise.resolve()
  assert.equal(calls.length, 4)
})

test('浏览器首屏只算一次，心跳不增加浏览量，登录后换用认证上报', async () => {
  const source = readFileSync(new URL('./src/api/traffic.ts', import.meta.url), 'utf8')
  const { outputText } = ts.transpileModule(source, {
    compilerOptions: { module: ts.ModuleKind.CommonJS, target: ts.ScriptTarget.ES2022 }
  })
  let token = '', navigate, tick
  const events = [], exports = {}
  const make = new Function('exports', 'require', 'uni', 'fetch', 'location', 'window', 'document', 'localStorage', outputText)
  const doc = { hidden: false, referrer: 'https://search.example/path?private', addEventListener() {} }
  const storage = new Map()
  make(exports, () => ({ API_BASE: '/api' }), { getStorageSync: () => token },
    async (url, init) => events.push({ url, body: JSON.parse(init.body) }),
    { origin: 'https://site.example' }, { setInterval(fn) { tick = fn } }, doc,
    { getItem: key => storage.get(key), setItem: (key, id) => storage.set(key, id) })
  const currentRoute = { value: { path: '/pages/login/index', fullPath: '/pages/login/index' } }
  exports.trackViews({ currentRoute, afterEach(fn) { navigate = fn }, isReady: async () => {} })
  navigate()
  await Promise.resolve()
  tick()
  doc.hidden = true
  tick()
  doc.hidden = false
  token = 'authenticated'
  currentRoute.value = { path: '/pages/detail/index', fullPath: '/pages/detail/index?id=private' }
  navigate(null, null, Error('cancelled'))
  navigate()
  assert.deepEqual(events.map(e => e.body.pulse), [false, true, false])
  assert.equal(events[0].url, '/api/traffic/public')
  assert.equal(events[2].url, '/api/traffic/view')
  assert.equal(events[0].body.visitor, events[2].body.visitor)
  assert.equal(events[2].body.source, 'search.example')
  for (const referrer of ['https://[2001:db8::1]/private', 'invalid url', 'https://site.example/private',
    'https://' + 'a'.repeat(45) + '.' + 'b'.repeat(45) + '.example/']) {
    doc.referrer = referrer
    const before = events.length
    currentRoute.value = { path: '/pages/home/index', fullPath: '/pages/home/index?n=' + before }
    navigate()
    assert.equal(events.length, before + 1)
    assert.equal(events[before].body.source, '')
    assert.equal(events[before].body.pulse, false)
  }
  assert.doesNotMatch(JSON.stringify(events), /private|authenticated/)
})
