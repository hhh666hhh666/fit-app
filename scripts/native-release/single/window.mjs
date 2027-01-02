import { constants } from 'node:crypto'
import { once } from 'node:events'
import http from 'node:http'
import https from 'node:https'
import { finished } from 'node:stream/promises'
import { parseJson, requireThat, utf8 } from '../sign/json.mjs'
import { httpsApp } from '../sign/protocol.mjs'
import { acceptedHeaders, route } from './routes.mjs'

const local = '127.0.0.1'
const port = 19443
const duration = 30 * 60 * 1000
const apkType = 'application/vnd.android.package-archive'
const jsonType = /^application\/json(?:\s*;\s*charset=utf-8)?$/i

async function collect(stream, limit) {
  const parts = []
  let bytes = 0
  for await (const part of stream) {
    bytes += part.length
    requireThat(bytes <= limit, '数据超限')
    parts.push(part)
  }
  requireThat(stream.complete, '传输中断')
  return Buffer.concat(parts, bytes)
}

// Spring 负责验签和邀请。入口再按当前窗口阻断错误投影，保持原始响应字节。
function checkManifest(stage, data) {
  const manifest = parseJson(Buffer.from(data.payload, 'base64url'))
  const first = stage === 'A'
  requireThat(manifest.applicationId === httpsApp && manifest.channel === 'stable' &&
    manifest.apiOrigin === 'https://' + local + ':' + port && manifest.sequence === (first ? 20n : 22n) &&
    manifest.versionCode === (first ? 2 : 4) && manifest.trustEpoch === (first ? 1 : 2), '清单与窗口不符')
}

async function relay(source, res, kind, stage, live, signal) {
  const status = source.statusCode
  const type = source.headers['content-type']
  requireThat((status === 200 || (status >= 400 && status < 500)) && !source.headers.location &&
    !source.headers['content-encoding'] && !source.headers['content-range'], '上游响应不符')

  if (type === apkType) {
    const length = Number(source.headers['content-length'])
    requireThat(kind === 'apk' && status === 200 && Number.isSafeInteger(length) &&
      length > 0 && length <= 268435456, '安装包响应不符')
    res.writeHead(200, { 'Content-Type': apkType, 'Content-Length': length })
    let bytes = 0
    for await (const part of source) {
      bytes += part.length
      requireThat(bytes <= length && live(), '安装包传输中止')
      if (!res.write(part)) await once(res, 'drain', { signal })
    }
    requireThat(source.complete && bytes === length, '安装包传输不完整')
    res.end()
    await finished(res)
    return true
  }

  requireThat(jsonType.test(type), '需要 JSON 响应')
  const bytes = await collect(source, kind === 'manifest' || kind === 'apk' ? 48 * 1024 : 2 * 1024 * 1024)
  const { code, data } = JSON.parse(utf8(bytes))
  requireThat(Number.isInteger(code) && code !== 500 && code !== 503, '上游业务异常')
  if (code === 0) {
    requireThat(status === 200 && kind !== 'apk', '成功响应类型不符')
    if (kind === 'manifest') checkManifest(stage, data)
    if (kind === 'workout') requireThat(Number.isSafeInteger(data.id) && data.id > 0, '训练回执无效')
  } else if (kind === 'workout') {
    // 与 WorkoutStore 的明确拒绝集合一致。其余结果必须停止并核对，不能自动重发。
    requireThat([400, 401, 403, 404, 422].includes(code), '训练结果不明')
  }
  requireThat(live(), '窗口已关闭')
  res.writeHead(status, { 'Content-Type': type, 'Content-Length': bytes.length })
  res.end(bytes)
  await finished(res)
  return code === 0
}

