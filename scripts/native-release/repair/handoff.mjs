// Isolated cross-epoch handoff. Authority comes from the independently registered
// public keys and the frozen snapshots, never from material in an approval.
import { randomBytes, sign, verify } from 'node:crypto'
import { isDeepStrictEqual } from 'node:util'
import { parseJson, requireThat, seconds, sha256, stringify } from '../sign/json.mjs'
import { parsePin } from '../sign/protocol.mjs'
import { repairPins as pins } from '../sign/repair-ledger.mjs'
import { checkTransition, validatePlan } from './plan.mjs'
import { checkArchivedHttps, checkBinding, checkLiveHttps, httpsBinding, registeredBinding } from './registration.mjs'

const token = () => randomBytes(16).toString('hex')
const id = value => typeof value === 'string' && /^[0-9a-f]{32}$/.test(value)
const digest = value => typeof value === 'string' && /^[0-9a-f]{64}$/.test(value)
const hash = obj => sha256(stringify(obj))

// Construct from the verified, locked reads of both stores. Keep the exact
// frozen bytes for auditing after the live stores have moved on.
export function handoff(reg, ledger, channel, rawPlan) {
  const { roundId, rotationId, oldTrust, newTrust, sourceCommit, resumeKey, audienceKey, planSha256 } = reg
  const binding = registeredBinding(reg)
  checkTransition(oldTrust, newTrust, [resumeKey, audienceKey])
  const plan = validatePlan(rawPlan, newTrust, planSha256)
  const { state, sha256: ledgerSha256 } = ledger
  const { authEpoch, generation, instanceId, audienceSha256, disabledSha256,
    snapshotSha256, ledgerSha256: checkpoint } = channel
  requireThat([roundId, rotationId, authEpoch, instanceId].every(id) && rotationId !== roundId &&
    [ledgerSha256, snapshotSha256, checkpoint, audienceSha256, disabledSha256].every(digest) &&
    Number.isSafeInteger(generation) && generation > 0 && plan.id === rotationId,
  '交接标识或检查点错误')
  requireThat(state.phase === 'frozen' && state.roundId === roundId && state.rotationId === rotationId &&
    state.sourceCommit === sourceCommit && state.pinned === pins(oldTrust) && state.records.length === 1 &&
    !channel.repair.invalidated && channel.repair.sourceCommit === sourceCommit &&
    channel.repair.phase === 'frozen' && channel.repair.roundId === roundId &&
    channel.repair.rotationId === rotationId && channel.repair.trustEpoch === 1 &&
    channel.paused && channel.current === null && !channel.pending && !channel.staged &&
    channel.audienceCount > 0 && channel.versions.length === 1 &&
    channel.withdrawnThrough === 2 && channel.highestSequence === 20n && channel.highestVersionCode === 2,
  '交接前必须两侧冻结、撤下 A 且无其他占号')
  const a = state.records[0]
  const v = channel.versions[0]
  checkBinding(reg, state, channel.repair, a, v)
  requireThat(binding.httpsSha256 ? state.schema === 3 && channel.repair.schema === 2 :
    (state.schema === undefined || state.schema === 2) && channel.repair.schema === undefined, '冻结快照模式不符')
  const p = plan.normal.payload
  const expectedOld = oldTrust.manifestKeys.map(pin => {
    const { id: keyId, b64 } = parsePin(pin)
    return { keyId, spkiSha256: sha256(Buffer.from(b64, 'base64')) }
  })
  requireThat(isDeepStrictEqual(expectedOld, plan.oldKeys) && a.status === 'signed' &&
    a.sequence === 20n && a.versionCode === 2 && a.versionName === '0.1.2' && a.trustEpoch === 1 &&
    a.sourceCommit === sourceCommit && a.sourceCommit === p.sourceCommit &&
    a.signerSha256 === oldTrust.signerSha256 && a.apkSha256 === p.apkSha256 &&
    a.apkBytes === p.apkBytes && sha256(a.notes) === p.notesSha256 && a.manifestKeyId === p.keyId &&
    v.candidateSha256 === a.candidateSha256 && v.sourceApprovalId === a.sourceApprovalId &&
    v.recipeSha256 === a.recipeSha256 && v.receiptSha256 === a.receiptSha256 && v.keyId === a.manifestKeyId && v.notesSha256 === p.notesSha256 &&
    v.fields.jobId === a.taskId && digest(a.manifestSha256) && digest(a.receiptSha256) &&
    ['sequence', 'versionCode', 'versionName', 'trustEpoch', 'sourceCommit', 'signerSha256',
      'manifestSha256', 'apkSha256', 'apkBytes'].every(k => v.fields[k] === a[k]),
  '原件、历史与迁移计划不一致')
  return Buffer.from(stringify({
    schema: binding.httpsSha256 ? 2 : 1, ...binding, environment: 'isolated', channel: 'stable',
    roundId, rotationId, sourceCommit,
    applicationId: oldTrust.applicationId, apiOrigin: oldTrust.apiOrigin, signerSha256: oldTrust.signerSha256,
    oldEpoch: 1, newEpoch: 2, oldPins: pins(oldTrust), newPins: pins(newTrust),
    approvalPins: hash([resumeKey, audienceKey]), ledgerSha256, snapshotSha256, checkpoint,
    instanceId, generation, authEpoch, audienceSha256, disabledSha256, paused: true, current: null,
    highestSequence: a.sequence, highestVersionCode: a.versionCode, versionName: a.versionName,
    original: a.manifestSha256, planSha256,
    repair: { sequence: 21n, versionCode: 3 }, successor: { sequence: 22n, versionCode: 4 },
  }))
}

