// End-to-end *local* rehearsal, not a trusted builder, a production publisher or device evidence.
import assert from 'node:assert/strict'
import { execFileSync } from 'node:child_process'
import { randomBytes } from 'node:crypto'
import { existsSync, mkdtempSync, readFileSync, renameSync, rmSync } from 'node:fs'
import { join, resolve } from 'node:path'
import { tmpdir } from 'node:os'
import { collect, treeDigest } from '../build/collector.mjs'
import { repairRecipeDigest } from '../build/recipe.mjs'
import { id } from '../control/storage.mjs'
import { verifyApk } from '../sign/apk.mjs'
import { readFile, saveNew } from '../sign/io.mjs'
import { initKey, loadKey } from '../sign/keys.mjs'
import { parseJson, seconds, sha256, stringify } from '../sign/json.mjs'
import { httpsApp, ordinaryApp, signApproval, signBuildApproval, verifyManifest } from '../sign/protocol.mjs'
import { coordinator, registrationHash } from './coordinator.mjs'
import { approveTransition, challenge, handoff } from './handoff.mjs'
import { makeFault, makePlan } from './plan.mjs'
import { simulatedGates } from './simulated-gates.mjs'
import { initWitness } from './witness.mjs'
import { httpsBinding, repairRole } from './registration.mjs'
import { verifyHttps } from '../https/policy.mjs'
import { createHttpsFixture } from '../https/fixture.mjs'

const repo = resolve(import.meta.dirname, '../../..')
const android = join(repo, 'android-native')
const args = process.argv.slice(2)
const withServer = args.includes('--server')
const withHttps = args.includes('--https')
if (!args.length) {
  console.log('仅隔离演练。--synthetic 使用不可运行的夹具，--build 离线构建三版并用 Kotlin 客户端核对签后原件。可加 --https 演练专用策略，--server 另在本机 HTTP 逐版验证服务。')
  process.exit(0)
}
assert(args.length === 1 + Number(withServer) + Number(withHttps) && ['--synthetic', '--build'].includes(args[0]))
const realBuild = args[0] === '--build'
const tools = {
  javaHome: resolve(process.env.JAVA_HOME),
  buildTools: resolve(process.env.ANDROID_HOME, 'build-tools', '34.0.0'),
}
const sourceCommit = execFileSync('git', ['rev-parse', 'HEAD'], { cwd: repo, encoding: 'utf8' }).trim()
const tmp = mkdtempSync(join(tmpdir(), 'fit-repair-'))
const directory = () => mkdtempSync(join(tmp, 'artifact-'))
const file = raw => { const path = join(tmp, id()); saveNew(path, raw); return path }
const snapshot = () => sha256(stringify([treeDigest(join(android, 'app/src')), treeDigest(join(android, 'gradle')),
  ...(withHttps ? [sha256(readFileSync(join(repo, 'scripts/native-release/https/Certificates.java')))] : []),
  ...['app/build.gradle.kts', 'build.gradle.kts', 'gradle.properties', 'settings.gradle.kts', 'CHANGELOG.md']
    .map(name => sha256(readFileSync(join(android, name))))]))

function secret(role) {
  const dir = join(tmp, id())
  const pass = randomBytes(24).toString('hex')
  const pin = initKey(dir, pass, role, tools)
  return { dir, pass, pin, key: role === 'apk' ? null : loadKey(dir, pass, role) }
}

function pins(trust) {
  return 'apiOrigin=' + trust.apiOrigin + '\nsignerSha256=' + trust.signerSha256 +
    '\nmanifestKeys=' + trust.manifestKeys.join(',') + '\ntrustEpoch=' + trust.trustEpoch + '\n'
}

function gradle(...tasks) {
  const command = ['-classpath', 'gradle/wrapper/gradle-wrapper.jar', 'org.gradle.wrapper.GradleWrapperMain',
    '--offline', '--no-daemon', '--no-build-cache', '--no-configuration-cache', '--max-workers=2',
    '-Pkotlin.compiler.execution.strategy=in-process',
    '-Dorg.gradle.jvmargs=-Xmx1900m -XX:MaxMetaspaceSize=640m -Dfile.encoding=UTF-8', ...tasks]
  execFileSync(join(tools.javaHome, 'bin/java'), command, { cwd: android, windowsHide: true, stdio: 'inherit' })
}

function httpsArgs(repair, policy) {
  if (!policy) return []
  return ['-PupdateTestHttps=' + file(policy), '-PupdateTestHttpsSha256=' + repair.httpsSha256,
    '-PupdateTestHttpsRound=' + repair.roundId]
}

