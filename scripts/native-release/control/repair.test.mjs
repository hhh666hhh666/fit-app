import test from 'node:test'
import assert from 'node:assert/strict'
import { generateKeyPairSync } from 'node:crypto'
import { spawnSync } from 'node:child_process'
import {
  chmodSync, cpSync, existsSync, mkdirSync, mkdtempSync, readFileSync, readdirSync, rmSync, writeFileSync,
} from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { recipeDigest, repairRecipeDigest } from '../build/recipe.mjs'
import { signApproval, signCandidate, signManifest, signReceipt } from '../sign/protocol.mjs'
import { parseJson, seconds, sha256, stringify } from '../sign/json.mjs'
import { commit, exclusive, id, loadCurrent, paths } from './storage.mjs'
import { execute, executeRepair, repairSnapshot } from './validator.mjs'

function pair(name) {
  const { privateKey, publicKey } = generateKeyPairSync('ec', { namedCurve: 'prime256v1' })
  return { name, privateKey, pin: name + ':' + publicKey.export({ type: 'spki', format: 'der' }).toString('base64') }
}

// The coordinator, APK probe and invitation database are separate trust boundaries.
// Keep these adapters local to tests. Use real P-256 receipts, candidates and releases.
function fixture(t) {
  const dir = mkdtempSync(join(tmpdir(), 'repair-control-'))
  t.after(() => rmSync(dir, { recursive: true, force: true }))
  const root = join(dir, 'channel')
  const target = paths(root, true)
  const old = pair('old')
  const spare = pair('spare')
  const next = pair('new')
  const source = pair('source')
  const audience = pair('audience')
  const resume = pair('resume')
  const release = pair('release')
  const oldTrust = {
    applicationId: 'com.fitapp.nativeapp.updateTest', apiOrigin: 'https://updates.test.invalid',
    signerSha256: sha256('test'), trustEpoch: 1, manifestKeys: [old.pin, spare.pin],
    receiptKey: source.pin, signingApprovalKey: pair('sign').pin, approvalKey: release.pin,
  }
  const newTrust = { ...oldTrust, trustEpoch: 2, manifestKeys: [next.pin, pair('newspare').pin] }
  const config = { root, environment: 'isolated', resumeKey: resume.pin, audienceKey: audience.pin, trust: oldTrust }
  let time = seconds()
  let committed = null
  const checks = {
    now: () => time,
    verifyApk(file, manifest, trust, tools, repair) {
      assert.equal(sha256(readFileSync(file)), manifest.apkSha256)
      assert.equal(repair.role, ['A', 'B', 'C'][manifest.versionCode - 2])
      assert.equal(repair.planSha256, repair.role === 'B' ? session.planSha256 : null)
      assert.equal(trust.trustEpoch, manifest.trustEpoch)
    },
    verifyAudience(api, grants, epoch) {
      assert.equal(api, target.api)
      assert.ok(grants.length)
      assert.equal(readFileSync(join(api, 'migration.ready'), 'utf8'), epoch)
    },
  }
  const session = {
    root, roundId: id(), rotationId: id(), oldTrust, newTrust, sourceCommit: sha256('reviewed').slice(0, 40),
    planSha256: null, handoffSha256: null, expectedSha256: null,
    checkFence(stage, hash, state) {
      if (stage === 'before') assert.equal(hash, this.expectedSha256)
      if (stage === 'commit') {
        assert.equal(sha256(readFileSync(join(target.vault, 'snapshot-' + hash))), hash)
        committed = hash
      }
      if (stage === 'after') {
        assert.equal(hash, committed)
        assert.equal(hash, repairSnapshot(config))
        assert.deepEqual(state, loadCurrent(target))
      }
      return true
    },
    verifyRotation(stage, state) {
      assert.ok(['adopt', 'complete', 'history'].includes(stage))
      assert.equal(state.repair.rotationId, this.rotationId)
      return true
    },
  }
  function run(...args) {
    committed = session.expectedSha256
    const result = executeRepair(config, args, checks, session)
    session.expectedSha256 = committed
    return result
  }
  function write(value) {
    const path = join(dir, id())
    writeFileSync(path, typeof value === 'string' ? value : stringify(value))
    return path
  }
  function approve(body) {
    const key = body.action === 'audience' ? audience : body.action.startsWith('resume') ? resume : release
    return write(signApproval(body, key.privateKey, time))
  }
  const apply = (...args) => run('submit', approve(run('challenge', ...args)))
  const grants = [id(), id()]
  function bundle(code, {
    key = code === 2 ? old : next, sequence = BigInt(code + 18), apk = 'test' + code, taskId = id(),
    approvalId = id(), sourceCommit = session.sourceCommit, roundId = session.roundId,
    planSha256 = code === 3 ? session.planSha256 : null, recipe,
  } = {}) {
    const trust = code === 2 ? oldTrust : newTrust
    const { applicationId, apiOrigin, signerSha256, trustEpoch } = trust
    const base = { schema: 1, applicationId, apiOrigin, signerSha256, trustEpoch, versionCode: code,
      versionName: '0.1.' + code, sourceCommit, minSdk: 26, notes: '隔离演练 ' + code, issuedAt: time }
    const receipt = { ...base, keyId: source.name, taskId, approvalId, ciRun: '123',
      sourceSha256: sha256('src'), environmentSha256: sha256('env'), dependenciesSha256: sha256('deps'),
      unsignedSha256: sha256('unsigned'), unsignedBytes: 10 }
    receipt.recipeSha256 = recipe ?? repairRecipeDigest(receipt, trust, {
      roundId, role: ['A', 'B', 'C'][code - 2], planSha256,
    })
    const signed = signReceipt(receipt, source.privateKey, time)
    const raw = signManifest({ ...base, keyId: key.name, sequence, channel: 'stable',
      apkSha256: sha256(apk), apkBytes: Buffer.byteLength(apk), expiresAt: time + 86400 }, key.privateKey, time)
    const candidate = signCandidate({ schema: 1, keyId: key.name, jobId: taskId,
      manifestSha256: sha256(raw), receiptSha256: sha256(signed) }, key.privateKey)
    const path = mkdtempSync(join(dir, 'bundle-'))
    writeFileSync(join(path, 'app.apk'), apk)
    writeFileSync(join(path, 'manifest.json'), raw)
    writeFileSync(join(path, 'receipt.json'), signed)
    writeFileSync(join(path, 'candidate.json'), candidate)
    return path
  }
  function open() {
    const info = run('init')
    writeFileSync(join(target.api, 'migration.ready'), info.authEpoch)
    apply('audience', write(grants))
    apply('resume-empty')
  }
  function withdraw() {
    open()
    run('stage', bundle(2))
    apply('activate', '20')
    run('pause')
    apply('withdraw')
  }
  function freeze() {
    withdraw()
    const result = run('freeze')
    session.planSha256 = sha256('plan')
    session.handoffSha256 = sha256('handoff')
    return result
  }
  return { run, apply, write, approve, open, withdraw, freeze, bundle, dir, config, session, checks, target, grants,
    spare, advance(seconds) { time += seconds } }
}