const keyFor = (reg, role) => {
  requireThat(role === 'ledger' || role === 'control', '未知交接岗位')
  return parsePin(role === 'ledger' ? reg.oldTrust.signingApprovalKey : reg.resumeKey)
}
const input = (role, body) => Buffer.from('fit-native-repair-' + role +
  (body.httpsSha256 ? '-v2\0' : '-v1\0') + stringify(body))

function handoffBinding(record) {
  const binding = httpsBinding(record)
  requireThat(record.schema === (binding.httpsSha256 ? 2 : 1), '交接格式与隔离连接模式不符')
  return binding
}

// A new pair of approvals can authorize only the missing step after a partial commit.
export function challenge(raw, adoptedLedger = null, now = seconds()) {
  requireThat(adoptedLedger === null || digest(adoptedLedger), '承接回执有误')
  return { handoffSha256: sha256(raw), ...handoffBinding(parseJson(raw)), adoptedLedger, challenge: token(),
    issuedAt: now, expiresAt: now + 600 }
}

export function approveTransition(reg, request, role, privateKey, expectedRequestHash) {
  const { id: keyId, publicKey } = keyFor(reg, role)
  checkBinding(registeredBinding(reg), request)
  checkLiveHttps(reg)
  requireThat(request.handoffSha256 === reg.handoffSha256 && digest(reg.handoffSha256), '换代批准与交接登记不符')
  requireThat(digest(expectedRequestHash) && hash(request) === expectedRequestHash, '申请与受审原件不一致')
  const body = { ...request, role, keyId, approvalId: token() }
  const signature = sign('sha256', input(role, body), privateKey)
  requireThat(verify('sha256', input(role, body), publicKey, signature), '批准岗位不符')
  return { ...body, signature: signature.toString('base64url') }
}

export function checkApprovals(reg, raw, proof, at, adoptedLedger = null) {
  const { request } = proof
  const { issuedAt, expiresAt } = request
  const record = parseJson(raw)
  const binding = registeredBinding(reg)
  checkBinding(binding, handoffBinding(record), request, proof.ledger, proof.control)
  if (binding.httpsSha256) checkArchivedHttps(reg, at)
  requireThat(record.roundId === reg.roundId && record.rotationId === reg.rotationId &&
    record.oldPins === pins(reg.oldTrust) && record.newPins === pins(reg.newTrust) &&
    record.approvalPins === hash([reg.resumeKey, reg.audienceKey]) &&
    record.planSha256 === reg.planSha256 && reg.handoffSha256 === sha256(raw) &&
    id(request.challenge) && [at, issuedAt, expiresAt].every(Number.isSafeInteger) &&
    issuedAt > 0 && issuedAt <= at && at < expiresAt && expiresAt - issuedAt <= 600 &&
    stringify(request) === stringify({ handoffSha256: reg.handoffSha256, ...binding, adoptedLedger,
      challenge: request.challenge, issuedAt, expiresAt }), '换代挑战已失效或前态不符')
  for (const role of ['ledger', 'control']) {
    const { id: keyId, publicKey } = keyFor(reg, role)
    const { signature, ...body } = proof[role]
    const bytes = Buffer.from(signature, 'base64url')
    requireThat(id(body.approvalId) && stringify(body) === stringify({ ...request, role, keyId,
      approvalId: body.approvalId }) && bytes.length <= 72 && bytes.toString('base64url') === signature &&
      verify('sha256', input(role, body), publicKey, bytes), '换代批准缺失或无效')
  }
  requireThat(proof.ledger.approvalId !== proof.control.approvalId, '批准编号重复')
  return true
}
