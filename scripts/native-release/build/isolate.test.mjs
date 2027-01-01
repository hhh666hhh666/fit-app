import test from 'node:test'
import { generateKeyPairSync } from 'node:crypto'
import assert from 'node:assert/strict'
import { existsSync, mkdirSync, mkdtempSync, readFileSync, renameSync, rmSync, writeFileSync } from 'node:fs'
import { execFileSync } from 'node:child_process'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { collect, treeDigest } from './collector.mjs'
import { argumentsFor, checkPlan, recipeDigest, recipeFor, sourceFields } from './isolate.mjs'
import { repairRecipeDigest } from './recipe.mjs'
import { seconds, sha256, stringify } from '../sign/json.mjs'
import { signManifest, verifyReceipt } from '../sign/protocol.mjs'
import { verifyUnsigned } from '../sign/apk.mjs'
import { probe } from '../sign/io.mjs'
import { synthetic } from '../sign/synthetic.mjs'
import { makeFault, makePlan } from '../repair/plan.mjs'

function pair(id) {
  const { privateKey, publicKey } = generateKeyPairSync('ec', { namedCurve: 'prime256v1' })
  return { privateKey, pin: id + ':' + publicKey.export({ format: 'der', type: 'spki' }).toString('base64') }
}

function workspace(t) {
  const root = mkdtempSync(join(tmpdir(), 'fit-isolate-'))
  t.after(() => rmSync(root, { recursive: true, force: true }))
  const [source, dependencies, tasks, ciEvidence] = ['src', 'seed', 'jobs', 'ci'].map(n => join(root, n))
  for (const dir of [dependencies, tasks, ...['build', '.kotlin', 'app/build'].map(d => join(source, 'android-native', d))]) {
    mkdirSync(dir, { recursive: true })
  }
  const head = '1'.repeat(40)
  writeFileSync(ciEvidence, 'ci')
  const main = pair('main'), spare = pair('spare'), receipt = pair('receipt')
  const plan = {
    source, dependencies, tasks, ciEvidence, schema: 1, environment: 'isolated', repository: 'hhh666hhh666/fit-app',
    branch: 'master', channel: 'stable', head, ciResult: 'success', mergedCommit: head, ciCommit: head, ciRun: '1',
    recipeSha256: recipeDigest, taskId: '1'.repeat(32), approvalId: '2'.repeat(32),
    sourceSha256: treeDigest(source), dependenciesSha256: treeDigest(dependencies), environmentSha256: sha256('img'),
    ciEvidenceSha256: sha256('ci'), versionCode: 2, versionName: '0.1.2', image: 'sha256:' + sha256('img'),
    trust: { applicationId: 'com.fitapp.nativeapp.updateTest', apiOrigin: 'https://updates.test.invalid',
      signerSha256: sha256('apk'), trustEpoch: 1, manifestKeys: [main.pin, spare.pin],
      receiptKey: receipt.pin, signingApprovalKey: pair('sign').pin, approvalKey: pair('activate').pin },
  }
  return { root, main, spare, receipt, plan }
}
const check = p => checkPlan(p, sha256(stringify(p)))

test('离线任务固定提交、工具、依赖与空挂载点。拒绝混入产物、失败 CI 及重复任务', t => {
  const { plan } = workspace(t)
  const { source, head } = plan
  assert.equal(recipeDigest, 'a1aa529abb35909b04446aa1b401688b572f31f3338f7c3f420f9b71540cf5f2')
  const job = check(plan)
  const args = argumentsFor(plan, job, 1000, 1000)
  for (const flag of ['--network=none', '--pull=never', '--read-only', '--cap-drop=ALL']) assert(args.includes(flag))
  assert.throws(() => argumentsFor(plan, job, 0, 0))
  assert.throws(() => checkPlan(plan, ''))
  for (const bad of [{ ciResult: 'failure' }, { ciCommit: '2'.repeat(40) }, { image: 'latest' },
    { environment: 'production' }, { dependenciesSha256: head + head.slice(0, 24) }]) {
    assert.throws(() => check({ ...plan, ...bad }))
  }
  mkdirSync(job)
  assert.throws(() => check(plan), /任务号已用/)
  writeFileSync(join(source, 'android-native/app/build/old.apk'), 'old')
  assert.throws(() => check({ ...plan, taskId: '3'.repeat(32) }), /挂载点/)
})

