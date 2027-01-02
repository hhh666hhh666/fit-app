import { mkdirSync, renameSync, rmdirSync, unlinkSync } from 'node:fs'
import { join } from 'node:path'
import { randomUUID } from 'node:crypto'
import { checkOrdinaryRecipe } from '../build/recipe.mjs'
import { checkBinding, checkLiveHttps } from '../repair/registration.mjs'
import { apkBytes, verifyApk, verifyUnsigned } from './apk.mjs'
import { checkDirectory, newPrivateDir, readFile, saveNew, syncDir, tool } from './io.mjs'
import { parseJson, requireThat, seconds, sha256, stringify } from './json.mjs'
import { challengeKey, keyPin, loadKey, signAligned } from './keys.mjs'
import { prepareRepairSigning, repairLedgerPath } from './repair-ledger.mjs'
import {
  checkAppMode, checkTrust, parsePin, signCandidate, signManifest, verifyBuildApproval,
  verifyCandidate, verifyManifest, verifyReceipt,
} from './protocol.mjs'

const maxLedger = 16 * 1024 * 1024
const recordPath = ledger => repairLedgerPath(ledger)

function pins(trust) {
  checkBinding({}, trust)
  checkAppMode(trust, false)
  checkTrust(trust)
  const { applicationId, apiOrigin, trustEpoch, signerSha256, manifestKeys, receiptKey, signingApprovalKey } = trust
  requireThat(manifestKeys.length === 2 && receiptKey && signingApprovalKey, '签名端缺少信任材料')
  return sha256(stringify({ applicationId, apiOrigin, trustEpoch, signerSha256, manifestKeys, receiptKey, signingApprovalKey }))
}

function serialize(state) {
  const raw = stringify({ ...state, checksum: sha256(stringify(state)) })
  requireThat(Buffer.byteLength(raw) <= maxLedger, '账本已达上限，请停签核对')
  return raw
}

export function initLedger(ledger, trust) {
  const pinned = pins(trust)
  newPrivateDir(ledger)
  saveNew(recordPath(ledger), serialize({ schema: 1, pinned, records: [] }))
}

function commit(ledger, state) {
  const temp = join(ledger, randomUUID() + '.tmp')
  saveNew(temp, serialize(state))
  renameSync(temp, recordPath(ledger))
  syncDir(ledger)
}

export function readLedger(ledger, trust) {
  checkDirectory(ledger)
  const { checksum, ...state } = parseJson(readFile(recordPath(ledger), maxLedger))
  checkBinding({}, state)
  requireThat(checksum === sha256(stringify(state)) && state.schema === 1 && state.pinned === pins(trust)
    && Array.isArray(state.records), '账本或信任根不匹配')
  for (const record of state.records) {
    checkBinding({}, record)
    checkOrdinaryRecipe(record)
  }
  return state
}

export function verifyOrdinaryReceipt(raw, trust, now) {
  checkBinding({}, trust)
  checkAppMode(trust, false)
  const source = verifyReceipt(raw, trust, now)
  checkOrdinaryRecipe(source)
  return source
}

function later(a, b) {
  const parts = b.split('.')
  for (const [i, value] of a.split('.').entries()) {
    if (value !== parts[i]) return BigInt(value) > BigInt(parts[i])
  }
  return false
}

function request(input, state, action, session) {
  const { receipt, approval, trust, manifestDir, role = 'manifest' } = input
  const source = session ? verifyReceipt(receipt, trust) : verifyOrdinaryReceipt(receipt, trust)
  const approved = verifyBuildApproval(approval, trust, action)
  const key = keyPin(manifestDir, role)
  requireThat(['manifest', 'reserve'].includes(role) && trust.manifestKeys.includes(key)
    && parsePin(key).id === approved.manifestKeyId, '清单签名钥未获批准')
  requireThat(approved.receiptSha256 === sha256(receipt) && approved.jobId === source.taskId
    && approved.versionCode === source.versionCode && approved.versionName === source.versionName
    && approved.sourceCommit === source.sourceCommit, '签包授权与来源不符')
  const previous = state.records.at(-1)
  requireThat(!previous || approved.sequence > previous.sequence, '发布序号已占用')
  requireThat(!state.records.some(item => item.approvalId === approved.approvalId), '签名批准已使用')
  if (action === 'sign') {
    requireThat(source.approvalId === approved.approvalId && !state.records.some(item => item.taskId === source.taskId),
      '构建任务未获批准或重复')
    requireThat(!previous || approved.versionCode > previous.versionCode && later(approved.versionName, previous.versionName),
      '版本须严格递增')
  } else {
    requireThat(previous?.status === 'signed' && approved.previousManifestSha256 === previous.manifestSha256
      && approved.receiptSha256 === previous.receiptSha256, '续期须独立批准最近同一成品')
  }
  return { source, approved, previous }
}

function reserve(input, state, source, approved, session) {
  const { sequence, approvalId, receiptSha256, manifestKeyId, action } = approved
  const record = {
    ...source, sourceApprovalId: source.approvalId, approvalId, approvalSha256: sha256(input.approval),
    action, receiptSha256, manifestKeyId, channel: 'stable', sequence, status: 'reserved', reservedAt: seconds(),
  }
  if (session) session.reserve(record)
  else {
    state.records.push(record)
    commit(input.ledger, state)
  }
  return record
}

