import assert from 'node:assert/strict'
import { randomBytes } from 'node:crypto'
import { mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import test from 'node:test'
import { repairRecipeDigest } from '../build/recipe.mjs'
import { makeFault, makePlan } from '../repair/plan.mjs'
import { parseJson, seconds, sha256, stringify } from './json.mjs'
import { initKey, loadKey } from './keys.mjs'
import { initLedger, readLedger, renewManifest, signBuild, signRepairBuild } from './offline.mjs'
import { parsePin, signBuildApproval, signReceipt } from './protocol.mjs'
import {
  completeRepairLedger, freezeRepairLedger, initRepairLedger, readRepairLedger, repairLedgerSha256,
  repairPins, rotateRepairLedger,
} from './repair-ledger.mjs'
import { synthetic } from './synthetic.mjs'

const id = () => randomBytes(16).toString('hex')
const javaHome = process.env.NATIVE_TEST_JAVA_HOME
const buildTools = process.env.NATIVE_TEST_BUILD_TOOLS

function fixture(t, tools) {
  const root = mkdtempSync(join(tmpdir(), 'native-repair-ledger-'))
  t.after(() => rmSync(root, { recursive: true, force: true }))
  const dir = name => join(root, name)
  const pass = randomBytes(32).toString('hex')
  const key = (name, role) => initKey(dir(name), pass, role, tools)
  const unlock = (name, role) => loadKey(dir(name), pass, role)
  const oldTrust = {
    applicationId: 'com.fitapp.nativeapp.updateTest', apiOrigin: 'https://updates.test.invalid',
    signerSha256: tools ? key('apk', 'apk') : sha256('temporary'), trustEpoch: 1,
    manifestKeys: [key('A', 'manifest'), key('fault', 'reserve')], approvalKey: key('activate', 'approval'),
    receiptKey: key('source', 'receipt'), signingApprovalKey: key('authorize', 'approval'),
  }
  const newTrust = { ...oldTrust, trustEpoch: 2, manifestKeys: [key('BC', 'manifest'), key('next', 'reserve')] }
  const events = []
  // Stand in for the independent journal and approvals. No control-plane or
  // storage independence is asserted by these local signing tests.
  const ctx = {
    ledger: dir('ledger'), roundId: id(), rotationId: id(), sourceCommit: sha256('reviewed').slice(0, 40),
    oldTrust, newTrust, tools, expectedSha256: null, planSha256: null, handoffSha256: null,
    checkFence(stage, digest, state) {
      events.push([stage, state?.records.at(-1)?.status])
      if (stage === 'before') return digest === ctx.expectedSha256
      if (stage === 'after') {
        assert.equal(digest, repairLedgerSha256(ctx.ledger))
        ctx.expectedSha256 = digest
      }
      return true
    },
    verifyRotation(stage, state) {
      if (stage === 'adopt') return state.phase === 'frozen'
      if (stage === 'complete') return state.phase === 'adopted'
      return stage === 'history' && state.handoffSha256 === ctx.handoffSha256
    },
  }

  function job(role, plan) {
    const old = role === 'A'
    const trust = old ? oldTrust : newTrust
    const repair = { roundId: ctx.roundId, role, planSha256: plan ? sha256(plan) : null }
    const { applicationId, apiOrigin, signerSha256, trustEpoch } = trust
    const versionCode = { A: 2, B: 3, C: 4 }[role]
    const folder = dir('build-' + role)
    mkdirSync(folder)
    const apk = tools ? synthetic(folder, tools, trust, repair, plan) : join(folder, 'placeholder.apk')
    if (!tools) writeFileSync(apk, 'not an APK')
    const bytes = readFileSync(apk)
    return (changes = {}, sequence = BigInt(18 + versionCode), roundId = ctx.roundId) => {
      const source = {
        schema: 1, issuedAt: seconds(), taskId: id(), approvalId: id(), keyId: parsePin(trust.receiptKey).id,
        applicationId, apiOrigin, signerSha256, trustEpoch, versionCode, versionName: '0.1.' + versionCode,
        minSdk: 26, notes: 'Updates.', sourceCommit: ctx.sourceCommit, ciRun: '1',
        sourceSha256: sha256('src'), environmentSha256: sha256('env'), dependenciesSha256: sha256('deps'),
        unsignedBytes: bytes.length, unsignedSha256: sha256(bytes), ...changes,
      }
      source.recipeSha256 ??= repairRecipeDigest(source, trust, { ...repair, roundId })
      const receipt = signReceipt(source, unlock('source', 'receipt'))
      const approval = signBuildApproval({
        schema: 1, keyId: parsePin(trust.signingApprovalKey).id, environment: 'isolated', channel: 'stable',
        applicationId, apiOrigin, signerSha256, trustEpoch, versionCode, versionName: '0.1.' + versionCode,
        sourceCommit: source.sourceCommit, approvalId: source.approvalId, jobId: source.taskId,
        issuedAt: source.issuedAt, expiresAt: source.issuedAt + 600, action: 'sign', sequence,
        manifestKeyId: parsePin(trust.manifestKeys[0]).id, receiptSha256: sha256(receipt),
      }, unlock('authorize', 'approval'))
      return { trust, apk, receipt, approval, manifestDir: dir(old ? 'A' : 'BC'),
        manifestPass: pass, apkDir: dir('apk'), apkPass: pass }
    }
  }
  return { ctx, events, dir, job, unlock }
}

test('新根从第一代起步，普通和专用账本不互读，拒绝失去独占、旧快照和清锁', t => {
  const { ctx, dir } = fixture(t)
  const { oldTrust, newTrust, ledger } = ctx
  assert.throws(() => initRepairLedger({ ...ctx, oldTrust: newTrust }), /第一代/)
  assert.throws(() => initRepairLedger({ ...ctx, checkFence: () => false }), /独占/)
  const initial = initRepairLedger(ctx)
  assert.equal(initial.state.schema, 2)
  assert.equal(initial.state.pinned, repairPins(oldTrust))
  assert.deepEqual(readRepairLedger(ctx), initial)
  assert.throws(() => readLedger(ledger, oldTrust), /账本/)
  assert.throws(() => initLedger(ledger, oldTrust), { code: 'EEXIST' })
  assert.throws(() => signBuild({ ledger, trust: oldTrust }), /账本/)
  assert.throws(() => renewManifest({ ledger, trust: oldTrust }), /账本/)
  assert.throws(() => freezeRepairLedger(ctx), /换代前态/)
  assert.throws(() => readRepairLedger({ ...ctx, roundId: id() }), /校验和/)
  assert.throws(() => readRepairLedger({ ...ctx, expectedSha256: sha256('rollback') }), /独立登记/)
  assert.throws(() => readRepairLedger({ ...ctx, checkFence: async () => true }), /独占/)
  const ordinary = dir('other')
  initLedger(ordinary, oldTrust)
  assert.throws(() => readRepairLedger({ ...ctx, ledger: ordinary, expectedSha256: repairLedgerSha256(ordinary) }),
    /专用签名账本/)
  mkdirSync(join(ledger, '.signing'))
  assert.throws(() => readRepairLedger(ctx), { code: 'EEXIST' })
  assert.throws(() => rotateRepairLedger(ctx), { code: 'EEXIST' })
})

test('签包在解锁或占号前拒绝换源、换配方、换钥、错号、耗尽及跨轮次', t => {
  const { ctx, job } = fixture(t)
  const initial = initRepairLedger(ctx)
  const issue = job('A')
  const send = input => signRepairBuild(input, ctx)
  assert.throws(() => send(issue({ sourceCommit: '0'.repeat(40) })), /来源/)
  assert.throws(() => send(issue({ recipeSha256: sha256('ordinary') })), /配方/)
  assert.throws(() => send(issue({}, 20n, id())), /配方/)
  assert.throws(() => send({ ...issue(), role: 'reserve' }), /主清单钥/)
  assert.throws(() => send({ ...issue(), trust: ctx.newTrust }), /信任/)
  assert.throws(() => send(issue({}, 21n)), /序号/)
  assert.throws(() => send(issue({}, 9223372036854775807n)), /序号/)
  assert.throws(() => send({ ...issue(), ledger: 'other' }), /专用账本/)
  assert.deepEqual(readRepairLedger(ctx), initial)
})

test('即使有一致的本地校验和与摘要，也拒绝未核清的占号、断档和未知字段', t => {
  const { ctx } = fixture(t)
  const { state } = initRepairLedger(ctx)
  for (const change of [
    { records: [{ status: 'reserved' }], generations: [{ ...state.generations[0], first: 1, last: 1 }] },
    { records: [{}, {}] }, { unexpected: 1 }, { phase: 'complete' }, { pinned: sha256('other') },
  ]) {
    const altered = { ...state, ...change }
    const raw = stringify({ ...altered, checksum: sha256(stringify(altered)) })
    writeFileSync(join(ctx.ledger, 'ledger.json'), raw)
    ctx.expectedSha256 = sha256(raw)
    assert.throws(() => readRepairLedger(ctx), /预留|占用历史|校验和/)
    assert.throws(() => freezeRepairLedger(ctx))
    assert.equal(repairLedgerSha256(ctx.ledger), sha256(raw))
  }
})

test('同证书三版跨代签验，旧代原件、独占、交接、回读和中断均不得跳过',
  { skip: !javaHome && !buildTools }, t => {
    const { ctx, events, job, unlock } = fixture(t, { javaHome, buildTools })
    const { oldTrust, newTrust, ledger, checkFence } = ctx
    initRepairLedger(ctx)
    const inputA = job('A')()
    const a = signRepairBuild(inputA, ctx)
    assert.deepEqual(events.slice(-4), [
      ['commit', 'reserved'], ['after', 'reserved'], ['commit', 'signed'], ['after', 'signed'],
    ])
    const rawA = readFileSync(join(a, 'manifest.json'))
    const rawX = makeFault(rawA, oldTrust, unlock('fault', 'reserve'))
    const plan = makePlan({ id: ctx.rotationId, oldTrust, newTrust, rawA, rawX })
    ctx.planSha256 = sha256(plan)
    const denied = { ...ctx, checkFence: (stage, ...args) => stage !== 'commit' && checkFence(stage, ...args) }
    assert.throws(() => freezeRepairLedger(denied), /独占/)
    const frozen = freezeRepairLedger(ctx)
    const original = frozen.state.records[0]
    assert.throws(() => signRepairBuild(inputA, ctx), /冻结/)
    assert.throws(() => rotateRepairLedger(ctx), /缺少交接/)
    ctx.handoffSha256 = sha256('bound to independent control receipt')
    assert.throws(() => rotateRepairLedger({ ...ctx, verifyRotation: () => false }), /交接证明/)
    let approved = true
    const revoked = { ...ctx, verifyRotation() {
      const current = approved
      approved = false
      return current
    } }
    assert.throws(() => rotateRepairLedger(revoked), /交接证明/)
    const reused = { ...newTrust, manifestKeys: [oldTrust.manifestKeys[1], newTrust.manifestKeys[1]] }
    assert.throws(() => rotateRepairLedger({ ...ctx, newTrust: reused }), /复用/)
    assert.equal(repairLedgerSha256(ledger), frozen.sha256)
    let expectedAdoption
    const dropped = { ...ctx, checkFence(stage, digest, state) {
      if (stage === 'commit') expectedAdoption = digest
      return stage !== 'after' && checkFence(stage, digest, state)
    } }
    assert.throws(() => rotateRepairLedger(dropped), /独占/)
    assert.throws(() => readRepairLedger(ctx), /独立登记/)
    assert.equal(repairLedgerSha256(ledger), expectedAdoption)
    ctx.expectedSha256 = expectedAdoption
    const adopted = readRepairLedger(ctx)
    assert.equal(adopted.state.frozenSha256, frozen.sha256)
    assert.deepEqual(adopted.state.records, frozen.state.records)
    assert.equal(adopted.state.pinned, repairPins(newTrust))
    const issueB = job('B', plan)
    assert.throws(() => signRepairBuild(issueB(), ctx), /未对账/)
    assert.throws(() => completeRepairLedger({ ...ctx, verifyRotation: stage => stage === 'history' }), /交接证明/)
    completeRepairLedger(ctx)
    assert.throws(() => rotateRepairLedger(ctx), /已占用/)
    assert.throws(() => signRepairBuild(issueB({ taskId: original.taskId }), ctx), /构建任务/)
    assert.throws(() => signRepairBuild(issueB({ approvalId: original.approvalId }), ctx), /批准已使用/)
    const b = signRepairBuild(issueB(), ctx)
    const c = signRepairBuild(job('C')(), ctx)
    assert.equal(b, join(ledger, '21'))
    assert.equal(c, join(ledger, '22'))
    const { state } = readRepairLedger(ctx)
    assert.deepEqual(state.records[0], original)
    assert.deepEqual(state.generations.map(g => [g.first, g.last]), [[1, 1], [2, 3]])
    assert.deepEqual(state.records.map(r => [r.trustEpoch, r.sequence, r.versionCode]),
      [[1, 20n, 2], [2, 21n, 3], [2, 22n, 4]])
    assert.equal(new Set(state.records.map(r => r.signerSha256)).size, 1)
    assert.throws(() => readRepairLedger({ ...ctx, verifyRotation: () => false }), /交接证明/)
    assert.throws(() => readRepairLedger({ ...ctx, planSha256: sha256('changed') }), /校验和/)
    for (const name of ['manifest.json', 'candidate.json', 'receipt.json', 'app.apk']) {
      const file = join(a, name)
      const bytes = readFileSync(file)
      writeFileSync(file, readFileSync(join(c, name)))
      assert.throws(() => readRepairLedger(ctx))
      writeFileSync(file, bytes)
    }
  })

test('预留后丢失回执，保留已占号码且不能重签', { skip: !javaHome && !buildTools }, t => {
  const { ctx, job } = fixture(t, { javaHome, buildTools })
  initRepairLedger(ctx)
  const late = { ...ctx, checkFence(stage, digest, state) {
    ctx.checkFence(stage, digest, state)
    return stage !== 'after'
  } }
  const first = job('A')()
  assert.throws(() => signRepairBuild(first, late), /独占/)
  const { records } = parseJson(readFileSync(join(ctx.ledger, 'ledger.json')))
  assert.deepEqual(records.map(r => [r.status, r.sequence, r.versionCode]), [['reserved', 20n, 2]])
  assert.throws(() => signRepairBuild(first, ctx), /预留/)
  assert.throws(() => readRepairLedger(ctx), /预留/)
})