function drill(t) {
  const { root, main, spare, receipt, plan } = workspace(t)
  const toolsDir = join(root, 'host')
  mkdirSync(toolsDir)
  const oldTrust = plan.trust
  const newTrust = { ...oldTrust, trustEpoch: 2, manifestKeys: [pair('new-main').pin, pair('new-spare').pin] }
  const { applicationId, apiOrigin, signerSha256 } = oldTrust
  const now = seconds()
  const rawA = signManifest({
    schema: 1, keyId: 'main', applicationId, apiOrigin, signerSha256, trustEpoch: 1, channel: 'stable',
    sequence: 20n, versionCode: 2, versionName: '0.1.2', minSdk: 26, notes: 'Updates.', sourceCommit: plan.head,
    apkBytes: 10, apkSha256: sha256('A'), issuedAt: now, expiresAt: now + 3600,
  }, main.privateKey, now)
  const rawX = makeFault(rawA, oldTrust, spare.privateKey, now)
  const raw = makePlan({ oldTrust, newTrust, rawA, rawX, id: 'a'.repeat(32), now })
  const repairPlan = join(root, 'repair-plan.json')
  writeFileSync(repairPlan, raw)
  function build(role, versionCode) {
    const p = {
      ...plan, trust: role === 'A' ? oldTrust : newTrust, versionCode, versionName: '0.1.' + versionCode,
      repair: { roundId: 'b'.repeat(32), role, planSha256: role === 'B' ? sha256(raw) : null },
      notes: 'Updates.', tools: { javaHome: toolsDir, buildTools: toolsDir },
    }
    if (role === 'B') p.repairPlan = repairPlan
    return { ...p, recipeSha256: recipeFor(p) }
  }
  return { root, raw, privateKey: receipt.privateKey, ordinary: plan, a: build('A', 2), b: build('B', 3), c: build('C', 4) }
}

test('A、B、C 独立绑定命令、岗位、版本、轮次与来源，只有 B 挂载冻结计划', t => {
  const { a, b, c, ordinary, raw } = drill(t)
  assert.equal(new Set([a, b, c, ordinary].map(p => p.recipeSha256)).size, 4)
  for (const p of [a, b, c]) {
    const job = check(p)
    const args = argumentsFor(p, job, 1000, 1000)
    const command = args.at(-1)
    assert.equal(command.includes('Release'), false)
    assert.ok(command.includes('-PupdateTestRepairRole=' + p.repair.role))
    assert.equal(command.includes('-PupdateTestRepairPlan=/repair-plan.json'), p === b)
    assert.equal(args.includes('type=bind,source=' + join(job, 'repair-plan.json') +
      ',target=/repair-plan.json,readonly'), p === b)
    assert.ok(!args.join(' ').includes(b.repairPlan))
    assert.throws(() => check({ ...p, recipeSha256: recipeDigest }))
    for (const patch of [{ notes: 'changed' }, { taskId: 'd'.repeat(32) }, { sourceSha256: sha256('other') },
      { trust: { ...p.trust, manifestKeys: [pair('main').pin, p.trust.manifestKeys[1]] } },
      { repair: { ...p.repair, roundId: 'f'.repeat(32) } }]) assert.throws(() => check({ ...p, ...patch }))
  }
  for (const p of [ordinary, a, c]) assert.throws(() => check({ ...p, repairPlan: b.repairPlan }), /只有修复版/)
  assert.throws(() => check({ ...ordinary, recipeSha256: a.recipeSha256 }))
  assert.throws(() => check({ ...b, repair: { ...b.repair, planSha256: null } }))
  assert.throws(() => check({ ...b, tools: { ...b.tools, javaHome: b.source } }), /验包工具/)
  assert.throws(() => check({ ...b, repairPlan: undefined }), /绝对路径/)
  assert.throws(() => check({ ...b, versionCode: 4, versionName: '0.1.4' }), /信任代次/)
  writeFileSync(b.repairPlan, Buffer.concat([raw, Buffer.from('\n')]))
  assert.throws(() => check(b), /摘要/)
  for (const invalid of [Buffer.from(raw.toString().replace('{', '{"schema":1,')),
    Buffer.from(raw.toString().replace('{', '{"unknown":1,')), Buffer.from([0xff]), Buffer.alloc(16385)]) {
    writeFileSync(b.repairPlan, invalid)
    const changed = { ...b, repair: { ...b.repair, planSha256: sha256(invalid) } }
    assert.throws(() => check({ ...changed, recipeSha256: recipeFor(changed) }))
  }
})

const javaHome = process.env.NATIVE_TEST_JAVA_HOME
const buildTools = process.env.NATIVE_TEST_BUILD_TOOLS
test('普通收集器只允许固定命令或受信的本地两版脚本，不能自行登记配方', t => {
  const { root, privateKey, a } = drill(t)
  const directory = join(root, 'output')
  const target = join(root, 'handoff')
  mkdirSync(directory)
  mkdirSync(target)
  writeFileSync(join(directory, 'app-updateTest-unsigned.apk'), 'ordinary')
  const approved = sourceFields(a)
  const input = { directory, target, before: a.sourceSha256, after: a.sourceSha256, privateKey }
  for (const recipeSha256 of [approved.recipeSha256, sha256('unknown'), undefined]) {
    assert.throws(() => collect({ ...input, approved: { ...approved, recipeSha256 } }), /普通构建配方/)
    assert.ok(!existsSync(join(target, 'receipt.json')))
  }
  for (const recipeSha256 of [recipeDigest, sha256(readFileSync(join(import.meta.dirname, '../drill.mjs')))]) {
    const dest = mkdtempSync(join(root, 'accepted-'))
    const { receipt } = collect({ ...input, target: dest, approved: { ...approved, recipeSha256 } })
    assert.equal(verifyReceipt(receipt, a.trust).recipeSha256, recipeSha256)
  }
})