function existing(input, previous) {
  const { ledger, trust, tools } = input
  const dir = join(ledger, String(previous.sequence))
  checkDirectory(dir)
  const raw = readFile(join(dir, 'manifest.json'))
  const original = verifyManifest(raw, trust, previous.signedAt)
  const binding = verifyCandidate(readFile(join(dir, 'candidate.json')), trust)
  const receipt = readFile(join(dir, 'receipt.json'))
  const source = verifyOrdinaryReceipt(receipt, trust, previous.signedAt)
  requireThat(sha256(raw) === previous.manifestSha256 && binding.manifestSha256 === previous.manifestSha256
    && binding.receiptSha256 === previous.receiptSha256 && binding.keyId === original.keyId
    && source.recipeSha256 === previous.recipeSha256 && sha256(receipt) === previous.receiptSha256, '归档摘要不符')
  const apk = join(dir, 'app.apk')
  verifyApk(apk, original, trust, tools)
  return apkBytes(apk, original.apkBytes, original.apkSha256)
}

function finish(input, state, record, key, bytes, dir, session, ctx) {
  const { trust, tools, receipt, ledger } = input
  const { manifestKeyId: keyId, sequence, applicationId, apiOrigin, trustEpoch, signerSha256, sourceCommit,
    versionCode, versionName, minSdk, notes, receiptSha256, taskId: jobId } = record
  const apk = join(dir, 'app.apk')
  saveNew(apk, bytes)
  const body = {
    schema: 1, keyId, applicationId, apiOrigin, trustEpoch, channel: 'stable', signerSha256, sourceCommit,
    versionCode, versionName, minSdk, notes, sequence, apkBytes: bytes.length, apkSha256: sha256(bytes),
  }
  verifyApk(apk, body, trust, tools, session?.repair)
  verifyBuildApproval(input.approval, trust, record.action)
  checkLiveHttps(ctx)
  const signedAt = seconds()
  const expiresAt = signedAt + 180 * 86400
  const raw = signManifest({ ...body, issuedAt: signedAt, expiresAt }, key)
  verifyManifest(raw, trust)
  const manifestSha256 = sha256(raw)
  const binding = signCandidate({ schema: 1, keyId, jobId, manifestSha256, receiptSha256 }, key)
  verifyCandidate(binding, trust)
  saveNew(join(dir, 'receipt.json'), receipt)
  saveNew(join(dir, 'manifest.json'), raw)
  saveNew(join(dir, 'candidate.json'), binding)
  Object.assign(record, { signedAt, expiresAt, manifestSha256, status: 'signed',
    apkBytes: body.apkBytes, apkSha256: body.apkSha256 })
  if (session) session.finish(record, binding)
  else commit(ledger, state)
  return dir
}

function run(input, action, ctx) {
  // Connection policy is never selected by a signing job or by the ordinary CLI.
  checkBinding({}, input, input.trust)
  checkAppMode(input.trust, !!ctx?.httpsSha256)
  const { ledger, trust, tools, apk, apkDir, apkPass, manifestDir, manifestPass, role = 'manifest' } = input
  checkDirectory(ledger)
  const lock = join(ledger, '.signing')
  mkdirSync(lock, { mode: 0o700 })
  try {
    const session = ctx && prepareRepairSigning(ctx, input)
    const state = session?.state ?? readLedger(ledger, trust)
    const { source, approved, previous } = request(input, state, action, session)
    session?.checkRequest(source, approved)
    const destination = join(ledger, String(approved.sequence))
    const key = loadKey(manifestDir, manifestPass, role)
    let original
    if (action === 'renew') {
      requireThat(previous.manifestKeyId !== approved.manifestKeyId || seconds() + 180 * 86400 > previous.expiresAt,
        '未延长有效期或变更清单钥')
      original = existing(input, previous)
    } else {
      // Only the isolated copy is ever handed to Android tools.
      const path = join(lock, 'unsigned.apk')
      saveNew(path, apkBytes(apk, source.unsignedBytes, source.unsignedSha256))
      verifyUnsigned(path, source, trust, tools, session?.repair)
      tool(tools, 'zipalign', ['-p', '4', path, join(lock, 'aligned.apk')])
      challengeKey(apkDir, apkPass, 'apk', trust.signerSha256, tools)
    }
    verifyBuildApproval(input.approval, trust, action)
    const record = reserve(input, state, source, approved, session)
    // Once reserved, even an indeterminate failure burns this version, task and sequence.
    mkdirSync(destination, { mode: 0o700 })
    if (action === 'sign') {
      const signed = join(lock, 'signed.apk')
      checkLiveHttps(ctx)
      signAligned(tools, join(lock, 'aligned.apk'), signed, apkDir, apkPass, trust.signerSha256, trust.applicationId)
      original = readFile(signed, 268435456)
    }
    return finish(input, state, record, key, original, destination, session, ctx)
  } finally {
    for (const name of ['unsigned.apk', 'aligned.apk', 'signed.apk']) {
      try { unlinkSync(join(lock, name)) } catch (e) { if (e.code !== 'ENOENT') throw e }
    }
    rmdirSync(lock)
  }
}

export const signBuild = input => run(input, 'sign')
export const renewManifest = input => run(input, 'renew')

// The coordinator supplies the pinned directory and toolchain. Keep the legacy
// CLI on schema 1 even if a candidate provides extra fields.
export function signRepairBuild(input, ctx) {
  requireThat(ctx && (input.ledger === undefined || input.ledger === ctx.ledger)
    && (input.role ?? 'manifest') === 'manifest', '仅允许专用账本和主清单钥')
  return run({ ...input, ledger: ctx.ledger, tools: ctx.tools }, 'sign', ctx)
}