async function build(trust, repair, plan, versionCode, policy) {
  if (!realBuild) {
    const { synthetic } = await import('../sign/synthetic.mjs')
    const dir = directory()
    const apk = synthetic(directory(), tools, trust, repair, plan, policy)
    renameSync(apk, join(dir, 'app-updateTest-unsigned.apk'))
    return dir
  }
  const dir = join(android, 'app/build/outputs/apk/updateTest')
  if (existsSync(dir)) renameSync(dir, dir + '-prior-' + id())
  gradle('-PupdateTestTrust=' + file(pins(trust)), '-PupdateTestCode=' + versionCode,
    '-PupdateTestRepairRole=' + repair.role, ...(plan ? ['-PupdateTestRepairPlan=' + file(plan)] : []), ...httpsArgs(repair, policy),
    ...(policy && repair.role === 'B' ? [':app:testUpdateTestUnitTest'] : []), ':app:assembleUpdateTest')
  return dir
}

// Only public inputs cross into the JVM. The sole plan is inside the signed B APK.
function verifyClient(reg, rawX, policy) {
  const { ledger, oldTrust, newTrust, planSha256 } = reg
  const inputs = mkdtempSync(join(tmpdir(), 'fit-repair-client-'))
  try {
    for (const [role, sequence] of Object.entries({ A: '20', B: '21', C: '22' })) {
      const dir = join(ledger, sequence)
      saveNew(join(inputs, role + '.apk'), readFile(join(dir, 'app.apk'), 268435456))
      saveNew(join(inputs, role + '.json'), readFile(join(dir, 'manifest.json')))
    }
    saveNew(join(inputs, 'X.json'), rawX)
    saveNew(join(inputs, 'B.sha256'), planSha256)
    saveNew(join(inputs, 'old.properties'), pins(oldTrust))
    const current = join(inputs, 'current.properties')
    saveNew(current, pins(newTrust))
    gradle('-PupdateTestTrust=' + current, '-PupdateTestCode=4', '-PupdateTestRepairRole=C',
      '-PupdateTestRepairInputs=' + inputs, ...httpsArgs(reg, policy), ':app:verifyUpdateTestRepair')
  } finally {
    rmSync(inputs, { recursive: true, force: true, maxRetries: 3 })
  }
}

