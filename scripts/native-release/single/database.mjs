/** 单机演练的一次性业务库和回环读端。外层负责先关闭设备入口并核清写入。 */
import { spawnSync } from 'node:child_process'
import { randomBytes } from 'node:crypto'
import { mkdirSync, readdirSync, renameSync, unlinkSync } from 'node:fs'
import { delimiter, dirname, join } from 'node:path'
import { apkDigest, copyBundle, digest, id, read } from '../control/storage.mjs'
import { disposableSingle } from '../db/disposable.mjs'
import { connect } from '../db/roles.mjs'
import { prepare } from '../db/setup.mjs'
import { withServer } from '../it/server.mjs'
import { checkDirectory, readFile, saveNew } from '../sign/io.mjs'
import { requireThat, sha256, stringify } from '../sign/json.mjs'
import { checkTrust, httpsApp, verifyManifest } from '../sign/protocol.mjs'
import { extractBackend } from './source.mjs'

// 与本轮 Android 使用同一提交。仅在空目录离线构建，不接受已有 JAR 或自定义 Maven 选项。
function backend(base, env, sourceCommit) {
  const job = join(base, 'build')
  mkdirSync(job, { mode: 0o700 })
  const source = extractBackend(job)
  requireThat(source.sourceCommit === sourceCommit, '单机前后端源码提交不一致')
  const cwd = join(job, 'backend')
  const target = join(cwd, 'target')
  const javaHome = process.env.JAVA_HOME
  checkDirectory(javaHome)
  env.PATH = join(javaHome, 'bin') + delimiter + env.PATH
  const windows = process.platform === 'win32'
  const command = windows ? join(env.SystemRoot, 'System32/cmd.exe') : 'mvn'
  const args = windows ? ['/d', '/s', '/c', 'mvn.cmd'] : []
  const result = spawnSync(command, [...args, '-o', '-B', '-q', '-Dmaven.test.skip=true', 'package'], {
    cwd, windowsHide: true, timeout: 300_000, stdio: 'ignore',
    env: { PATH: env.PATH, SystemRoot: env.SystemRoot, JAVA_HOME: javaHome, MAVEN_SKIP_RC: 'true',
      TEMP: job, TMP: job, TMPDIR: job },
  })
  requireThat(result.status === 0, '本轮后端 JAR 离线构建失败')
  const jars = readdirSync(target).filter(name => /^fit-app-server-[\w.-]+\.jar$/.test(name))
  requireThat(jars.length === 1, '本轮后端 JAR 不唯一')
  const jar = join(target, jars[0])
  const hash = () => sha256(readFile(jar, 256 * 1024 * 1024))
  const fingerprint = hash()
  return () => {
    source.check()
    requireThat(hash() === fingerprint, '本轮 JAR 已变化')
    return jar
  }
}