test('收集器从冻结 APK 核对资产、DEX 与回执，拒绝交换、重复和跨模式', { skip: !javaHome && !buildTools }, t => {
  const { root, a, b, raw, privateKey } = drill(t)
  const { trust, repair } = b
  const tools = { javaHome, buildTools }
  const directory = join(root, 'output')
  const target = join(root, 'handoff')
  mkdirSync(directory)
  mkdirSync(target)
  const apk = join(directory, 'app-updateTest-unsigned.apk')
  renameSync(synthetic(root, tools, trust, repair, raw), apk)
  const approved = sourceFields(b)
  const input = { directory, target, approved, before: b.sourceSha256, after: b.sourceSha256, privateKey, trust, tools, repair }
  const result = collect(input)
  const receipt = verifyReceipt(result.receipt, trust)
  assert.equal(receipt.recipeSha256, repairRecipeDigest(receipt, trust, repair))
  assert.ok(!Object.hasOwn(receipt, 'repair'))
  function checkFile(path, source, pins, role) {
    const data = readFileSync(path)
    verifyUnsigned(path, { ...source, unsignedBytes: data.length, unsignedSha256: sha256(data) }, pins, tools, role)
  }
  assert.throws(() => checkFile(apk, { ...approved, recipeSha256: recipeDigest }, trust), /计划资产/)
  assert.throws(() => checkFile(apk, { ...approved, recipeSha256: recipeDigest }, trust, repair), /配方摘要/)
  function addAsset(file, name, bytes) {
    writeFileSync(join(root, name), bytes)
    execFileSync(join(javaHome, 'bin/jar'), ['--update', '--file', file, '--no-manifest', '-C', root, name],
      { windowsHide: true })
  }
  const swapped = Buffer.from(raw.toString().replace('a'.repeat(32), 'c'.repeat(32)))
  addAsset(apk, 'assets/repair-plan.json', swapped)
  const rejected = join(root, 'rejected')
  mkdirSync(rejected)
  assert.throws(() => collect({ ...input, target: rejected }), /计划摘要/)
  assert.ok(!existsSync(join(rejected, 'receipt.json')))
  const changed = { ...repair, planSha256: sha256(swapped) }
  const reapproved = { ...approved, recipeSha256: repairRecipeDigest(approved, trust, changed) }
  assert.throws(() => checkFile(apk, reapproved, trust, changed), /DEX/)
  addAsset(apk, 'assets/repair-plan.jsom', raw)
  const duplicate = readFileSync(apk).toString('latin1').replaceAll('assets/repair-plan.jsom', 'assets/repair-plan.json')
  writeFileSync(apk, Buffer.from(duplicate, 'latin1'))
  assert.throws(() => probe(tools, 'unsigned', apk), /java 执行失败/)
  assert.throws(() => checkFile(apk, reapproved, trust, changed), /执行失败/)
  const other = join(root, 'original')
  mkdirSync(other)
  const original = synthetic(other, tools, a.trust, a.repair)
  checkFile(original, sourceFields(a), a.trust, a.repair)
  assert.throws(() => checkFile(original, { ...sourceFields(a), recipeSha256: recipeDigest }, a.trust), /DEX/)
  addAsset(original, 'assets/repair-plan.json', raw)
  assert.throws(() => checkFile(original, sourceFields(a), a.trust, a.repair), /计划资产/)
  const malformed = join(root, 'nonascii')
  mkdirSync(malformed)
  const wrong = synthetic(malformed, tools, a.trust, { ...a.repair, planSha256: '\\u4e2d' })
  assert.throws(() => checkFile(wrong, sourceFields(a), a.trust, a.repair), /java 执行失败/)
  const ordinary = join(root, 'ordinary')
  mkdirSync(ordinary)
  const current = synthetic(ordinary, tools, a.trust, { role: '', planSha256: null })
  checkFile(current, { ...sourceFields(a), recipeSha256: recipeDigest }, a.trust)
  assert.throws(() => checkFile(current, sourceFields(a), a.trust), /普通构建配方/)
  assert.throws(() => checkFile(current, sourceFields(a), a.trust, a.repair), /DEX/)
})