test('T3 从 A 起隔离，拒绝混读、换根、重置、过时执行者及混用公钥', t => {
  const { run, config, session, checks, target, dir } = fixture(t)
  const call = changes => executeRepair(config, ['init'], checks, { ...session, ...changes })
  const [old, spare] = session.oldTrust.manifestKeys
  const [, other] = session.newTrust.manifestKeys
  assert.throws(() => call({ root: join(dir, 'other') }))
  assert.throws(() => call({ checkFence: () => false }))
  assert.throws(() => call({ checkFence: async () => true }))
  for (const pin of [old, spare.replace('spare:', 'diff:'), other.replace('newspare:', 'old:'), config.resumeKey]) {
    assert.throws(() => call({ newTrust: { ...session.newTrust, manifestKeys: [pin, session.newTrust.manifestKeys[0]] } }))
  }
  assert.ok(!existsSync(config.root))
  const first = run('init')
  assert.equal(first.repair.phase, 'initial')
  assert.ok(!existsSync(paths(config.root).vault))
  const orig = readFileSync(target.state)
  assert.deepEqual(Object.keys(parseJson(orig)), [
    'schema', 'paused', 'current', 'authEpoch', 'audience', 'generation', 'pending', 'snapshotSha256', 'checksum',
  ])
  for (const args of [['init'], ['inspect'], ['pause'], ['rotate', first.ledgerSha256], ['restore', first.ledgerSha256]]) {
    assert.throws(() => execute(config, args, checks))
    if (args.length === 2 || args[0] === 'init') assert.throws(() => run(...args))
  }
  assert.throws(() => executeRepair(config, ['inspect'], checks, { ...session, roundId: id() }))
  const root = join(dir, 'copied')
  cpSync(config.root, root, { recursive: true })
  assert.throws(() => executeRepair({ ...config, root }, ['inspect'], checks, { ...session, root }), /私有快照/)
  const newTrust = { ...session.newTrust, manifestKeys: [pair('another').pin, session.newTrust.manifestKeys[0]] }
  assert.throws(() => executeRepair(config, ['inspect'], checks, { ...session, newTrust }), /私有快照/)
  assert.throws(() => executeRepair(config, ['inspect'], checks, { ...session, expectedSha256: first.ledgerSha256 }))
  assert.throws(() => executeRepair(config, ['inspect'], checks))
  exclusive(target, () => assert.throws(() => run('pause')))
  assert.deepEqual(readFileSync(target.state), orig)
  const ordinary = { ...config, root: join(dir, 'ordinary') }
  execute(ordinary, ['init'], checks)
  assert.throws(() => executeRepair(ordinary, ['inspect'], checks, { ...session, root: ordinary.root }))
  assert.throws(() => repairSnapshot(ordinary))
  mkdirSync(paths(config.root).vault)
  assert.throws(() => run('inspect'))
  assert.throws(() => execute(config, ['pause'], checks))
})

