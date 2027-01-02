import assert from 'node:assert/strict'
import { once } from 'node:events'
import http from 'node:http'
import https from 'node:https'
import net from 'node:net'
import test from 'node:test'
import { httpsApp } from '../sign/protocol.mjs'
import { createClock } from './guard.mjs'
import { route } from './routes.mjs'
import { openWindow } from './window.mjs'

const host = '127.0.0.1'
const authority = host + ':19443'
const stable = '/api/native-updates/stable'
const apk = stable + '/22/apk'
const tls = { key: Buffer.alloc(1), cert: Buffer.alloc(1) }
const post = { method: 'POST', body: '{}' }

function reply(res, data, code = 0) {
  res.writeHead(200, { 'Content-Type': 'application/json;charset=UTF-8' })
  res.end(JSON.stringify({ code, data }))
}

function envelope(stage) {
  const first = stage === 'A'
  const payload = { applicationId: httpsApp, apiOrigin: 'https://' + authority, channel: 'stable',
    sequence: first ? 20 : 22, versionCode: first ? 2 : 4, trustEpoch: first ? 1 : 2 }
  return { payload: Buffer.from(JSON.stringify(payload)).toString('base64url') }
}

// 仅在测试进程替换 TLS 外层。两端都使用系统分配的回环端口，真实证书与固定端口由主机联调覆盖。
async function fixture(t, stage, serve, check = () => {}) {
  const backend = http.createServer(serve)
  backend.listen(0, host)
  await once(backend, 'listening')
  let listener
  const db = { port: backend.address().port, alive: () => true }
  t.mock.method(https, 'createServer', options => {
    assert.equal(options.key, tls.key)
    assert.equal(options.cert, tls.cert)
    assert.equal(options.sessionTimeout, 1800)
    listener = http.createServer()
    const listen = listener.listen.bind(listener)
    listener.listen = target => {
      assert.deepEqual(target, { host, port: 19443, exclusive: true })
      return listen(0, host)
    }
    return listener
  })
  const expired = Promise.withResolvers()
  const win = await openWindow({ stage, tls, db, check, onExpire: expired.resolve })
  t.after(async () => {
    await win.close().catch(() => {})
    backend.closeAllConnections()
    backend.close()
  })
  const port = listener.address().port
  async function send(path, { method = 'GET', body, headers, onResponse } = {}) {
    const request = http.request({ hostname: host, port, method, path, agent: false, headers: {
      Host: authority,
      ...(body && { 'Content-Length': Buffer.byteLength(body), 'Content-Type': 'application/json; charset=utf-8' }),
      ...headers,
    } })
    const result = once(request, 'response')
    request.end(body)
    const [res] = await result
    onResponse?.()
    const parts = []
    for await (const part of res) parts.push(part)
    return { status: res.statusCode, body: Buffer.concat(parts).toString(), headers: res.headers }
  }
  return { ...win, db, send, listener, expired: expired.promise, port }
}

test('首页、设置、训练选择与核对只读，草稿只用日记首屏', () => {
  for (const path of [
    'account', 'settings', 'plans', 'schedule', 'body', 'diet?date=2027-01-02',
    'exercises', 'exercises/count', 'stats?period=week', 'workouts/totals',
    'workouts/last-record?exerciseId=12', 'workouts/month-summary', 'workouts/month-summary?month=2027-01',
    'workouts?limit=20&offset=0', 'workouts?limit=1&offset=0', 'workouts?offset=0&limit=21',
    'workouts?limit=50&offset=0&month=2027-01', 'diary?month=2027-01&keyword=&limit=21&offset=0',
  ]) {
    assert.equal(route('B', 'GET', '/api/' + path), 'read')
    assert.equal(route('A', 'POST', '/api/' + path), undefined)
  }
  for (const path of [
    '/api/admin', '/api/account/avatars', '/api/agent/token', '/api/exercises/1/media?kind=gif',
    '/api/workouts?limit=20&offset=0&limit=1', '/api/workouts/0', '/api/workouts/01',
    '/api/diary/1', '/api/diary?month=2027-01&keyword=abc&limit=21&offset=0',
    '/api/diet?date=2027-13-01', '/api/account?', '/api/account/', '/api/%61ccount',
    '/api/x/../account', 'http://' + authority + '/api/account', stable + '/022/apk', apk + '?x', apk + '/',
  ]) assert.equal(route('C', 'GET', path), undefined)
})

