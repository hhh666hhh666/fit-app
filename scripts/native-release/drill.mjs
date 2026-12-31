// Local integration only. Deliberately uses disposable keys, a synthetic audience and
// self-reported build metadata. This is NOT the independent release collector or an approval.
import assert from 'node:assert/strict'
import { execFileSync } from 'node:child_process'
import { randomBytes } from 'node:crypto'
import { existsSync, mkdirSync, mkdtempSync, readFileSync, renameSync, rmSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join, resolve } from 'node:path'
import { execute } from './control/validator.mjs'
import { id } from './control/storage.mjs'
import { collect, treeDigest } from './build/collector.mjs'
import { initKey, loadKey, signAligned } from './sign/keys.mjs'
import { verifyApk } from './sign/apk.mjs'
import { saveNew, tool } from './sign/io.mjs'
import { initLedger, signBuild } from './sign/offline.mjs'
import { parseJson, sha256, signApproval, signBuildApproval, verifyManifest } from './sign/protocol.mjs'
import { seconds } from './sign/json.mjs'

const repo = resolve(import.meta.dirname, '../..')
const android = join(repo, 'android-native')
const args = process.argv.slice(2)
assert(args.every(a => ['--build', '--server', '--keep-apks', '--offline'].includes(a)))
if (!args.includes('--build')) {
  console.log('预演计划 · 仅使用临时密钥构建隔离包 0.1.2 和 0.1.3，另验异签、撤下和前向恢复。')
  console.log('显式传 --build 执行，可加 --server 验证本地后端、--offline 限定 Gradle 离线依赖。')
  process.exit(0)
}
const tmp = mkdtempSync(join(tmpdir(), 'fit-update-drill-'))
const exportDir = args.includes('--keep-apks') ? mkdtempSync(join(tmpdir(), 'fit-update-apks-')) : null
const tools = {
  javaHome: resolve(process.env.JAVA_HOME),
  buildTools: resolve(process.env.ANDROID_HOME, 'build-tools', '34.0.0'),
}
function secret(type) {
  const dir = join(tmp, id())
  const pass = randomBytes(24).toString('hex')
  const pin = initKey(dir, pass, type, tools)
  return { dir, pass, pin, key: type === 'apk' ? null : loadKey(dir, pass, type) }
}
function file(raw) {
  const path = join(tmp, id())
  saveNew(path, raw)
  return path
}
function snapshot() {
  return sha256(JSON.stringify([
    treeDigest(join(android, 'app/src')), treeDigest(join(android, 'gradle')),
    ...['app/build.gradle.kts', 'build.gradle.kts', 'gradle.properties', 'settings.gradle.kts', 'CHANGELOG.md']
      .map(name => sha256(readFileSync(join(android, name)))),
  ]))
}
function build(code, properties) {
  const dir = join(android, 'app/build/outputs/apk/updateTest')
  // Keep any earlier local assembly; the collector must never scan its output.
  if (existsSync(dir)) renameSync(dir, dir + '-prior-' + id())
  const command = ['-classpath', 'gradle/wrapper/gradle-wrapper.jar', 'org.gradle.wrapper.GradleWrapperMain',
    '--no-daemon', '--no-build-cache', '--max-workers=2', '-Pkotlin.compiler.execution.strategy=in-process',
    '-Dorg.gradle.jvmargs=-Xmx1900m -XX:MaxMetaspaceSize=640m -Dfile.encoding=UTF-8',
    '-PupdateTestTrust=' + properties, '-PupdateTestCode=' + code, ':app:assembleUpdateTest']
  if (code === 2) command.push(':app:testUpdateTestUnitTest')
  if (args.includes('--offline')) command.push('--offline')
  execFileSync(join(tools.javaHome, 'bin/java'), command, { cwd: android, windowsHide: true, stdio: 'inherit' })
  return dir
}