test('T1/T2 仅暂存正常 A，拒绝故障清单、普通配方、跨轮和续期', t => {
  const { run, open, apply, bundle, spare, target } = fixture(t)
  open()
  for (const options of [
    { key: spare, sequence: 9223372036854775807n }, { key: spare }, { sequence: 21n },
    { sourceCommit: 'a'.repeat(40) }, { recipe: recipeDigest }, { roundId: id() },
  ]) assert.throws(() => run('stage', bundle(2, options)))
  assert.equal(run('inspect').highestSequence, 0n)
  assert.equal(readdirSync(target.vault).filter(n => n.startsWith('candidate-')).length, 0)
  run('stage', bundle(2))
  apply('activate', '20')
  assert.throws(() => run('stage', bundle(2, { sequence: 21n })))
  assert.throws(() => run('check-delivery', 'missing'), /修复版/)
  assert.throws(() => run('freeze'))
  run('pause')
  assert.throws(() => run('challenge', 'resume'))
  assert.throws(() => run('freeze'))
  apply('withdraw')
  assert.throws(() => run('challenge', 'resume-empty'))
  mkdirSync(join(target.vault, 'candidate-21'))
  assert.throws(() => run('freeze'), /未核清/)
})

test('T3/T5 旧配置撤下、冻结、承接和对账后另批开放，B 空前任激活，C 替代 B', t => {
  const { freeze, run, session, bundle, apply, checks, advance, write, grants, approve, target } = fixture(t)
  const frozen = freeze()
  const a = frozen.versions[0]
  assert.equal(frozen.repair.handoffSha256, null)
  assert.equal(frozen.paused, true)
  assert.equal(frozen.current, null)
  assert.equal(frozen.withdrawnThrough, 2)
  assert.deepEqual(readdirSync(target.releases), [])
  for (const args of [['challenge', 'resume-empty'], ['stage', bundle(3)], ['freeze'], ['complete']]) {
    assert.throws(() => run(...args))
  }
  const verify = session.verifyRotation
  session.verifyRotation = () => false
  assert.throws(() => run('adopt'))
  session.verifyRotation = verify
  const adopted = run('adopt')
  assert.notEqual(adopted.authority, frozen.authority)
  assert.notEqual(adopted.instanceId, frozen.instanceId)
  assert.equal(adopted.generation, frozen.generation + 1)
  assert.equal(adopted.repair.handoffSha256, session.handoffSha256)
  assert.deepEqual(adopted.repair.usedRotationIds, [session.rotationId])
  assert.equal(adopted.repair.trustEpoch, 2)
  assert.equal(adopted.repair.phase, 'adopted')
  assert.notEqual(adopted.snapshotSha256, frozen.snapshotSha256)
  assert.deepEqual(adopted.versions, frozen.versions)
  assert.deepEqual(adopted.receipts, frozen.receipts)
  for (const field of ['identity', 'paused', 'authEpoch', 'ledgerSha256', 'audienceSha256', 'disabledSha256',
    'highestSequence', 'highestVersionCode', 'withdrawnThrough', 'current', 'pending']) {
    assert.deepEqual(adopted[field], frozen[field])
  }
  assert.throws(() => run('adopt'))
  assert.throws(() => run('challenge', 'resume-empty'))
  session.verifyRotation = stage => stage !== 'complete'
  assert.throws(() => run('complete'))
  session.verifyRotation = verify
  assert.equal(run('complete').repair.phase, 'complete')
  const plan = session.planSha256
  session.planSha256 = sha256('changed-plan')
  assert.throws(() => run('inspect'), /私有快照/)
  session.planSha256 = plan
  session.verifyRotation = () => false
  assert.throws(() => run('challenge', 'resume-empty'))
  session.verifyRotation = verify
  assert.throws(() => run('challenge', 'resume'))
  assert.throws(() => run('stage', bundle(3)))
  advance(86401) // A has expired. History must still verify at the externally bound staging time.
  apply('resume-empty')
  assert.throws(() => run('stage', bundle(4)))
  for (const options of [
    { taskId: a.fields.jobId }, { approvalId: a.sourceApprovalId }, { apk: 'test2' },
    { planSha256: sha256('unapproved') }, { recipe: recipeDigest }, { roundId: id() },
  ]) assert.throws(() => run('stage', bundle(3, options)))
  run('stage', bundle(3))
  assert.throws(() => run('stage', bundle(4)))
  const challenge = run('challenge', 'activate', '21')
  assert.equal(challenge.previousSequence, null)
  const signed = approve(challenge)
  const probe = checks.verifyApk
  checks.verifyApk = (...args) => {
    if (args[4].role === 'B') throw new Error('计划资产错误')
    probe(...args)
  }
  assert.throws(() => run('submit', signed), /计划资产/)
  checks.verifyApk = probe
  const b = run('submit', signed)
  assert.deepEqual(run('submit', signed), b)
  const { current, authEpoch, ledgerSha256 } = run('inspect')
  const request = write({ ...current, authEpoch, ledgerSha256, grantId: grants[0] })
  assert.equal(run('check-delivery', request).versionCode, 3)
  assert.throws(() => run('stage', bundle(4, { recipe: recipeDigest })))
  run('stage', bundle(4))
  assert.throws(() => run('check-delivery', request), /修复版/)
  const c = run('challenge', 'activate', '22')
  assert.equal(c.previousSequence, 21n)
  assert.equal(c.previousManifestSha256, b.manifestSha256)
  assert.throws(() => run('submit', signed))
  run('submit', approve(c))
  assert.deepEqual(readdirSync(target.releases), ['22'])
  assert.throws(() => run('check-delivery', request))
  assert.deepEqual(run('inspect').versions.map(v => v.fields.sequence), [20n, 21n, 22n])
  assert.throws(() => run('stage', bundle(4)))
  assert.deepEqual(run('receipt', b.approvalId), b)
})