export async function openWindow({ stage, tls, db, check, onExpire }) {
  const upstreamPort = db.port
  requireThat(['A', 'B', 'C'].includes(stage) && Number.isInteger(upstreamPort) && upstreamPort >= 1024 &&
    upstreamPort <= 65535 && upstreamPort !== port && typeof onExpire === 'function' &&
    Buffer.isBuffer(tls.key) && Buffer.isBuffer(tls.cert), '单机窗口参数无效')
  function inspect() {
    requireThat(db.alive() === true && db.port === upstreamPort, '隔离读端已退出或已变更')
    check()
  }
  inspect()
  const start = Date.now(), tick = performance.now()
  const counts = { requests: 0, denied: 0, login: 0, read: 0, workout: 0, detail: 0,
    manifest: 0, apk: 0, pendingWrites: 0, uncertainWrites: 0 }
  const stats = {}
  for (const name of Object.keys(counts)) {
    Object.defineProperty(stats, name, { enumerable: true, get: () => counts[name] })
  }
  const sockets = new Set(), tasks = new Set()
  const agent = new http.Agent({ keepAlive: false, proxyEnv: {} })
  let closing, failure, deadline, watchdog

  function close() {
    if (closing) return closing
    clearTimeout(deadline)
    clearInterval(watchdog)
    const stopped = new Promise(resolve => server.close(resolve))
    closing = Promise.all([stopped, ...tasks]).then(([error]) => {
      requireThat(!counts.pendingWrites && !counts.uncertainWrites, '训练写入结果未核清')
      if (failure) throw failure
      requireThat(!error, '单机入口关闭失败')
    })
    // 原始 TCP 连接也要断开，包含尚未完成 TLS 握手的客户端。
    for (const socket of sockets) socket.destroy()
    agent.destroy()
    return closing
  }

  function expire(error) {
    if (closing) return
    failure = error
    close().then(() => onExpire(), problem => onExpire(problem))
  }

  function live() {
    if (closing) return false
    try { inspect() } catch {
      expire(new Error('单机授权或隔离读端失效'))
      return false
    }
    if (Date.now() - start >= duration || performance.now() - tick >= duration) {
      expire()
      return false
    }
    return true
  }

  async function handle(req, res) {
    if (!live()) return
    counts.requests++
    res.setHeader('Connection', 'close')
    res.setHeader('Cache-Control', 'private, no-store')
    res.setHeader('X-Content-Type-Options', 'nosniff')
    function deny() {
      counts.denied++
      res.writeHead(404).end()
    }
    const kind = route(stage, req.method, req.url)
    if (!kind || !acceptedHeaders(req, kind)) return deny()

    let body
    const headers = { Connection: 'close', 'Accept-Encoding': 'identity' }
    if (req.headers.authorization) headers.Authorization = req.headers.authorization
    if (req.method === 'POST') {
      try {
        body = await collect(req, Number(req.headers['content-length']))
        const value = JSON.parse(utf8(body))
        if (!value || typeof value !== 'object' || Array.isArray(value)) return deny()
      } catch { return deny() }
      if (!live() || res.destroyed) return
      headers['Content-Type'] = 'application/json'
      headers['Content-Length'] = body.length
    }

    const cancel = new AbortController()
    res.once('close', () => { if (!res.writableFinished) cancel.abort() })
    const outgoing = http.request({ agent, hostname: local, port: upstreamPort, path: req.url,
      method: req.method, headers, signal: cancel.signal })
    outgoing.setTimeout(30_000, () => outgoing.destroy())
    const writing = kind === 'workout'
    if (writing) counts.pendingWrites++
    try {
      const source = await new Promise((resolve, reject) => {
        outgoing.once('response', resolve)
        outgoing.on('error', reject)
        outgoing.end(body)
      })
      if (!live()) throw new Error('单机窗口失效')
      if (await relay(source, res, kind, stage, live, cancel.signal)) counts[kind]++
    } catch {
      if (writing) counts.uncertainWrites++
      // 切换页面会取消普通读取。写入中断或上游出错须停止整轮。
      if (writing || !cancel.signal.aborted) expire(new Error('单机入口转发中断'))
    } finally {
      if (writing) counts.pendingWrites--
      outgoing.destroy()
    }
  }

  const server = https.createServer({
    key: tls.key, cert: tls.cert, minVersion: 'TLSv1.2', sessionTimeout: duration / 1000,
    secureOptions: constants.SSL_OP_NO_TICKET, handshakeTimeout: 10_000, headersTimeout: 10_000,
    requestTimeout: 30_000, connectionsCheckingInterval: 1000,
  })
  server.setTimeout(30_000)
  server.on('connection', socket => {
    sockets.add(socket)
    socket.once('close', () => sockets.delete(socket))
    if (closing) socket.destroy()
  })
  function dispatch(req, res) {
    const task = handle(req, res).catch(() => expire(new Error('单机请求处理失败')))
    tasks.add(task)
    task.finally(() => tasks.delete(task))
  }
  server.on('request', dispatch)
  server.on('checkContinue', dispatch)
  server.on('checkExpectation', dispatch)
  server.listen({ host: local, port, exclusive: true })
  await once(server, 'listening')
  server.on('error', () => expire(new Error('单机入口异常')))
  try { inspect() } catch (error) {
    await close()
    throw error
  }
  deadline = setTimeout(() => { if (live()) expire() }, duration - (Date.now() - start))
  watchdog = setInterval(live, 1000)
  return { close, stats: Object.freeze(stats) }
}