// 只生成 Spring 读取的公开视图。旧代停止后才可换版。B 连临时发布副本也不生成。
function channel(base, grant, authEpoch) {
  const api = join(base, 'public')
  const releases = join(api, 'releases')
  const state = join(api, 'state.json')
  const first = join(releases, '20')
  for (const path of [api, releases]) mkdirSync(path, { mode: 0o700 })
  saveNew(join(api, 'migration.ready'), authEpoch)
  let previous
  function activate(stage, { directory, trust, apkSha256, manifestSha256, sequence, versionCode }) {
    const generation = 'ABC'.indexOf(stage) + 1
    checkTrust(trust)
    requireThat(trust.applicationId === httpsApp && trust.apiOrigin === 'https://127.0.0.1:19443' &&
      trust.manifestKeys.length === 2 && trust.trustEpoch === (stage === 'A' ? 1 : 2) &&
      versionCode === generation + 1 && sequence === BigInt(generation + 19), '读端版本或目标错误')
    if (previous) {
      requireThat(trust.signerSha256 === previous.signerSha256, '安装签名变化')
      if (stage === 'B') checkTrust({ ...trust, manifestKeys: [...previous.manifestKeys, ...trust.manifestKeys] })
      else requireThat(digest(trust.manifestKeys) === digest(previous.manifestKeys), '第二代清单公钥变化')
      unlinkSync(state)
      if (stage === 'B') renameSync(first, join(base, 'retired-A'))
    }
    let current = null
    if (stage !== 'B') {
      const dest = join(releases, String(sequence))
      mkdirSync(dest, { mode: 0o700 })
      copyBundle(directory, dest, true)
      const raw = read(join(dest, 'manifest.json'))
      const body = verifyManifest(raw, trust)
      const apk = apkDigest(join(dest, 'app.apk'))
      requireThat(body.sourceCommit === '0'.repeat(40) && body.sequence === sequence &&
        body.versionCode === versionCode && sha256(raw) === manifestSha256 &&
        apk.apkBytes === body.apkBytes && apk.apkSha256 === body.apkSha256 && apk.apkSha256 === apkSha256,
      '临时读端副本与本轮原件不符')
      current = { sequence, apkSha256, manifestSha256 }
    }
    const view = { schema: 1, generation, current, paused: false, authEpoch, audience: [grant], pending: null }
    const data = { ...view, snapshotSha256: digest(view) }
    saveNew(state, stringify({ ...data, checksum: digest(data) }))
    previous = trust
  }
  async function missingA(run) {
    const file = join(first, 'app.apk')
    const hidden = join(base, 'withheld.apk')
    renameSync(file, hidden)
    try { return await run() } finally { renameSync(hidden, file) }
  }
  return { api, activate, missingA }
}

// 释放回调并等到 withServer 确认进程退出后，才能复用业务目录。
async function start(env, jar, cwd, api, trust, jwt) {
  const ready = Promise.withResolvers()
  const stop = Promise.withResolvers()
  const done = withServer(env, jar, cwd, api, trust, (request, { server, port }) => {
    ready.resolve({
      port, request,
      alive: () => server.exitCode === null && server.signalCode === null && !server.killed,
      async close() { stop.resolve(); await done },
    })
    return stop.promise
  }, jwt)
  done.catch(ready.reject)
  return ready.promise
}

async function register(request, credentials) {
  const response = await request('auth/register', { method: 'POST',
    headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(credentials) })
  const body = await response.json()
  requireThat(response.ok && body.code === 0 && Number.isSafeInteger(body.data?.userId) && body.data.userId > 0,
    '本轮合成账号注册失败')
  return body.data.userId
}

// 在同一只读快照内对账。MySQL 只返回计数、归属检查结果和有序的逐行摘要。
function monitor(service, user, grant, authEpoch) {
  let baseline
  return function counts() {
    const [header, ...rows] = service(`
      START TRANSACTION WITH CONSISTENT SNAPSHOT, READ ONLY;
      SELECT (SELECT COUNT(*) FROM user)=1 AND (SELECT COUNT(*) FROM native_update_grant)=1
        AND EXISTS (SELECT 1 FROM native_update_grant WHERE user_id=${user}
          AND grant_id=X'${grant}' AND auth_epoch=X'${authEpoch}')
        AND NOT EXISTS (SELECT 1 FROM workout WHERE user_id<>${user})
        AND NOT EXISTS (SELECT 1 FROM workout_block b LEFT JOIN workout w ON w.id=b.workout_id WHERE w.id IS NULL)
        AND NOT EXISTS (SELECT 1 FROM workout_block b LEFT JOIN workout_set s ON b.id=s.block_id WHERE s.id IS NULL)
        AND NOT EXISTS (SELECT 1 FROM workout_set s LEFT JOIN workout_block b ON b.id=s.block_id WHERE b.id IS NULL)
        AND NOT EXISTS (SELECT 1 FROM trash_item),
        (SELECT COUNT(*) FROM workout), (SELECT COUNT(*) FROM workout_set), (SELECT COUNT(*) FROM diary_entry);
      SELECT SHA2(JSON_ARRAY(w.id,w.user_id,w.plan_id,w.title,w.started_at,w.duration_sec,w.calories,
        w.total_volume,w.note,w.created_at,w.updated_at,b.id,b.workout_id,b.exercise_id,b.exercise_name,
        b.sort_order,b.created_at,s.id,s.block_id,s.set_index,s.weight,s.reps,s.floors,s.pr,s.duration_sec,s.created_at),256)
        FROM workout w JOIN workout_block b ON w.id=b.workout_id JOIN workout_set s ON b.id=s.block_id
        ORDER BY w.id,b.id,s.id;
      COMMIT;
    `).split('\n')
    const [valid, workouts, sets, diaries] = header.split('\t').map(Number)
    requireThat(valid === 1 && [workouts, sets, diaries].every(Number.isSafeInteger) &&
      rows.length === sets && rows.every(row => /^[0-9a-f]{64}$/.test(row)), '账号、邀请或训练归属异常')
    requireThat(diaries === 0 && (workouts === 0 && sets === 0 || workouts === 1 && sets > 0), '训练或日记数量异常')
    const fingerprint = digest(rows)
    if (baseline) requireThat(fingerprint === baseline, '训练与 A 基准不符')
    else if (workouts === 1) baseline = fingerprint
    return { workouts, sets, diaries }
  }
}