test('T4 冻结后随时可暂停或收窄，承接前后均作废原交接条件', t => {
  const first = fixture(t)
  first.freeze()
  assert.throws(() => first.run('challenge', 'audience', first.write([...first.grants, id()])))
  first.apply('audience', first.write([first.grants[0]]))
  assert.ok(first.run('inspect').repair.invalidated)
  assert.throws(() => first.run('adopt'))
  const second = fixture(t)
  second.freeze()
  second.run('adopt')
  second.session.verifyRotation = () => false
  assert.ok(second.run('pause').repair.invalidated)
  second.session.verifyRotation = () => true
  assert.throws(() => second.run('complete'))
})

test('T4 换代前再次核对资格、双批准、外部独占和快照，确认旧钥仍可审计', t => {
  const { freeze, run, checks, config, session, target } = fixture(t)
  const info = freeze()
  const { verifyAudience } = checks
  const { verifyRotation, checkFence } = session
  for (const point of ['eligibility', 'expired', 'stale']) {
    let eligible = true
    checks.verifyAudience = (...args) => {
      if (!eligible) throw new Error('资格失效')
      verifyAudience(...args)
    }
    checks.fault = step => {
      if (step !== 'before-commit') return
      if (point === 'eligibility') eligible = false
      if (point === 'expired') session.verifyRotation = () => false
      if (point === 'stale') session.checkFence = () => false
    }
    assert.throws(() => run('adopt'), /资格失效|换代证明|独占登记/)
    assert.equal(repairSnapshot(config), info.snapshotSha256)
    Object.assign(session, { verifyRotation, checkFence })
    Object.assign(checks, { verifyAudience, fault: undefined })
  }
  run('adopt')
  const path = join(target.vault, 'candidate-20', 'receipt.json')
  chmodSync(path, 0o600)
  writeFileSync(path, '{}')
  assert.throws(() => run('complete'))
  assert.throws(() => run('inspect'))
  assert.ok(run('pause').paused)
})