async function drill() {
  const apk = secret('apk'), manifest = secret('manifest'), reserve = secret('reserve')
  const receiptKey = secret('receipt'), authorize = secret('approval'), activate = secret('approval')
  const audience = secret('approval'), resume = secret('approval')
  if (exportDir) console.log('演练 APK 签名证书 SHA-256', apk.pin)
  const identity = {
    applicationId: 'com.fitapp.nativeapp.updateTest', apiOrigin: 'https://updates.test.invalid',
    trustEpoch: 1, signerSha256: apk.pin,
  }
  const trust = {
    ...identity, manifestKeys: [manifest.pin, reserve.pin], receiptKey: receiptKey.pin,
    approvalKey: activate.pin, signingApprovalKey: authorize.pin,
  }
  const config = { root: join(tmp, 'channel'), environment: 'isolated', trust, tools,
    resumeKey: resume.pin, audienceKey: audience.pin }
  const grant = id()
  const run = (...params) => execute(config, params, { verifyApk, verifyAudience(dir, grants, epoch) {
    assert.deepEqual(grants, [grant])
    assert.equal(readFileSync(join(dir, 'migration.ready'), 'utf8'), epoch)
  } })
  function approve(action, ...params) {
    const challenge = run('challenge', action, ...params)
    const key = action === 'audience' ? audience : action.startsWith('resume') ? resume : activate
    return run('submit', file(signApproval(challenge, key.key)))
  }
  const properties = file('apiOrigin=' + trust.apiOrigin + '\nsignerSha256=' + apk.pin +
    '\nmanifestKeys=' + trust.manifestKeys.join(',') + '\n')
  const ledger = join(tmp, 'ledger')
  initLedger(ledger, trust)
  run('init')
  saveNew(join(config.root, 'public/migration.ready'), run('inspect').authEpoch)
  approve('audience', file(JSON.stringify([grant])))
  approve('resume-empty')
  const sourceCommit = execFileSync('git', ['rev-parse', 'HEAD'], { cwd: repo, encoding: 'utf8', windowsHide: true }).trim()
  for (const versionCode of [2, 3]) {
    const before = snapshot()
    const directory = build(versionCode, properties)
    const target = join(tmp, id())
    mkdirSync(target)
    const buildIdentity = { ...identity, versionCode, versionName: '0.1.' + versionCode, sourceCommit }
    const approved = {
      ...buildIdentity, schema: 1, keyId: receiptKey.pin.split(':')[0], taskId: id(), approvalId: id(),
      sourceSha256: before, recipeSha256: sha256(readFileSync(import.meta.filename)),
      dependenciesSha256: treeDigest(join(android, 'gradle')),
      environmentSha256: sha256('simulated-' + process.platform + '-' + process.version),
      ciRun: process.env.GITHUB_RUN_ID || '1', minSdk: 26, notes: '验证隔离环境的应用内升级。',
    }
    const handoff = collect({ directory, target, approved, before, after: snapshot(), privateKey: receiptKey.key })
    const now = seconds()
    const approval = signBuildApproval({
      schema: 1, keyId: authorize.pin.split(':')[0], action: 'sign', environment: 'isolated',
      approvalId: approved.approvalId, jobId: approved.taskId, receiptSha256: sha256(handoff.receipt),
      ...buildIdentity, channel: 'stable', sequence: BigInt(versionCode), manifestKeyId: manifest.pin.split(':')[0],
      issuedAt: now, expiresAt: now + 600,
    }, authorize.key)
    const request = { ...handoff, ledger, approval, trust, tools, apkDir: apk.dir, apkPass: apk.pass,
      manifestDir: manifest.dir, manifestPass: manifest.pass }
    const bundle = signBuild(request)
    assert.throws(() => signBuild(request))
    const bytes = readFileSync(join(bundle, 'app.apk'))
    const signed = readFileSync(join(bundle, 'manifest.json'))
    const payload = verifyManifest(signed, trust)
    assert.equal(payload.apkSha256, sha256(bytes))
    if (exportDir) {
      saveNew(join(exportDir, versionCode + '.apk'), bytes)
      saveNew(join(exportDir, versionCode + '.json'), signed)
    }
    if (versionCode === 3) {
      const bad = secret('apk')
      const aligned = join(tmp, 'aligned.apk'), wrong = join(tmp, 'other.apk')
      tool(tools, 'zipalign', ['-p', '4', handoff.apk, aligned])
      signAligned(tools, aligned, wrong, bad.dir, bad.pass, bad.pin)
      const other = readFileSync(wrong)
      assert.throws(() => verifyApk(wrong, { ...payload, apkBytes: other.length, apkSha256: sha256(other) }, trust, tools))
      if (exportDir) saveNew(join(exportDir, '3-other.apk'), other)
    }
    run('stage', bundle)
    approve('activate', String(versionCode))
    assert.equal(run('inspect').current.apkSha256, payload.apkSha256)
    console.log('演练签验与切换通过', approved.versionName, bytes.length, payload.apkSha256)
    if (versionCode === 2) {
      run('pause')
      approve('withdraw')
      assert.equal(run('inspect').current, null)
      assert.throws(() => run('challenge', 'activate', '2'))
      approve('resume-empty')
    } else if (args.includes('--server')) {
      const { smoke } = await import('./it/server.mjs')
      console.log('隔离 HTTP 接口', await smoke({ config, bundle }))
    }
  }
  const old = run('inspect')
  run('pause')
  assert.equal(run('inspect').paused, true)
  assert.equal(old.current.apkSha256, parseJson(readFileSync(join(config.root, 'public/state.json'))).current.apkSha256)
  if (exportDir) console.log('仅供模拟器验证的演练样本', exportDir)
}

try { await drill() } finally {
  // Only the freshly created random scratch tree is removed. No imported paths or user data.
  rmSync(tmp, { recursive: true, force: true, maxRetries: 3 })
}
