import assert from 'node:assert/strict'
import { generateKeyPairSync, X509Certificate } from 'node:crypto'
import { existsSync, mkdirSync, mkdtempSync, readFileSync, rmdirSync, rmSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import test, { before } from 'node:test'
import { repairRecipeDigest } from '../build/recipe.mjs'
import { id, paths, repairPaths } from '../control/storage.mjs'
import { execute, executeRepair, repairSnapshot } from '../control/validator.mjs'
import { createHttpsFixture } from '../https/fixture.mjs'
import { verifyHttps } from '../https/policy.mjs'
import { parseJson, seconds, sha256, stringify } from '../sign/json.mjs'
import { initLedger, readLedger, verifyOrdinaryReceipt } from '../sign/offline.mjs'
import { checkTrust, httpsApp, ordinaryApp, signApproval, signBuildApproval, signCandidate, signManifest,
  signReceipt, verifyManifest } from '../sign/protocol.mjs'
import { initRepairLedger, prepareRepairSigning, readRepairLedger, repairLedgerSha256,
  repairPins } from '../sign/repair-ledger.mjs'
import { coordinator, registrationHash } from './coordinator.mjs'
import { approveTransition, challenge, checkApprovals, handoff } from './handoff.mjs'
import { makeFault, makePlan, validatePlan } from './plan.mjs'
import { httpsBinding, repairRole } from './registration.mjs'
import { initWitness, witness } from './witness.mjs'

// Each case models an independent scenario for this one disposable public descriptor.
const apiOrigin = 'https://127.0.0.1:18443'
const roundId = id()
let policy
before(() => {
  const dir = mkdtempSync(join(tmpdir(), 'fit-ledger-https-'))
  try {
    const { raw, key } = createHttpsFixture(dir, { roundId, apiOrigin })
    key.fill(0)
    policy = parseJson(raw)
  } finally {
    rmSync(dir, { recursive: true, force: true })
  }
})

function key(name) {
  const { privateKey, publicKey } = generateKeyPairSync('ec', { namedCurve: 'prime256v1' })
  return { privateKey, pin: name + ':' + publicKey.export({ format: 'der', type: 'spki' }).toString('base64') }
}

function registration(t) {
  const dir = mkdtempSync(join(tmpdir(), 'fit-https-ledger-'))
  t.after(() => rmSync(dir, { recursive: true, force: true }))
  const first = key('first'), fault = key('fault'), ledger = key('ledger'), control = key('control')
  const audience = key('audience'), source = key('source'), release = key('release')
  const oldTrust = {
    applicationId: httpsApp, apiOrigin, trustEpoch: 1,
    signerSha256: sha256('apk'), receiptKey: source.pin, signingApprovalKey: ledger.pin,
    approvalKey: release.pin, manifestKeys: [first.pin, fault.pin],
  }
  const newTrust = { ...oldTrust, trustEpoch: 2, manifestKeys: [key('next').pin, key('spare').pin] }
  const httpsPolicy = Buffer.from(stringify(policy))
  const reg = { roundId, rotationId: id(), sourceCommit: 'c'.repeat(40), oldTrust, newTrust,
    root: join(dir, 'control'), ledger: join(dir, 'ledger'), witnessRoot: join(dir, 'log'), tools: {},
    httpsPolicy, httpsSha256: sha256(httpsPolicy), resumeKey: control.pin, audienceKey: audience.pin }
  let tip = null
  const anchor = { get: () => tip, advance(previous, digest) {
    assert.equal(tip, previous)
    tip = digest
    return true
  } }
  return { reg, anchor, dir, first, fault, ledger, control, audience, source, release }
}

function sameOriginLegacy({ httpsSha256, httpsPolicy, oldTrust, newTrust, ...rest }) {
  return { ...rest, oldTrust: { ...oldTrust, applicationId: ordinaryApp },
    newTrust: { ...newTrust, applicationId: ordinaryApp } }
}

test('R9 新旧标识与模式双向绑定，普通入口在建立目录前拒绝 R9', t => {
  const { reg, first } = registration(t)
  const legacy = sameOriginLegacy(reg)
  const { oldTrust: trust, root, ledger, resumeKey, audienceKey } = reg
  const { httpsSha256, httpsPolicy, ...stripped } = reg
  assert.throws(() => registrationHash(stripped), /应用标识/)
  assert.throws(() => registrationHash({ ...legacy, httpsSha256, httpsPolicy }), /应用标识/)
  for (const name of ['oldTrust', 'newTrust']) {
    assert.throws(() => registrationHash({ ...reg, [name]: legacy[name] }), /应用标识/)
    assert.throws(() => registrationHash({ ...legacy, [name]: reg[name] }), /应用标识/)
  }
  assert.throws(() => initLedger(ledger, trust), /应用标识/)
  assert.throws(() => verifyOrdinaryReceipt('{}', trust), /应用标识/)
  assert.throws(() => execute({ environment: 'isolated', root, trust, resumeKey, audienceKey }, ['init'], {}), /应用标识/)
  assert.ok(!existsSync(root) && !existsSync(ledger))

  const now = seconds()
  const body = { schema: 1, keyId: 'first', applicationId: httpsApp, apiOrigin, channel: 'stable',
    sourceCommit: reg.sourceCommit, signerSha256: trust.signerSha256, trustEpoch: 1, versionCode: 2, versionName: '0.1.2',
    minSdk: 26, sequence: 20n, apkBytes: 123, apkSha256: sha256('file'), notes: 'A', issuedAt: now, expiresAt: now + 600 }
  for (const [allow, reject] of [[trust, legacy.oldTrust], [legacy.oldTrust, trust]]) {
    const raw = signManifest({ ...body, applicationId: allow.applicationId }, first.privateKey)
    assert.equal(verifyManifest(raw, allow).applicationId, allow.applicationId)
    assert.throws(() => verifyManifest(raw, reject), /目标不匹配 applicationId/)
  }
  for (const invalid of [{ applicationId: 'com.fitapp.nativeapp.d48.updateTest' }, { applicationId: httpsApp + '.x' },
    { applicationId: 'com.fitapp.nativeapp' }, { apiOrigin: 'https://updates.test.invalid' },
    { apiOrigin: 'https://10.0.2.2:18443' }, { apiOrigin: 'https://127.0.0.1:01843' }]) {
    assert.throws(() => checkTrust({ ...trust, ...invalid }))
    assert.throws(() => signManifest({ ...body, ...invalid }, first.privateKey))
  }
})

test('H01 新模式须在 A 前登记，拒绝空值、换源、嵌入旧信任或未知模式', t => {
  const { reg, anchor } = registration(t)
  const { httpsSha256, httpsPolicy } = reg
  const old = sameOriginLegacy(reg)
  const hash = registrationHash(reg)
  assert.notEqual(hash, registrationHash(old))
  assert.equal(hash, registrationHash(structuredClone(reg)))
  assert.throws(() => registrationHash({ ...old, httpsPolicy }))
  assert.throws(() => registrationHash({ ...old, httpsSha256 }))
  assert.throws(() => registrationHash({ ...reg, httpsPolicy: Buffer.from('{}') }))
  for (const bad of [undefined, null, '', false, httpsSha256.toUpperCase(), 'a'.repeat(63), [httpsSha256]]) {
    assert.throws(() => registrationHash({ ...reg, httpsSha256: bad }))
  }
  for (const name of ['oldTrust', 'newTrust']) {
    for (const change of [{ apiOrigin: 'https://10.0.2.2:18443' }, { apiOrigin: 'https://127.0.0.1:443' },
      { apiOrigin: 'https://127.0.0.1:18444' }, { httpsSha256 }]) {
      assert.throws(() => registrationHash({ ...reg, [name]: { ...reg[name], ...change } }))
    }
  }
  assert.throws(() => registrationHash({ ...old, mode: 'unknown' }))
  assert.throws(() => initWitness(reg.witnessRoot, reg.roundId, anchor, registrationHash(old), reg))
  const future = Buffer.from(stringify({ ...policy, notBefore: seconds() + 3600 }))
  const notYet = { ...reg, httpsPolicy: future, httpsSha256: sha256(future) }
  const identity = registrationHash(notYet)
  assert.throws(() => initWitness(reg.witnessRoot, reg.roundId, anchor, identity, notYet), /授权/)
  assert.equal(existsSync(reg.witnessRoot), false)
  const planSha256 = sha256('plan')
  for (const [i, role] of ['A', 'B', 'C'].entries()) {
    assert.deepEqual(repairRole({ ...reg, planSha256 }, i),
      { roundId: reg.roundId, role, planSha256: role === 'B' ? planSha256 : null, httpsSha256 })
    assert.deepEqual(httpsBinding(repairRole(old, i)), {})
  }
})

test('H01 在 A 前独立核对两代所有岗位，CA 和叶证书密钥均不能复用', t => {
  const { reg, anchor } = registration(t)
  for (const der of [policy.caDer, policy.leafDer]) {
    const cert = new X509Certificate(Buffer.from(der, 'base64'))
    const pin = 'reuse:' + cert.publicKey.export({ format: 'der', type: 'spki' }).toString('base64')
    const invalid = [{ ...reg, resumeKey: pin }, { ...reg, audienceKey: pin }]
    for (const name of ['oldTrust', 'newTrust']) {
      for (const index of [0, 1]) {
        const manifestKeys = reg[name].manifestKeys.with(index, pin)
        invalid.push({ ...reg, [name]: { ...reg[name], manifestKeys } })
      }
    }
    for (const role of ['receiptKey', 'approvalKey', 'signingApprovalKey']) {
      invalid.push({ ...reg, oldTrust: { ...reg.oldTrust, [role]: pin }, newTrust: { ...reg.newTrust, [role]: pin } })
    }
    for (const changed of invalid) {
      assert.throws(() => registrationHash(changed), /复用/)
      assert.throws(() => coordinator(changed, {}, anchor), /复用/)
    }
  }
  assert.equal(anchor.get(), null)
  assert.ok(!existsSync(reg.ledger) && !existsSync(reg.root) && !existsSync(reg.witnessRoot))
})

test('H01/H06 全新私有格式隔离旧账本和普通工具，公开指针不带连接策略', t => {
  const { reg, anchor, dir, audience } = registration(t)
  const { root, ledger, witnessRoot, roundId, httpsSha256, oldTrust: trust } = reg
  const config = { root, trust, environment: 'isolated', resumeKey: reg.resumeKey, audienceKey: reg.audienceKey }
  initWitness(witnessRoot, roundId, anchor, registrationHash(reg), reg)
  const round = coordinator(reg, { verifyAudience() {} }, anchor)
  const signed = round.ledger('init')
  const info = round.control(['init'])
  assert.equal(signed.state.schema, 3)
  assert.equal(info.repair.schema, 2)
  assert.equal(signed.state.httpsSha256, httpsSha256)
  assert.equal(info.repair.httpsSha256, httpsSha256)
  assert.equal(repairLedgerSha256(ledger, reg), signed.sha256)
  assert.equal(repairSnapshot(config, reg), info.snapshotSha256)
  const target = repairPaths(root, reg)
  assert.ok(existsSync(join(ledger, 'ledger-https.json')) && existsSync(target.vault))
  assert.ok(!existsSync(join(ledger, 'ledger.json')) && !existsSync(join(witnessRoot, '0.json')))
  assert.ok(!existsSync(paths(root).vault) && !existsSync(paths(root, true).vault))
  const view = parseJson(readFileSync(target.state))
  assert.equal(view.schema, 1)
  assert.deepEqual(Object.keys(view), ['schema', 'paused', 'current', 'authEpoch', 'audience', 'generation',
    'pending', 'snapshotSha256', 'checksum'])
  assert.throws(() => witness({ root: witnessRoot, roundId, anchor }).inspect())
  assert.throws(() => readLedger(ledger, trust))
  assert.throws(() => readRepairLedger({ ledger, expectedSha256: signed.sha256 }))
  assert.throws(() => execute(config, ['pause'], {}))
  assert.throws(() => repairSnapshot(config))
  assert.throws(() => repairLedgerSha256(ledger))
  assert.throws(() => repairSnapshot(config, { httpsSha256: sha256('other') }))
  assert.throws(() => repairLedgerSha256(ledger, { httpsSha256: sha256('other') }))
  const file = bytes => { const path = join(dir, id()); writeFileSync(path, bytes); return path }
  writeFileSync(join(target.api, 'migration.ready'), info.authEpoch)
  const req = round.control(['challenge', 'audience', file(stringify([id()]))])
  assert.ok(!Object.hasOwn(req, 'httpsSha256'))
  const receipt = round.control(['submit', file(signApproval(req, audience.privateKey))])
  assert.equal(receipt.httpsSha256, httpsSha256)
  assert.ok(round.evidence().history.every(r => r.schema === 2 && r.httpsSha256 === httpsSha256))
  mkdirSync(paths(root, true).vault)
  assert.throws(() => round.inspect(), /混用/)
  assert.throws(() => repairSnapshot(config, reg), /混用/)
  writeFileSync(join(ledger, 'ledger.json'), '{}')
  assert.throws(() => repairLedgerSha256(ledger, reg), /混用/)
})

test('H04 中断后先验登记再读证据或对账，错策略或重复回放不能推进检查点', t => {
  const { reg, anchor } = registration(t)
  const { httpsSha256, httpsPolicy } = reg
  const old = sameOriginLegacy(reg)
  initWitness(reg.witnessRoot, reg.roundId, anchor, registrationHash(reg), reg)
  const checks = {}
  const round = coordinator(reg, checks, anchor)
  round.ledger('init')
  round.control(['init'])
  checks.fault = point => { if (point === 'after-sync') throw Error('模拟回执丢失') }
  assert.throws(() => round.control(['pause']), /回执丢失/)
  const { tip, history } = round.evidence()
  assert.equal(history.at(-1).type, 'intent')
  let calls = 0
  const verify = (pending, committed) => {
    calls++
    assert.equal(pending.httpsSha256, httpsSha256)
    assert.equal(committed, true)
    return sha256('independent receipt')
  }
  const other = Buffer.from(stringify({ ...parseJson(httpsPolicy), notAfter: policy.notAfter - 1 }))
  for (const stale of [old, { ...reg, httpsPolicy: other, httpsSha256: sha256(other) },
    { ...reg, sourceCommit: 'a'.repeat(40) }]) {
    const wrong = coordinator(stale, {}, anchor)
    assert.throws(wrong.evidence)
    assert.throws(() => wrong.reconcile(tip, verify))
    assert.throws(wrong.inspect)
    assert.equal(anchor.get(), tip)
  }
  assert.equal(calls, 0)
  const restart = coordinator(reg, {}, anchor)
  assert.throws(restart.inspect, /待对账/)
  restart.reconcile(tip, verify)
  assert.equal(restart.evidence().history.at(-1).httpsSha256, httpsSha256)
  assert.throws(() => restart.reconcile(tip, verify))
  assert.equal(calls, 1)
  assert.equal(restart.inspect().repair.httpsSha256, httpsSha256)
})

for (const edge of ['before', 'after']) test('H04 恢复指针在登记意图' +
  (edge === 'before' ? '前' : '后') + '到期保留原指针，可对账、暂停和收窄', t => {
  const { reg, anchor, dir, audience, control } = registration(t)
  const { roundId, witnessRoot, root, oldTrust } = reg
  const file = bytes => { const path = join(dir, id()); writeFileSync(path, bytes); return path }
  let at = seconds()
  let inject = false
  const clock = () => at
  const checks = {
    verifyAudience() {},
    fault(point) { if (inject && point === 'before-commit' && edge === 'before') at = policy.notAfter },
  }
  const advance = anchor.advance
  anchor.advance = (prev, tip) => {
    const ok = advance(prev, tip)
    if (inject && edge === 'after') at = policy.notAfter
    return ok
  }
  initWitness(witnessRoot, roundId, anchor, registrationHash(reg), reg)
  let round = coordinator(reg, checks, anchor, clock)
  round.ledger('init')
  const initial = round.control(['init'])
  writeFileSync(join(root, 'public/migration.ready'), initial.authEpoch)
  const invite = grants => {
    const request = round.control(['challenge', 'audience', file(stringify(grants))])
    return round.control(['submit', file(signApproval(request, audience.privateKey))])
  }
  const group = [id(), id()]
  const first = invite(group)
  const resume = round.control(['challenge', 'resume-empty'])
  const approval = file(signApproval(resume, control.privateKey))
  const pointer = paths(root).state
  const prior = readFileSync(pointer)
  const baseline = anchor.get()
  inject = true
  assert.throws(() => round.control(['submit', approval]), /HTTPS/)
  inject = false
  assert.deepEqual(readFileSync(pointer), prior)
  round = coordinator(reg, checks, anchor, clock)
  if (edge === 'before') assert.equal(anchor.get(), baseline)
  else {
    const { tip, history } = round.evidence()
    assert.equal(history.at(-1).type, 'intent')
    round.reconcile(tip, (_, committed) => {
      assert.equal(committed, false)
      return sha256('confirmed old pointer')
    })
  }
  assert.ok(round.inspect().paused)
  assert.equal(round.ledger('read').state.phase, 'initial')
  assert.deepEqual(round.control(['receipt', first.approvalId]), first)
  assert.throws(() => round.control(['submit', approval]), /HTTPS/)
  assert.throws(() => round.sign({ trust: oldTrust }), /HTTPS/)
  assert.throws(() => round.ledger('freeze'), /HTTPS/)
  assert.throws(() => round.control(['check-delivery', 'unused']), /HTTPS/)
  round.control(['cancel'])
  assert.ok(round.control(['pause']).paused)
  invite(group.slice(0, 1))
  assert.equal(round.inspect().audienceCount, 1)
  assert.throws(() => invite(group), /HTTPS/)
  assert.throws(() => round.control(['challenge', 'resume-empty']), /HTTPS/)
  assert.throws(() => round.control(['challenge', 'activate', '20']), /HTTPS/)
  assert.throws(() => round.control(['stage', 'unused']), /HTTPS/)
})

test('H01/H04 配方混用在预留前停止，丢失签包结果仍保留原策略与占号', t => {
  const { reg, ledger, source } = registration(t)
  let at = seconds()
  const ctx = { ...reg, expectedSha256: null, clock: () => at, checkFence(stage, digest, state) {
    if (stage === 'after') {
      this.expectedSha256 = digest
      if (state.records.at(-1)?.status === 'reserved') at = policy.notAfter
    }
    return true
  } }
  const initial = initRepairLedger(ctx)
  const { httpsSha256, oldTrust: trust, sourceCommit } = reg
  const { applicationId, apiOrigin, signerSha256, trustEpoch } = trust
  const identity = { applicationId, apiOrigin, signerSha256, trustEpoch, sourceCommit,
    versionCode: 2, versionName: '0.1.2', schema: 1, approvalId: id(), issuedAt: seconds() }
  const payload = { ...identity, keyId: 'source', minSdk: 26, notes: 'A', ciRun: '1', taskId: id(),
    sourceSha256: sha256('src'), dependenciesSha256: sha256('deps'), environmentSha256: sha256('env'),
    unsignedBytes: 10, unsignedSha256: sha256('unsigned') }
  // Exercise the same locked reservation as the signer without invoking any APK tool.
  const lock = join(reg.ledger, '.signing')
  mkdirSync(lock)
  try {
    const legacy = sameOriginLegacy(reg)
    assert.throws(() => repairRecipeDigest(payload, trust, repairRole(legacy, 0)), /应用标识/)
    for (const target of [legacy, { ...reg, httpsSha256: sha256('other') }, reg]) {
      const expected = target.oldTrust
      const recipeSha256 = repairRecipeDigest({ ...payload, applicationId: expected.applicationId },
        expected, repairRole(target, 0))
      const body = { ...payload, recipeSha256 }
      const receipt = signReceipt(body, source.privateKey)
      const request = { ...identity, sequence: 20n, environment: 'isolated', action: 'sign', channel: 'stable',
        keyId: 'ledger', manifestKeyId: 'first', receiptSha256: sha256(receipt), jobId: body.taskId,
        expiresAt: identity.issuedAt + 600 }
      const approval = signBuildApproval(request, ledger.privateKey)
      const pending = prepareRepairSigning(ctx, { trust, receipt, approval })
      if (target !== reg) {
        assert.throws(() => pending.checkRequest(body, request), /配方/)
        assert.equal(repairLedgerSha256(reg.ledger, reg), initial.sha256)
        continue
      }
      pending.checkRequest(body, request)
      const record = { ...body, sequence: 20n, reservedAt: seconds(), status: 'reserved' }
      pending.reserve(record)
      assert.throws(() => pending.finish(record, 'binding'), /HTTPS/)
    }
  } finally {
    rmdirSync(lock)
  }
  const { records } = parseJson(readFileSync(join(reg.ledger, 'ledger-https.json')))
  assert.equal(records[0].httpsSha256, httpsSha256)
  assert.equal(records[0].sequence, 20n)
  assert.throws(() => readRepairLedger(ctx), /预留/)
  assert.throws(() => readRepairLedger({ ...ctx, httpsSha256: sha256('other') }))
  assert.throws(() => initRepairLedger({ ...ctx, expectedSha256: null }))
  assert.equal(repairLedgerSha256(reg.ledger, reg), ctx.expectedSha256)
})

test('H04 签名账本写入意图后跨过截止秒，不能替换账本', t => {
  const { reg } = registration(t)
  let time = seconds()
  const ctx = { ...reg, expectedSha256: null, clock: () => time, checkFence(stage) {
    if (stage === 'commit') time = policy.notAfter
    return true
  } }
  assert.throws(() => initRepairLedger(ctx), /HTTPS/)
  assert.equal(existsSync(join(reg.ledger, 'ledger-https.json')), false)
})

test('H04 到期后按暂存时点验历史，仍可查收据、暂停和撤下 A', t => {
  const { reg, dir, audience, control, first, source, release } = registration(t)
  const { oldTrust: trust, root, resumeKey, audienceKey, sourceCommit } = reg
  const config = { root, trust, resumeKey, audienceKey, environment: 'isolated' }
  const stagedAt = seconds()
  let time = stagedAt
  const now = () => time
  const session = { ...reg, expectedSha256: null, clock: now, verifyRotation: () => true,
    checkFence(stage, hash) {
      if (stage === 'after') session.expectedSha256 = hash
      return true
    } }
  let archived = 0, live = 0
  const checks = { now, verifyAudience() {},
    verifyApk(path, body, trust, tools, repair, audit) {
      if (audit) {
        assert.deepEqual(audit, { at: stagedAt })
        archived++
      } else {
        assert.ok(time < policy.notAfter)
        live++
      }
      verifyHttps(reg.httpsPolicy, { ...repair, apiOrigin }, audit?.at)
    } }
  const run = (...args) => executeRepair(config, args, checks, session)
  const file = bytes => { const path = join(dir, id()); writeFileSync(path, bytes); return path }
  const approve = (key, ...args) => run('submit', file(signApproval(run('challenge', ...args), key.privateKey, time)))
  const { authEpoch } = run('init')
  writeFileSync(join(root, 'public/migration.ready'), authEpoch)
  approve(audience, 'audience', file(stringify([id()])))
  approve(control, 'resume-empty')

  const bundle = mkdtempSync(join(dir, 'approved-'))
  const base = { schema: 1, applicationId: trust.applicationId, apiOrigin, sourceCommit,
    signerSha256: trust.signerSha256, trustEpoch: 1, versionCode: 2, versionName: '0.1.2',
    minSdk: 26, notes: 'A', issuedAt: time }
  const input = { ...base, keyId: 'source', taskId: id(), approvalId: id(), ciRun: '1', unsignedBytes: 10,
    unsignedSha256: sha256('unsigned'), sourceSha256: sha256('src'), environmentSha256: sha256('env'),
    dependenciesSha256: sha256('deps') }
  const recipeSha256 = repairRecipeDigest(input, trust, repairRole(reg, 0))
  const receipt = signReceipt({ ...input, recipeSha256 }, source.privateKey, time)
  const manifest = signManifest({ ...base, keyId: 'first', channel: 'stable', sequence: 20n, apkBytes: 1,
    apkSha256: sha256('A'), expiresAt: time + 86400 * 30 }, first.privateKey, time)
  const candidate = signCandidate({ schema: 1, keyId: 'first', jobId: input.taskId,
    manifestSha256: sha256(manifest), receiptSha256: sha256(receipt) }, first.privateKey)
  for (const [name, bytes] of Object.entries({ 'app.apk': 'A', 'manifest.json': manifest,
    'candidate.json': candidate, 'receipt.json': receipt })) writeFileSync(join(bundle, name), bytes)
  run('stage', bundle)
  const active = approve(release, 'activate', '20')
  assert.equal(live, 3) // stage, challenge and submit recheck the original at live time.
  time = policy.notAfter
  archived = 0
  assert.equal(run('inspect').current.sequence, 20n)
  assert.deepEqual(run('receipt', active.approvalId), active)
  run('pause')
  approve(release, 'withdraw')
  const stopped = run('inspect')
  assert.ok(stopped.paused && !stopped.current && stopped.withdrawnThrough === 2)
  assert.equal(live, 3)
  assert.ok(archived >= 5)
  assert.throws(() => run('freeze'), /HTTPS/)
})

test('H01 双端冻结、补批均绑定同一策略，批准过期时不得写入不可复验的承接意图', t => {
  const { reg, first, fault, ledger, control, anchor } = registration(t)
  const { roundId, rotationId, oldTrust, sourceCommit, httpsSha256 } = reg
  const { applicationId, apiOrigin, signerSha256 } = oldTrust
  const now = seconds()
  const fields = { sequence: 20n, trustEpoch: 1, versionName: '0.1.2', versionCode: 2, sourceCommit,
    signerSha256, apkBytes: 64, apkSha256: sha256('apk A') }
  const rawA = signManifest({ ...fields, applicationId, apiOrigin, schema: 1, keyId: 'first', channel: 'stable',
    minSdk: 26, notes: 'A', issuedAt: now, expiresAt: now + 3600 }, first.privateKey, now)
  const rawX = makeFault(rawA, oldTrust, fault.privateKey, now)
  const plan = makePlan({ ...reg, id: rotationId, rawA, rawX, now })
  const legacy = sameOriginLegacy(reg)
  assert.throws(() => validatePlan(plan, legacy.newTrust, sha256(plan)), /修复计划与目标/)
  const oldScope = Buffer.from(stringify({ ...parseJson(plan), scope: apiOrigin + '/' + ordinaryApp + '/stable' }))
  validatePlan(oldScope, legacy.newTrust, sha256(oldScope))
  assert.throws(() => validatePlan(oldScope, reg.newTrust, sha256(oldScope)), /修复计划与目标/)
  reg.planSha256 = sha256(plan)
  const common = { httpsSha256, sourceApprovalId: id(), candidateSha256: sha256('candidate'),
    receiptSha256: sha256('source'), recipeSha256: sha256('recipe') }
  const a = { ...fields, manifestSha256: sha256(rawA), jobId: id() }
  const frozen = { phase: 'frozen', roundId, rotationId, sourceCommit, httpsSha256 }
  const signed = { sha256: sha256('ledger'), state: { ...frozen, schema: 3, pinned: repairPins(oldTrust),
    records: [{ ...a, ...common, taskId: a.jobId, manifestKeyId: 'first', status: 'signed', notes: 'A' }] } }
  const channel = {
    repair: { ...frozen, schema: 2, trustEpoch: 1 }, instanceId: id(), generation: 8, authEpoch: id(),
    audienceCount: 1, audienceSha256: sha256('scope'), disabledSha256: sha256('disabled'),
    snapshotSha256: sha256('frozen'), ledgerSha256: sha256('published'), paused: true, current: null,
    versions: [{ ...common, fields: a, keyId: 'first', notesSha256: sha256('A') }],
    withdrawnThrough: 2, highestSequence: 20n, highestVersionCode: 2,
  }
  const raw = handoff(reg, signed, channel, plan)
  reg.handoffSha256 = sha256(raw)
  assert.equal(parseJson(raw).schema, 2)
  assert.equal(parseJson(raw).httpsSha256, httpsSha256)
  for (const value of [signed.state, channel.repair, signed.state.records[0], channel.versions[0]]) {
    delete value.httpsSha256
    assert.throws(() => handoff(reg, signed, channel, plan), /隔离连接/)
    value.httpsSha256 = sha256('other')
    assert.throws(() => handoff(reg, signed, channel, plan), /隔离连接/)
    value.httpsSha256 = httpsSha256
  }
  for (const predecessor of [null, sha256('adopted')]) {
    const request = challenge(raw, predecessor, now)
    const expected = sha256(stringify(request))
    const proof = { request,
      ledger: approveTransition(reg, request, 'ledger', ledger.privateKey, expected),
      control: approveTransition(reg, request, 'control', control.privateKey, expected) }
    assert.equal(checkApprovals(reg, raw, proof, now, predecessor), true)
    assert.throws(() => approveTransition(legacy, request, 'control', control.privateKey, expected))
    assert.throws(() => checkApprovals(legacy, raw, proof, now, predecessor))
    for (const role of ['request', 'ledger', 'control']) {
      const mixed = structuredClone(proof)
      mixed[role].httpsSha256 = sha256('other')
      assert.throws(() => checkApprovals(reg, raw, mixed, now, predecessor))
    }
    if (predecessor !== null) continue
    initWitness(reg.witnessRoot, roundId, anchor, registrationHash(reg), reg)
    let time = request.expiresAt - 1
    const log = witness({ root: reg.witnessRoot, roundId, anchor, registration: reg,
      snapshots: () => ({ ledger: null, control: null }), clock: () => time,
      verifyHistory(history) {
        const entry = history.at(-1)
        if (entry.action === 'adopt') checkApprovals(reg, raw, entry.evidence, entry.at)
      } })
    const prior = anchor.get()
    assert.throws(() => log.run('ledger', 'adopt', ({ checkFence }) => {
      checkFence('before', null)
      checkApprovals(reg, raw, proof, time)
      time++
      checkFence('commit', sha256('adopted'), signed.state)
    }, proof), /挑战已失效/)
    assert.equal(anchor.get(), prior)
    assert.equal(log.inspect().history.length, 1)
    assert.throws(() => checkApprovals(reg, raw, proof, time), /挑战已失效/)
  }
})