test('T3 不信任自洽的缺项快照或被回放的旧代检查点', t => {
  const { freeze, target, session, config, run } = fixture(t)
  const frozen = freeze()
  const state = loadCurrent(target)
  run('adopt')
  const latest = session.expectedSha256
  commit(target, state, () => {})
  assert.equal(repairSnapshot(config), frozen.snapshotSha256)
  assert.throws(() => run('complete'), /前态/)
  assert.equal(session.expectedSha256, latest)
  for (const changed of [
    { ...state, repair: { ...state.repair, invalidated: undefined } },
    { ...state, receipts: [] }, { ...state, disabled: [] },
    { ...state, versions: [] }, { ...state, highestSequence: 9223372036854775807n },
  ]) {
    session.expectedSha256 = commit(target, changed, () => {})
    assert.throws(() => run('adopt'))
  }
})

test('T4 独立进程中断只认原子指针，已提交未回执时凭外部登记核对再继续', t => {
  const { withdraw, config, target, session, run } = fixture(t)
  withdraw()
  const program = `
    import { readFileSync } from 'node:fs'
    import { parseJson } from '../sign/json.mjs'
    import { executeRepair } from './validator.mjs'
    const { config, op, session, point } = parseJson(readFileSync(0))
    const checks = { verifyApk() {}, verifyAudience() {}, fault(step) { if (step === point) process.exit(83) } }
    executeRepair(config, [op], checks, { ...session, checkFence: () => true, verifyRotation: () => true })
  `
  function interrupt(op, point) {
    const child = spawnSync(process.execPath, ['--input-type=module', '-e', program], {
      input: stringify({ config, op, session, point }), cwd: import.meta.dirname,
      windowsHide: true, encoding: 'utf8', timeout: 20000,
    })
    assert.equal(child.status, 83, child.stderr)
  }
  for (const [op, phase, point] of [
    ['freeze', 'frozen', 'after-commit'], ['adopt', 'adopted', 'after-sync'], ['complete', 'complete', 'after-readback'],
  ]) {
    const old = readFileSync(target.state)
    interrupt(op, 'before-commit')
    assert.deepEqual(readFileSync(target.state), old)
    const before = run('inspect')
    interrupt(op, point)
    assert.throws(() => run(op), /前态/)
    session.expectedSha256 = repairSnapshot(config)
    const after = run('inspect')
    assert.equal(after.repair.phase, phase)
    assert.equal(after.generation, before.generation + 1)
    assert.equal(after.paused, true)
    assert.equal(after.current, null)
    assert.throws(() => run(op))
    if (op === 'freeze') {
      session.planSha256 = sha256('plan')
      session.handoffSha256 = sha256('handoff')
    }
  }
})