async function run() {
  const apk = secret('apk'), manifest = secret('manifest'), fault = secret('reserve')
  const next = secret('manifest'), spare = secret('reserve'), receipt = secret('receipt')
  const author = secret('approval'), activation = secret('approval'), resume = secret('approval')
  const audience = secret('approval')
  const oldTrust = {
    applicationId: withHttps ? httpsApp : ordinaryApp,
    apiOrigin: withHttps ? 'https://127.0.0.1:18443' : 'https://updates.test.invalid',
    signerSha256: apk.pin, receiptKey: receipt.pin, signingApprovalKey: author.pin, approvalKey: activation.pin,
    trustEpoch: 1, manifestKeys: [manifest.pin, fault.pin],
  }
  const newTrust = { ...oldTrust, trustEpoch: 2, manifestKeys: [next.pin, spare.pin] }
  const roundId = id(), rotationId = id(), grantId = id()
  // This disposable rehearsal does not open a distribution listener. A separate
  // connection test exercises the same validators with a non-deliverable test CA.
  const tls = withHttps && createHttpsFixture(directory(), { roundId, apiOrigin: oldTrust.apiOrigin })
  if (tls) tls.key.fill(0)
  const policy = tls ? tls.raw : undefined
  const mode = tls ? { httpsSha256: tls.httpsSha256 } : {}
  function recheckHttps(at) {
    if (policy) verifyHttps(policy, { roundId, ...mode, apiOrigin: oldTrust.apiOrigin,
      manifestKeys: [manifest, fault, next, spare, receipt, author, activation, resume, audience].map(k => k.pin) }, at)
  }
  recheckHttps()
  const root = join(tmp, 'channel')
  const reg = { ...mode, ...(policy && { httpsPolicy: policy }), root, ledger: join(tmp, 'ledger'), witnessRoot: join(tmp, 'witness'), tools, sourceCommit,
    oldTrust, newTrust, resumeKey: resume.pin, audienceKey: audience.pin, roundId, rotationId }
  // An in-memory checkpoint and simulated audience, never accepted as independent custody evidence.
  let tip = null
  const anchor = { get: () => tip, advance(before, after) {
    assert.equal(tip, before)
    tip = after
    return true
  } }
  initWitness(reg.witnessRoot, roundId, anchor, registrationHash(reg), reg)
  // The local simulator reuses APK verification only for identical, rehashed
  // bytes and identical expectations. The validator still reads all originals.
  const verified = new Set()
  let readiness, interruptAdoption = false
  const checks = {
    readiness: () => readiness,
    verifyAudience(dir, grants, epoch) {
      if (interruptAdoption && round.evidence().history.at(-1).type === 'intent') {
        throw Error('模拟承接登记后中断')
      }
      assert.deepEqual(grants, [grantId])
      assert.equal(readFileSync(join(dir, 'migration.ready'), 'utf8'), epoch)
    },
    verifyApk(path, body, trust, tools, repair, audit) {
      recheckHttps(audit?.at)
      assert.deepEqual(httpsBinding(repair), mode)
      const key = sha256(stringify([sha256(readFile(path, 268435456)), body, trust, repair, audit?.at ?? null]))
      if (!verified.has(key)) {
        verifyApk(path, body, trust, tools, repair, audit)
        verified.add(key)
      }
    },
  }
  let round = coordinator(reg, checks, anchor)
  function approve(action, ...params) {
    const req = round.control(['challenge', action, ...params])
    const role = action === 'audience' ? audience : action === 'resume-empty' ? resume : activation
    const approved = file(signApproval(req, role.key))
    if (readiness && (action === 'resume-empty' || action === 'activate')) {
      const held = readiness
      readiness = null
      assert.throws(() => round.control(['submit', approved]), /读服务/)
      readiness = held
    }
    return round.control(['submit', approved])
  }
  round.ledger('init')
  round.control(['init'])
  const { authEpoch } = round.inspect()
  saveNew(join(root, 'public/migration.ready'), authEpoch)
  approve('audience', file(stringify([grantId])))
  approve('resume-empty')

  async function publish(role, plan) {
    const versionCode = { A: 2, B: 3, C: 4 }[role]
    const sequence = BigInt(18 + versionCode)
    const trust = role === 'A' ? oldTrust : newTrust
    const signer = role === 'A' ? manifest : next
    const repair = repairRole(reg, versionCode - 2)
    recheckHttps()
    const before = snapshot()
    const dir = await build(trust, repair, plan, versionCode, policy)
    const { applicationId, apiOrigin, signerSha256, trustEpoch } = trust
    const identity = { applicationId, apiOrigin, signerSha256, trustEpoch, sourceCommit,
      versionCode, versionName: '0.1.' + versionCode }
    const approved = {
      ...identity, schema: 1, keyId: receipt.pin.split(':')[0], taskId: id(), approvalId: id(),
      sourceSha256: before, dependenciesSha256: treeDigest(join(android, 'gradle')),
      environmentSha256: sha256('simulated-' + process.platform + '-' + process.version),
      ciRun: process.env.GITHUB_RUN_ID || '1', minSdk: 26,
      notes: realBuild ? '验证隔离环境的应用内升级。' : 'Updates.',
    }
    approved.recipeSha256 = repairRecipeDigest(approved, trust, repair)
    const output = collect({ directory: dir, target: directory(), approved, before, after: snapshot(),
      privateKey: receipt.key, trust, tools, repair })
    const now = seconds()
    const approval = signBuildApproval({
      schema: 1, keyId: author.pin.split(':')[0], action: 'sign', environment: 'isolated',
      approvalId: approved.approvalId, jobId: approved.taskId, receiptSha256: sha256(output.receipt),
      ...identity, channel: 'stable', sequence, manifestKeyId: signer.pin.split(':')[0], issuedAt: now, expiresAt: now + 600,
    }, author.key)
    const bundle = round.sign({ ...output, approval, trust, apkDir: apk.dir, apkPass: apk.pass,
      manifestDir: signer.dir, manifestPass: signer.pass })
    const raw = readFile(join(bundle, 'manifest.json'))
    const item = verifyManifest(raw, trust)
    round.control(['stage', bundle])
    approve('activate', String(sequence))
    assert.equal(round.inspect().current.apkSha256, item.apkSha256)
    console.log('隔离演练激活', role, item.versionName, String(sequence), item.apkSha256)
    if (withServer) {
      const { smoke } = await import('../it/server.mjs')
      console.log('本机隔离服务逐版复验', role, await smoke({ config: { root, environment: 'isolated', trust }, bundle }))
    }
    return raw
  }

  const rawA = await publish('A')
  const checkedAt = seconds()
  const rawX = makeFault(rawA, oldTrust, fault.key, checkedAt)
  const bytes = makePlan({ ...reg, id: rotationId, rawA, rawX, now: checkedAt })
  assert.equal(parseJson(bytes).anomaly.sequence, 9223372036854775807n)
  round.control(['pause'])
  approve('withdraw')
  reg.plan = { rawA, rawX, checkedAt, bytes }
  reg.planSha256 = sha256(bytes)
  round = coordinator(reg, checks, anchor)
  const ledger = round.ledger('freeze')
  round.control(['freeze'])
  const control = round.inspect()
  reg.frozen = { ledger, control }
  const raw = handoff(reg, ledger, control, bytes)
  reg.handoffSha256 = sha256(raw)
  round = coordinator(reg, checks, anchor)
  function approvals(adopted) {
    const request = challenge(raw, adopted)
    const grant = role => approveTransition(reg, request, role, role === 'ledger' ? author.key : resume.key,
      sha256(stringify(request)))
    return { request, ledger: grant('ledger'), control: grant('control') }
  }
  const copied = structuredClone(reg)
  copied.frozen.control.instanceId = id()
  copied.handoffSha256 = sha256(handoff(copied, ledger, copied.frozen.control, bytes))
  assert.throws(() => coordinator(copied, checks, anchor).inspect(), /锁内冻结/)
  const proof = approvals(null)
  assert.throws(() => round.control(['adopt'], proof))
  round.ledger('adopt', proof)
  round = coordinator(reg, checks, anchor)
  assert.equal(round.ledger('adopt', proof).replay, true)
  assert.throws(() => approve('resume-empty'))
  // Losing the write after the external intent was registered burns that approval.
  interruptAdoption = true
  assert.throws(() => round.control(['adopt'], proof), /模拟承接登记后中断/)
  interruptAdoption = false
  assert.throws(() => round.inspect(), /待对账/)
  const pending = round.evidence().history.at(-1)
  round.reconcile(tip, (intent, changed) => {
    assert.equal(changed, false)
    assert.equal(intent.current.control, control.snapshotSha256)
    return sha256('simulated-operator-' + pending.index)
  })
  assert.throws(() => round.control(['adopt'], proof), /不可复用/)
  round.control(['adopt'], approvals(pending.current.ledger))
  round.ledger('complete')
  round.control(['complete'])
  const done = round.inspect()
  assert.equal(done.authEpoch, authEpoch)
  assert.notEqual(done.instanceId, control.instanceId)
  assert.equal(done.disabledSha256, control.disabledSha256)
  assert.equal(done.highestSequence, 20n)
  const gate = await simulatedGates({ root, roundId, trust: newTrust, grantId, inspect: round.inspect,
    ...mode, ...(policy && { httpsPolicy: policy }),
    planSha256: reg.planSha256, checkDelivery: path => round.control(['check-delivery', path]),
    verifyApk(data, body) {
      const repair = repairRole(reg, body.versionCode - 2)
      checks.verifyApk(file(data), body, newTrust, tools, repair)
      return true
    } })
  assert.throws(() => approve('resume-empty'), /读服务/)
  readiness = await gate.probe('paused')
  approve('resume-empty')
  readiness = await gate.probe('empty')
  const b = await publish('B', bytes)
  // Loss on one side must stop the other, even when both snapshot headers are intact.
  const original = join(reg.ledger, '20', 'manifest.json')
  const held = join(tmp, id())
  renameSync(original, held)
  try { await assert.rejects(gate.probe('B', b), /对端原件/) }
  finally { renameSync(held, original) }
  await gate.probe('B', b)
  const delivery = gate.approve()
  await gate.deliver(delivery, grantId)
  readiness = await gate.migrationClearance()
  const c = await publish('C')
  await gate.probe('C', c)
  const open = await gate.openC()
  assert.deepEqual(httpsBinding(open), mode)
  const final = round.ledger('read')
  const channel = round.inspect()
  assert.deepEqual(final.state.records.map(r => r.manifestSha256), channel.versions.map(r => r.fields.manifestSha256))
  assert.equal(channel.disabledSha256, control.disabledSha256)
  if (policy) {
    recheckHttps()
    assert.deepEqual(httpsBinding(channel.repair), mode)
    assert.deepEqual(httpsBinding(final.state), mode)
    assert.equal(final.state.schema, 3)
    console.log('HTTPS 连接策略与签后原件、两端历史、预检及交付回执一致', mode.httpsSha256)
  }
  round.control(['pause'])
  if (realBuild) verifyClient(reg, rawX, policy)
  console.log('A → B → C 账本及模拟交付核对通过。未验证真实路由隔离或设备。')
}

try { await run() } finally {
  rmSync(tmp, { recursive: true, force: true, maxRetries: 3 })
}
