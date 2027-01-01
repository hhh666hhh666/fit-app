import assert from 'node:assert/strict'
import { generateKeyPairSync } from 'node:crypto'
import test from 'node:test'
import { id } from '../control/storage.mjs'
import { parseJson, sha256, stringify } from '../sign/json.mjs'
import { signManifest, verifyManifest } from '../sign/protocol.mjs'
import { repairPins } from '../sign/repair-ledger.mjs'
import { approveTransition, challenge, checkApprovals, handoff } from './handoff.mjs'
import { makeFault, makePlan, validatePlan } from './plan.mjs'

function key(name) {
  const { privateKey, publicKey } = generateKeyPairSync('ec', { namedCurve: 'prime256v1' })
  return { privateKey, pin: name + ':' + publicKey.export({ format: 'der', type: 'spki' }).toString('base64') }
}

function fixture() {
  const first = key('first'), fault = key('fault')
  const signing = key('signing'), resume = key('resume')
  const oldTrust = {
    applicationId: 'com.fitapp.nativeapp.updateTest', apiOrigin: 'https://updates.test.invalid',
    trustEpoch: 1, signerSha256: sha256('test-apk-cert'), receiptKey: key('source').pin,
    approvalKey: key('activate').pin, signingApprovalKey: signing.pin, manifestKeys: [first.pin, fault.pin],
  }
  const newTrust = { ...oldTrust, trustEpoch: 2, manifestKeys: [key('next').pin, key('spare').pin] }
  const now = 1_800_000_000, sourceCommit = 'c'.repeat(40)
  const reg = { roundId: id(), rotationId: id(), sourceCommit, oldTrust, newTrust,
    audienceKey: key('audience').pin, resumeKey: resume.pin }
  const { applicationId, apiOrigin, signerSha256 } = oldTrust
  const body = { applicationId, apiOrigin, signerSha256, sourceCommit, trustEpoch: 1, versionCode: 2,
    versionName: '0.1.2', sequence: 20n, apkSha256: sha256('A'), apkBytes: 1024 }
  const notes = 'A'
  const rawA = signManifest({ ...body, schema: 1, channel: 'stable', minSdk: 26, keyId: 'first',
    notes, issuedAt: now, expiresAt: now + 3600 }, first.privateKey, now)
  const rawX = makeFault(rawA, oldTrust, fault.privateKey, now)
  const plan = makePlan({ ...reg, id: reg.rotationId, rawA, rawX, now })
  reg.planSha256 = sha256(plan)
  const fields = { ...body, manifestSha256: sha256(rawA), jobId: id() }
  const common = { candidateSha256: sha256('binding'), receiptSha256: sha256('receipt'),
    recipeSha256: sha256('recipe'), sourceApprovalId: id() }
  const a = { ...fields, ...common, taskId: fields.jobId, manifestKeyId: 'first', notes, status: 'signed' }
  const ledger = { sha256: sha256('signed-ledger'), state: {
    roundId: reg.roundId, rotationId: reg.rotationId, sourceCommit, phase: 'frozen', records: [a],
    pinned: repairPins(oldTrust),
  } }
  const control = {
    repair: { phase: 'frozen', rotationId: reg.rotationId, roundId: reg.roundId, sourceCommit, trustEpoch: 1 },
    authEpoch: id(), instanceId: id(), generation: 8, audienceCount: 1,
    audienceSha256: sha256('scope'), disabledSha256: sha256('disabled'),
    snapshotSha256: sha256('frozen'), ledgerSha256: sha256('published'),
    paused: true, current: null, versions: [{ fields, ...common, keyId: 'first', notesSha256: sha256(notes) }],
    withdrawnThrough: 2, highestVersionCode: 2, highestSequence: 20n,
  }
  const raw = handoff(reg, ledger, control, plan)
  reg.handoffSha256 = sha256(raw)
  const request = challenge(raw, null, now)
  function approval(role, signer) {
    return approveTransition(reg, request, role, signer.privateKey, sha256(stringify(request)))
  }
  const proof = { request, ledger: approval('ledger', signing), control: approval('control', resume) }
  return { reg, raw, rawA, rawX, plan, ledger, control, proof, now, approval, signing, fault }
}

test('fixed 64-bit incident targets the exact signed payload, never the outer envelope', () => {
  const { reg, rawA, rawX, plan, now, fault } = fixture()
  const x = verifyManifest(rawX, reg.oldTrust, now)
  const parsed = validatePlan(plan, reg.newTrust, reg.planSha256)
  assert.equal(parsed.anomaly.sequence, 9223372036854775807n)
  assert.equal(parsed.anomaly.payload.payloadSha256, sha256(Buffer.from(parseJson(rawX).payload, 'base64url')))
  const changed = signManifest({ ...x, notes: 'changed' }, fault.privateKey, now)
  assert.throws(() => makePlan({ ...reg, id: reg.rotationId, rawA, rawX: changed, now }), /故障清单/)
  for (const edited of [
    plan + '\n', plan.toString().replace('{"schema":1', '{"schema":1,"schema":1'),
    plan.toString().replace('9223372036854775807', '9223372036854775806'),
    plan.toString().replace('"versionFloor":3', '"versionFloor":2'),
    plan.toString().replace('"sequenceFloor":21', '"sequenceFloor":20'),
    plan.toString().replace('"oldEpoch":1', '"oldEpoch":2'),
  ]) assert.throws(() => validatePlan(Buffer.from(edited), reg.newTrust, sha256(edited)))
})

test('two valid approvals are required for this exact window, predecessor and purpose', () => {
  const { reg, raw, proof, now, approval, signing } = fixture()
  assert.equal(checkApprovals(reg, raw, proof, now + 599), true)
  assert.throws(() => approval('control', signing), /岗位/)
  assert.throws(() => checkApprovals(reg, raw, { ...proof, control: proof.ledger }, now))
  assert.throws(() => checkApprovals(reg, raw, proof, now - 1))
  assert.throws(() => checkApprovals(reg, raw, proof, now + 600))
  assert.throws(() => checkApprovals(reg, raw, proof, now, sha256('other')))
  assert.throws(() => checkApprovals({ ...reg, roundId: id() }, raw, proof, now))
  assert.throws(() => checkApprovals(reg, raw, { ...proof, request: challenge(raw, null, now) }, now))
  assert.throws(() => checkApprovals(reg, raw, proof, now, sha256('adopted')))
})

test('frozen handoff rejects invalidation, excess reservations, missing history and substitutions', () => {
  const { reg, ledger, control, plan } = fixture()
  for (const edit of [
    { highestSequence: 21n }, { highestVersionCode: 3 }, { paused: false }, { current: {} },
    { versions: [] }, { repair: { ...control.repair, invalidated: true } },
    { versions: [{ ...control.versions[0], receiptSha256: sha256('other') }] },
  ]) assert.throws(() => handoff(reg, ledger, { ...control, ...edit }, plan))
  const copy = structuredClone(ledger)
  copy.state.records[0].status = 'reserved'
  assert.throws(() => handoff(reg, copy, control, plan))
  assert.throws(() => handoff({ ...reg, resumeKey: reg.audienceKey }, ledger, control, plan))
})