test('非法阶段、端口或已退出的读端不能开启监听', async () => {
  const db = { port: 18080, alive: () => true }
  const options = { stage: 'A', tls, db, check() {}, onExpire() {} }
  for (const stage of ['X', 'a', undefined]) await assert.rejects(openWindow({ ...options, stage }), /参数无效/)
  for (const port of ['18080', 19443, 0, 65536]) {
    await assert.rejects(openWindow({ ...options, db: { ...db, port } }), /参数无效/)
  }
  db.alive = () => false
  await assert.rejects(openWindow(options), /退出/)
})

for (const stage of ['A', 'B', 'C']) {
  test(stage + ' 只转发当前阶段允许的请求并按成功响应计数', async t => {
    let calls = 0
    const win = await fixture(t, stage, (req, res) => {
      calls++
      assert.equal(req.headers.connection, 'close')
      assert.equal(req.headers['accept-encoding'], 'identity')
      assert.equal(req.headers['x-forwarded-host'], undefined)
      if (req.url === apk) {
        res.writeHead(200, { 'Content-Type': 'application/vnd.android.package-archive', 'Content-Length': 3 })
        return res.end('apk')
      }
      if (req.url === stable && !req.headers.authorization) return reply(res, null, 401)
      reply(res, req.url === stable ? envelope(stage) : { id: 1 })
    })
    const { send, stats } = win
    assert.equal((await send('/api/account')).status, 200)
    assert.equal((await send('/api/workouts/1')).status, 200)
    for (const path of ['/api/auth/login', '/api/workouts']) {
      assert.equal((await send(path, post)).status, stage === 'A' ? 200 : 404)
    }
    const anon = await send(stable)
    if (stage === 'B') assert.equal(anon.status, 404)
    else assert.equal(JSON.parse(anon.body).code, 401)
    assert.equal(stats.manifest, 0)
    const manifest = await send(stable, { headers: { Authorization: 'Bearer synthetic', 'X-Forwarded-Host': host } })
    assert.equal(manifest.status, stage === 'B' ? 404 : 200)
    assert.equal(manifest.headers['cache-control'], 'private, no-store')
    assert.equal((await send(apk)).body, stage === 'C' ? 'apk' : '')
    for (const seq of [20, 21, 23]) assert.equal((await send(stable + '/' + seq + '/apk')).status, 404)
    assert.equal(stats.login, Number(stage === 'A'))
    assert.equal(stats.workout, Number(stage === 'A'))
    assert.equal(stats.manifest, Number(stage !== 'B'))
    assert.equal(stats.apk, Number(stage === 'C'))
    assert.equal(stats.read, 1)
    assert.equal(stats.detail, 1)
    assert.equal(stats.pendingWrites + stats.uncertainWrites, 0)
    assert.equal(stats.requests - stats.denied, calls)
    assert.ok(Object.values(stats).every(Number.isSafeInteger))
    await win.close()
    await win.close()
    assert.equal(win.listener.listening, false)
    await assert.rejects(send(stable))
  })
}

test('禁止注册、额外写入、错误方法、非固定来源及超限请求体', async t => {
  const win = await fixture(t, 'A', () => assert.fail('拒绝项不应到达上游'))
  for (const path of ['/api/auth/register', '/api/account/delete', '/api/workouts/batch-delete',
    '/api/trash/sessions', '/api/diary']) assert.equal((await win.send(path, post)).status, 404)
  for (const method of ['PUT', 'PATCH', 'DELETE', 'OPTIONS', 'HEAD']) {
    assert.equal((await win.send('/api/workouts/1', { method })).status, 404)
  }
  for (const headers of [{ Host: host }, { Range: 'bytes=0-1' }, { 'Content-Encoding': 'gzip' },
    { 'Content-Type': 'text/plain' }, { Expect: '100-continue' }]) {
    assert.equal((await win.send('/api/auth/login', { ...post, headers })).status, 404)
  }
  for (const body of ['1', '[]', '{', ' '.repeat(1025)]) {
    assert.equal((await win.send('/api/auth/login', { ...post, body })).status, 404)
  }
  assert.equal((await win.send('/api/account', { body: '{}' })).status, 404)
  assert.equal(win.stats.requests, win.stats.denied)
})

