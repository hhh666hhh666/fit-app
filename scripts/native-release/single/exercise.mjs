import { X509Certificate } from 'node:crypto'
import { once } from 'node:events'
import https from 'node:https'
import { connect } from 'node:net'
import { join } from 'node:path'
import { isDeepStrictEqual } from 'node:util'
import { readFile } from '../sign/io.mjs'
import { parseJson, requireThat, sha256 } from '../sign/json.mjs'
import { verifyManifest } from '../sign/protocol.mjs'
import { openWindow } from './window.mjs'

const stable = '/api/native-updates/stable'
const port = 19443

export async function closed() {
  const socket = connect({ host: '127.0.0.1', port })
  try {
    const [error] = await Promise.race([once(socket, 'error'), once(socket, 'connect'),
      once(socket.setTimeout(2500), 'timeout')]).catch(e => [e])
    requireThat(error?.code === 'ECONNREFUSED', '设备入口未确认关闭')
  } finally {
    socket.destroy()
  }
}

function client(tls) {
  const policy = parseJson(tls.raw)
  const ca = new X509Certificate(Buffer.from(policy.caDer, 'base64')).toString()
  return async function request(path, token, data) {
    const body = data && Buffer.from(JSON.stringify(data))
    const headers = {}
    if (body) {
      headers['Content-Length'] = body.length
      headers['Content-Type'] = 'application/json'
    }
    if (token) headers.Authorization = 'Bearer ' + token
    const req = https.request({ host: '127.0.0.1', port, ca, agent: false, path, headers,
      method: body ? 'POST' : 'GET', signal: AbortSignal.timeout(60_000) })
    const reply = once(req, 'response')
    req.end(body)
    const [res] = await reply
    requireThat(sha256(res.socket.getPeerCertificate().raw) === policy.leafSha256, '连接未使用本轮证书')
    const parts = []
    for await (const part of res) parts.push(part)
    requireThat(res.complete, '响应未结束')
    return { status: res.statusCode, bytes: Buffer.concat(parts) }
  }
}

// Host only. A direct read of the disposable Spring instance lets the 503 negative control
// run without asking a real device window to recover from a fatal upstream failure.
async function checkMissingA(db, token) {
  await db.missingA(async () => {
    const result = await fetch('http://127.0.0.1:' + db.port + stable, {
      headers: { Authorization: 'Bearer ' + token }, redirect: 'error', signal: AbortSignal.timeout(15000),
    })
    requireThat(result.status === 503 && (await result.json()).code === 503, '缺 A 原件时清单未拒绝')
  })
}

export async function exercise({ db, verify, tls, check }) {
  const request = client(tls)
  let token, id, counts
  async function json(path, body) {
    const { status, bytes } = await request(path, token, body)
    const reply = JSON.parse(bytes)
    requireThat(status === 200 && reply.code === 0, '合成账号请求失败')
    return reply.data
  }
  async function denied(path, body) {
    requireThat((await request(path, token, body)).status === 404, '窗口放行了未授权请求')
  }
  async function manifest(bundle) {
    const raw = readFile(join(bundle.directory, 'manifest.json'))
    requireThat(sha256(raw) === bundle.manifestSha256 &&
      verifyManifest(raw, bundle.trust).sequence === bundle.sequence &&
      isDeepStrictEqual(await json(stable), parseJson(raw)), '在线清单内容与签后原件不符')
  }
  for (const stage of ['A', 'B', 'C']) {
    check()
    if (stage !== 'A') await db.advance(stage)
    const bundle = await verify(stage)
    let expired = false
    const window = await openWindow({ db, tls, stage, check, onExpire() { expired = true } })
    try {
      await denied('/api/auth/register', {})
      if (stage === 'A') {
        requireThat(JSON.parse((await request(stable)).bytes).code === 401, '匿名请求未拒绝')
        token = (await json('/api/auth/login', db.credentials)).token
        requireThat(typeof token === 'string' && token.length > 0, '合成登录失败')
        await manifest(bundle)
        await denied(stable + '/20/apk')
        await checkMissingA(db, token)
        await manifest(bundle)
        id = (await json('/api/workouts', { title: 'T', blocks: [{ name: 'M', sets: [{ weight: 1, reps: 1 }] }] })).id
        requireThat(Number.isSafeInteger(id) && id > 0, '未保存测试训练')
      } else {
        await denied('/api/workouts', {})
        await denied('/api/auth/login', {})
        if (stage === 'B') {
          await denied(stable)
          await denied(stable + '/22/apk')
        } else {
          await manifest(bundle)
          const { status, bytes } = await request(stable + '/22/apk', token)
          requireThat(status === 200 && sha256(bytes) === bundle.apkSha256 &&
            bytes.equals(readFile(join(bundle.directory, 'app.apk'), 268435456)), 'C 文件与原件不符')
          await manifest(bundle)
          await manifest(bundle)
        }
      }
      await denied(stable + '/21/apk')
      await denied('/api/diary', {})
      const detail = await json('/api/workouts/' + id)
      requireThat(detail.title === 'T' && detail.blocks[0].name === 'M' &&
        detail.blocks[0].sets[0].reps === 1, '原账号训练详情不符')
    } finally {
      await window.close()
    }
    await closed()
    check()
    const { stats } = window
    requireThat(!expired && stats.detail === 1 && stats.workout === Number(stage === 'A') &&
      stats.manifest === { A: 2, B: 0, C: 3 }[stage] && stats.apk === Number(stage === 'C') &&
      !stats.pendingWrites && !stats.uncertainWrites, '主机请求计数异常')
    counts = await db.counts()
    requireThat(counts.workouts === 1 && counts.sets === 1 && counts.diaries === 0, '合成基准不符')
    console.log(stage, JSON.stringify({ ...counts, ...stats }))
  }
}
