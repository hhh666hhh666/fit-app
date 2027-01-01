/** 只用一次性数据库和回环端口。演练包的固定 HTTPS 源不会收到任何请求。 */
import { spawn } from 'node:child_process'
import { createHash, randomBytes } from 'node:crypto'
import { once } from 'node:events'
import { mkdirSync, readFileSync, readdirSync } from 'node:fs'
import { createServer } from 'node:net'
import { dirname, join, resolve } from 'node:path'
import { setTimeout as delay } from 'node:timers/promises'
import { isDeepStrictEqual } from 'node:util'
import { apkDigest, load, paths, read } from '../control/storage.mjs'
import { disposable } from '../db/disposable.mjs'
import { connect } from '../db/roles.mjs'
import { prepare } from '../db/setup.mjs'
import { parseJson, requireThat } from '../sign/json.mjs'
import { checkTrust } from '../sign/protocol.mjs'

function backend() {
  if (process.env.FIT_IT_JAR) return resolve(process.env.FIT_IT_JAR)
  const target = resolve(import.meta.dirname, '../../../backend/target')
  const jars = readdirSync(target).filter(name => /^fit-app-server-.*\.jar$/.test(name))
  requireThat(jars.length === 1, '请先构建本次演练用的后端 JAR')
  return join(target, jars[0])
}

async function freePort() {
  const probe = createServer()
  probe.listen(0, '127.0.0.1')
  await once(probe, 'listening')
  const { port } = probe.address()
  await new Promise(resolve => probe.close(resolve))
  return port
}

export async function withServer(env, jar, cwd, api, trust, run, jwtSecret = randomBytes(48).toString('hex')) {
  const port = await freePort()
  const origin = 'http://127.0.0.1:' + port
  const server = spawn('java', ['-Xmx256m', '-jar', jar], {
    windowsHide: true, stdio: 'ignore', cwd,
    env: {
      PATH: env.PATH, SystemRoot: env.SystemRoot,
      SERVER_ADDRESS: '127.0.0.1', SERVER_PORT: String(port),
      SPRING_DATASOURCE_URL: 'jdbc:mysql://127.0.0.1:' + env.FIT_MYSQL_PORT +
        '/fit_app?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai',
      SPRING_DATASOURCE_USERNAME: 'fit_service',
      SPRING_DATASOURCE_PASSWORD: readFileSync(env.FIT_SERVICE_PASSWORD_FILE, 'utf8').trim(),
      SPRING_FLYWAY_ENABLED: 'false', FITAPP_LOGS_MIGRATE: 'false',
      FITAPP_PHOTO_DIR: join(cwd, 'photos'), FITAPP_PHOTO_MIGRATE_ON_START: 'false',
      FITAPP_JWT_SECRET: jwtSecret, FITAPP_SAFE_LOG: 'true',
      FIT_NATIVE_UPDATES_ENABLED: 'true', FIT_NATIVE_UPDATES_DIR: api,
      FIT_NATIVE_UPDATES_APPLICATION_ID: trust.applicationId, FIT_NATIVE_UPDATES_API_ORIGIN: trust.apiOrigin,
      FIT_NATIVE_UPDATES_TRUST_EPOCH: String(trust.trustEpoch), FIT_NATIVE_UPDATES_SIGNER_SHA256: trust.signerSha256,
      FIT_NATIVE_UPDATES_PUBLIC_KEYS: trust.manifestKeys.join(','),
    },
  })
  const exited = once(server, 'exit')
  const request = (path, options = {}) => fetch(origin + '/api/' + path,
    { redirect: 'error', signal: AbortSignal.timeout(60_000), ...options })
  try {
    for (let i = 0; ; i++) {
      requireThat(i < 360 && server.exitCode === null, '隔离后端启动失败')
      const ready = await request('native-updates/stable').catch(() => null)
      if (ready) {
        requireThat(ready.status === 200 && (await ready.json()).code === 401, '匿名请求未拒绝')
        break
      }
      await delay(250)
    }
    return await run(request, { server, port })
  } finally {
    if (server.exitCode === null) server.kill()
    const timer = setTimeout(() => server.kill('SIGKILL'), 15_000)
    try { await exited } finally { clearTimeout(timer) }
  }
}

