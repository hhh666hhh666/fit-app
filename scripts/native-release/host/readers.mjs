/** H2 合成读实例。每个岗位独占一个断网容器、临时数据库及私有控制管道。 */
import assert from 'node:assert/strict'
import { randomBytes } from 'node:crypto'
import { once } from 'node:events'
import { fstatSync, lstatSync, mkdirSync, readdirSync } from 'node:fs'
import { createConnection, createServer } from 'node:net'
import { dirname, isAbsolute, join } from 'node:path'
import { createInterface } from 'node:readline'
import { apkDigest, commit, copyBundle, id, initialize, paths, read, reconcile } from '../control/storage.mjs'
import { disposable } from '../db/disposable.mjs'
import { connect } from '../db/roles.mjs'
import { prepare } from '../db/setup.mjs'
import { verifyHttps } from '../https/policy.mjs'
import { withServer } from '../it/server.mjs'
import { saveNew } from '../sign/io.mjs'
import { checkAppMode, checkTrust, parseJson, sha256, verifyManifest } from '../sign/protocol.mjs'

const { FIT_HOST_ROLE: role, FIT_IT_JAR: jar } = process.env
const preflight = role === 'preflight'
const stages = preflight ? ['A', 'B', 'C'] : ['paused', 'empty', 'B', 'C']
const reply = value => process.stdout.write(JSON.stringify(value) + '\n')

function checkContainer() {
  assert(process.platform === 'linux' && process.versions.node.startsWith('24.') && process.argv.length === 2)
  assert(process.env.FIT_HOST_LAB === 'synthetic' && (preflight || role === 'main'))
  assert(process.geteuid() !== 0 && process.cwd() === '/task' && isAbsolute(jar))
  assert.deepEqual(readdirSync('/sys/class/net'), ['lo'])
  const dir = lstatSync('/bridge')
  assert(dir.isDirectory() && dir.uid === process.geteuid() && (dir.mode & 0o7777) === 0o700)
  assert.deepEqual(readdirSync('/bridge'), [])
  for (const fd of [0, 1]) {
    const pipe = fstatSync(fd)
    assert(pipe.isFIFO() || pipe.isSocket())
  }
  process.umask(0o077)
}

// 只投影本岗位可见的合成材料。原件、签名账本及正常通道均不受写入。
function channel(base) {
  const { roundId, httpsSha256, oldTrust, newTrust } = parseJson(read('/fixture/round.json'))
  for (const trust of [oldTrust, newTrust]) checkAppMode(trust, true)
  assert(oldTrust.trustEpoch === 1 && oldTrust.manifestKeys.length === 2 &&
    newTrust.trustEpoch === 2 && newTrust.manifestKeys.length === 2 &&
    oldTrust.apiOrigin === newTrust.apiOrigin && oldTrust.signerSha256 === newTrust.signerSha256)
  const manifestKeys = [...oldTrust.manifestKeys, ...newTrust.manifestKeys]
  checkTrust({ ...oldTrust, manifestKeys })
  const https = read('/fixture/https.json', 16384)
  const check = () => verifyHttps(https, { roundId, httpsSha256, apiOrigin: oldTrust.apiOrigin, manifestKeys })
  const target = paths(join(base, 'channel'), 'https')
  const authEpoch = id(), grant = id()
  initialize(target)
  saveNew(join(target.api, 'migration.ready'), authEpoch)
  let generation = 0
  function activate(stage) {
    check()
    const trust = stage === 'A' ? oldTrust : newTrust
    let current = null
    if (stage !== 'paused' && stage !== 'empty') {
      const source = join('/fixture', stage)
      const raw = read(join(source, 'manifest.json'))
      const { sequence, apkBytes, apkSha256, sourceCommit } = verifyManifest(raw, trust)
      assert(sourceCommit === '0'.repeat(40) && sequence === BigInt(20 + 'ABC'.indexOf(stage)))
      const dest = join(target.releases, String(sequence))
      mkdirSync(dest)
      copyBundle(source, dest, true)
      assert.deepEqual(apkDigest(join(dest, 'app.apk')), { apkBytes, apkSha256 })
      current = { sequence, apkSha256, manifestSha256: sha256(raw) }
    }
    const state = { schema: 1, paused: stage === 'paused', authEpoch, audience: [grant],
      generation: ++generation, pending: null, current }
    commit(target, state, () => {})
    reconcile(target, state)
    return trust
  }
  return { api: target.api, grant, authEpoch, activate }
}

async function register(request, admission) {
  const identity = { username: 'host_' + id().slice(0, 16), password: id() }
  const response = await request('auth/register', { method: 'POST',
    headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(identity) })
  const body = await response.json()
  assert(response.ok && body.code === 0 && Number.isSafeInteger(body.data.userId) && body.data.userId > 0)
  admission?.(body.data.userId)
  return identity
}