test('窗口满 30 分钟关闭，未完成握手的连接也断开', async t => {
  t.mock.timers.enable({ apis: ['Date', 'setTimeout', 'setInterval'], now: Date.now() })
  const win = await fixture(t, 'B', () => assert.fail())
  const client = net.connect(win.port, host)
  await once(client, 'connect')
  const disconnected = once(client, 'close')
  t.mock.timers.tick(30 * 60_000 - 1)
  assert.ok(win.listener.listening)
  t.mock.timers.tick(1)
  assert.equal(await win.expired, undefined)
  await disconnected
  await win.close()
  assert.equal(win.listener.listening, false)
})

test('隔离读端意外退出，即使空闲也会关闭', async t => {
  t.mock.timers.enable({ apis: ['setInterval'] })
  const win = await fixture(t, 'A', () => assert.fail())
  win.db.alive = () => false
  t.mock.timers.tick(1000)
  assert.match((await win.expired).message, /失效/)
  await assert.rejects(win.close(), /失效/)
  assert.equal(win.listener.listening, false)
})

test('请求到达时再次检查授权，拒绝转发并隐去原始异常', async t => {
  let allowed = true
  const win = await fixture(t, 'A', () => assert.fail(), () => {
    if (!allowed) throw new Error('synthetic')
  })
  allowed = false
  await assert.rejects(win.send('/api/account'))
  assert.equal((await win.expired).message, '单机授权或隔离读端失效')
})

test('52 小时的授权在开放过程中到期，证书仍有效也必须阻断请求', async t => {
  const hour = 3600_000
  let elapsed = 0
  const clock = createClock(0, 6 * 86400, 52 * hour, () => elapsed, () => elapsed)
  elapsed = 52 * hour - 1
  const win = await fixture(t, 'A', () => assert.fail(), clock.check)
  elapsed++
  await assert.rejects(win.send('/api/account'))
  assert.match((await win.expired).message, /失效/)
  assert.equal(win.listener.listening, false)
})

test('接收训练正文期间授权失效，禁止向上游发出写入', async t => {
  let allowed = true
  const win = await fixture(t, 'A', () => assert.fail(), () => assert.ok(allowed))
  win.listener.prependListener('request', req => req.once('end', () => { allowed = false }))
  await assert.rejects(win.send('/api/workouts', post))
  assert.match((await win.expired).message, /失效/)
  assert.equal(win.stats.pendingWrites + win.stats.uncertainWrites, 0)
})

test('读端更换后旧窗口立即失效', async t => {
  const win = await fixture(t, 'B', () => assert.fail())
  win.db.port++
  await assert.rejects(win.send('/api/account'))
  assert.match((await win.expired).message, /失效/)
})

for (const fault of ['跳转', '错误代次', '半途断开']) {
  test('上游' + fault + '即停止，禁止重试或计为成功', async t => {
    let calls = 0
    const win = await fixture(t, 'C', (req, res) => {
      calls++
      if (fault === '跳转') return res.writeHead(302, { Location: '/api/account' }).end()
      if (fault === '错误代次') return reply(res, envelope('A'))
      res.writeHead(200, { 'Content-Type': 'application/vnd.android.package-archive', 'Content-Length': 10 })
      res.end('apk')
    })
    await assert.rejects(win.send(fault === '半途断开' ? apk : stable))
    assert.match((await win.expired).message, /中断/)
    assert.equal(calls, 1)
    assert.equal(win.stats.manifest + win.stats.apk, 0)
    assert.equal(win.listener.listening, false)
  })
}

test('关闭时训练已送出但回执未到，重复关闭均须阻止推进', async t => {
  const entered = Promise.withResolvers()
  const win = await fixture(t, 'A', () => entered.resolve())
  const response = assert.rejects(win.send('/api/workouts', post))
  await entered.promise
  assert.equal(win.stats.pendingWrites, 1)
  await assert.rejects(win.close(), /未核清/)
  await assert.rejects(win.close(), /未核清/)
  await response
  assert.equal(win.stats.pendingWrites, 0)
  assert.equal(win.stats.uncertainWrites, 1)
  assert.equal(win.stats.workout, 0)
})

test('关闭时切断未完成的下载，客户端与读端都断开且不计为成功', async t => {
  const started = Promise.withResolvers(), disconnected = Promise.withResolvers()
  const win = await fixture(t, 'C', (req, res) => {
    res.once('close', disconnected.resolve)
    res.writeHead(200, { 'Content-Type': 'application/vnd.android.package-archive', 'Content-Length': 10 })
    res.write('apk')
  })
  const response = assert.rejects(win.send(apk, { onResponse: started.resolve }))
  await started.promise
  await win.close()
  await Promise.all([response, disconnected.promise])
  assert.equal(win.stats.apk, 0)
})