export async function smoke({ config, bundle }) {
  const { root, environment, trust } = config
  requireThat(environment === 'isolated', '仅支持隔离环境')
  checkTrust(trust)
  const { api, state } = paths(root)
  const { audience, authEpoch, paused, current } = load(state)
  const hex = v => typeof v === 'string' && /^[0-9a-f]{32}$/.test(v)
  requireThat(paused === false && current && audience.length === 1 && hex(audience[0]) && hex(authEpoch),
    '需要演练通道与单个合成邀请')
  const expected = apkDigest(join(bundle, 'app.apk'))
  const manifest = parseJson(read(join(bundle, 'manifest.json')))
  const jar = backend()
  return disposable(async env => {
    const base = dirname(env.FIT_TEST_DATADIR)
    const cwd = join(base, 'http')
    const setup = join(base, 'setup')
    mkdirSync(cwd, { mode: 0o700 })
    mkdirSync(setup, { mode: 0o700 })
    prepare(env, setup, jar)
    const admission = connect('admission', {}, env)
    return withServer(env, jar, cwd, api, trust, async request => {
      const identity = { username: 'isolated_http', password: randomBytes(16).toString('hex') }
      async function account(action, data = identity, token) {
        const headers = { 'Content-Type': 'application/json' }
        if (token) headers.Authorization = 'Bearer ' + token
        const response = await request(action, { method: 'POST', headers, body: JSON.stringify(data) })
        const body = await response.json()
        requireThat(response.ok && body.code === 0, '隔离账号验证失败')
        return body.data
      }
      const register = await account('auth/register')
      const login = await account('auth/login')
      requireThat(Number.isSafeInteger(login.userId) && login.userId > 0 && login.userId === register.userId,
        '隔离账号编号不匹配')
      const path = 'native-updates/stable'
      const apk = path + '/' + current.sequence + '/apk'
      async function get(route, token, status, extra = {}) {
        const headers = { ...extra }
        if (token) headers.Authorization = 'Bearer ' + token
        const response = await request(route, { headers })
        requireThat(response.status === status && response.headers.get('cache-control') === 'private, no-store' &&
          response.headers.get('x-content-type-options') === 'nosniff', '更新响应状态或缓存策略错误')
        return response
      }
      async function json(route, token, status, code, extra) {
        const response = await get(route, token, status, extra)
        requireThat(response.headers.get('content-type')?.startsWith('application/json'), '清单或错误响应类型不符')
        const body = await response.json()
        requireThat(body.code === code, '业务状态不符')
        return body.data
      }
      for (const route of [path, apk]) {
        await json(route, null, 200, 401)
        await json(route, register.token, 200, 401)
        await json(route, login.token, 403, 403)
      }
      // 在一次性实例中重建与演练状态相同的合成映射，不修改校验器状态。
      admission("INSERT INTO native_update_grant VALUES (" + login.userId +
        ",X'" + audience[0] + "',X'" + authEpoch + "')")
      requireThat(isDeepStrictEqual(await json(path, login.token, 200, 0), manifest), 'HTTP 清单回读不一致')
      await json(apk, login.token, 416, 416, { Range: 'bytes=0-1' })
      const response = await get(apk, login.token, 200)
      requireThat(response.headers.get('content-type') === 'application/vnd.android.package-archive' &&
        response.headers.get('content-length') === String(expected.apkBytes) &&
        !response.headers.has('content-encoding'), 'HTTP 安装包类型或长度不符')
      const hash = createHash('sha256')
      let count = 0
      for await (const part of response.body) {
        count += part.length
        hash.update(part)
      }
      requireThat(count === expected.apkBytes && hash.digest('hex') === expected.apkSha256, 'HTTP 安装包回读不一致')
      await account('account/delete', identity, login.token)
      for (const route of [path, apk]) await json(route, login.token, 200, 401)
      requireThat(admission('SELECT COUNT(*) FROM native_update_grant') === '0', '注销后仍有映射')
      return { manifest: true, apk: true, denied: true, cascade: true }
    })
  })
}