export async function withDatabase({ root, verify }, run) {
  return disposableSingle(root, async (env, mysqlAlive) => {
    const base = dirname(env.FIT_TEST_DATADIR)
    const verifiedJar = backend(base, env, verify.sourceCommit)
    const setup = join(base, 'setup'), cwd = join(base, 'http')
    for (const dir of [setup, cwd]) mkdirSync(dir, { mode: 0o700 })
    prepare(env, setup, verifiedJar())
    const admission = connect('admission', {}, env)
    const service = connect('service', { audit: true }, env)
    const grant = id(), authEpoch = id(), jwt = randomBytes(48).toString('hex')
    const view = channel(base, grant, authEpoch)
    const credentials = { username: 'r9' + id().slice(0, 10), password: randomBytes(12).toString('hex') }
    let stage = 'A', reader, switching = false
    const alive = () => mysqlAlive() && (switching || reader?.alive() === true)
    async function open() {
      const bundle = await verify(stage)
      view.activate(stage, bundle)
      return start(env, verifiedJar(), cwd, view.api, bundle.trust, jwt)
    }
    try {
      reader = await open()
      const user = await register(reader.request, credentials)
      admission(`INSERT INTO native_update_grant VALUES (${user},X'${grant}',X'${authEpoch}')`)
      const counts = monitor(service, user, grant, authEpoch)
      requireThat(counts().workouts === 0, '本轮初始训练不为空')
      return await run({
        credentials, alive, get port() { return reader.port },
        async counts() {
          requireThat(alive() && !switching, '读端不可用')
          return counts()
        },
        async missingA(fn) {
          requireThat(stage === 'A' && alive() && !switching, '仅支持 A 缺件验证')
          return view.missingA(fn)
        },
        async advance(next) {
          requireThat(alive() && !switching && (stage === 'A' && next === 'B' || stage === 'B' && next === 'C'),
            '禁止跳版或回退')
          requireThat(counts().workouts === 1, '缺少 A 训练基准')
          switching = true
          try {
            await reader.close()
            stage = next
            reader = await open()
            counts()
          } finally {
            switching = false
          }
          requireThat(alive(), '读端切换失败')
        },
      })
    } finally {
      try { await reader?.close() } finally {
        requireThat(mysqlAlive(), '本轮数据库已退出，邀请撤销未确认')
        const left = admission(`DELETE FROM native_update_grant WHERE grant_id=X'${grant}' AND auth_epoch=X'${authEpoch}';
          SELECT COUNT(*) FROM native_update_grant`)
        requireThat(left === '0', '本轮邀请撤销未确认')
      }
    }
  })
}