// 内层代理每个请求新建连接。收到 Spring 首个响应字节才记入 counts。
function bridge(port, index, stats) {
  return createServer(client => {
    stats.accepts[index]++
    stats.clients.add(client)
    client.on('error', () => client.destroy())
    client.once('close', () => {
      stats.clients.delete(client)
      if (stats.held === client) stats.held = null
    })
    if (stats.holdNext) {
      // 仅用于预检准备期的在途反例。丢弃全部字节，不连接后端，也没有恢复提交的命令。
      stats.holdNext = false
      client.once('data', () => { stats.held = client })
      return
    }
    const upstream = createConnection({ host: '127.0.0.1', port })
    upstream.once('data', () => { stats.counts[index]++ })
    upstream.on('error', () => client.destroy())
    client.once('close', () => upstream.destroy())
    client.pipe(upstream).pipe(client)
  })
}

async function run(env) {
  const root = dirname(env.FIT_TEST_DATADIR)
  const setup = join(root, 'setup')
  const slots = preflight ? [0] : [0, 1]
  const cwd = slots.map(i => join(root, 'reader-' + i))
  for (const dir of [setup, ...cwd]) mkdirSync(dir)
  const view = channel(root)
  const { api, grant, authEpoch } = view
  let stage = stages[0], trust = view.activate(stage)
  prepare(env, setup, jar)
  const admission = connect('admission', {}, env)
  const revoke = () => {
    const left = admission(`DELETE FROM native_update_grant WHERE grant_id=X'${grant}' AND auth_epoch=X'${authEpoch}';
      SELECT COUNT(*) FROM native_update_grant`)
    assert.equal(left, '0')
  }
  const service = connect('service', { audit: true }, env)
  const jwt = randomBytes(48).toString('hex')
  const input = createInterface({ input: process.stdin, terminal: false })
  const commands = input[Symbol.asyncIterator]()
  const stats = { clients: new Set(), accepts: slots.map(() => 0), counts: slots.map(() => 0) }
  const ports = [], boots = []
  let initial = true

  function state() {
    const [workouts, diaries, trash] = service(`SELECT (SELECT COUNT(*) FROM workout),
      (SELECT COUNT(*) FROM diary_entry), (SELECT COUNT(*) FROM trash_item)`).split('\t').map(Number)
    assert([workouts, diaries, trash].every(Number.isSafeInteger))
    return { stage, ports, boots, accepts: stats.accepts, counts: stats.counts, workouts, diaries, trash,
      active: stats.clients.size, holding: !!stats.held }
  }

  async function serve(request, reader) {
    const listeners = []
    try {
      let credentials
      if (initial) {
        const invited = await register(request, user => {
          admission(`INSERT INTO native_update_grant VALUES (${user},X'${grant}',X'${authEpoch}')`)
        })
        credentials = { invited, uninvited: await register(request) }
        initial = false
      }
      for (const i of slots) {
        const listener = bridge(ports[i], i, stats)
        listeners.push(listener)
        listener.listen('/bridge/r' + (i + 1) + '.sock')
        await once(listener, 'listening')
        listener.on('error', fatal)
      }
      reply({ ...state(), ...credentials })
      credentials = undefined
      while (true) {
        const { value, done } = await commands.next()
        assert(!done)
        const cmd = parseJson(value)
        assert.deepEqual(Object.keys(cmd).sort(), cmd.op === 'stage' ? ['op', 'stage'] : ['op'])
        if (cmd.op === 'close' || cmd.op === 'restart') return cmd.op
        if (cmd.op === 'fault') {
          // Final synthetic fault, scoped to this child in this disposable preflight container.
          assert(preflight && stage === 'C' && reader.exitCode === null)
          reply({ interrupting: true })
          assert(reader.kill('SIGKILL'))
          await once(reader, 'exit')
          throw Error('意外退出未关闭服务')
        }
        if (cmd.op === 'hold') {
          assert(stage === 'A' && !stats.holdNext && !stats.clients.size)
          stats.holdNext = true
        } else if (cmd.op === 'stage') {
          assert(!stats.clients.size && !stats.holdNext && stages[stages.indexOf(stage) + 1] === cmd.stage)
          // 先完整关闭旧代的转发和 Spring 进程，再换代。
          if (stage === 'A') return 'rotate'
          stage = cmd.stage
          view.activate(stage)
        } else if (cmd.op === 'revoke') revoke()
        else assert.equal(cmd.op, 'state')
        reply(state())
      }
    } finally {
      stats.holdNext = false
      for (const client of stats.clients) client.destroy()
      await Promise.all(listeners.map(listener => new Promise(resolve => listener.close(resolve))))
    }
  }

  // 读实例意外退出时立即终止该容器的入口进程，供外层监护撤权。仅显式指令允许重建。
  function fatal() { process.exit(1) }
  function start(i) {
    return withServer(env, jar, cwd[i], api, trust, async (request, { server, port }) => {
      server.once('exit', fatal)
      boots[i] = id()
      ports[i] = port
      try {
        return await (i + 1 < slots.length ? start(i + 1) : serve(request, server))
      } finally {
        server.off('exit', fatal)
      }
    }, jwt)
  }

  try {
    while (true) {
      const action = await start(0)
      if (action === 'close') break
      if (action === 'rotate') {
        stage = 'B'
        trust = view.activate(stage)
      }
    }
  } finally {
    input.close()
    revoke()
  }
}

try {
  checkContainer()
  await disposable(run)
  reply({ closed: true })
} catch {
  reply({ error: 'readers' })
  process.exitCode = 1
}
