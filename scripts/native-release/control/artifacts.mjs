import { existsSync, mkdtempSync, readdirSync, renameSync } from 'node:fs'
import { join } from 'node:path'
import { isDeepStrictEqual } from 'node:util'
import { checkOrdinaryRecipe, repairRecipeDigest } from '../build/recipe.mjs'
import { parsePin, verifyManifest, verifyCandidate, verifyReceipt } from '../sign/protocol.mjs'
import { requireThat, sha256 } from '../sign/json.mjs'
import { apkDigest, copyBundle, dropHandoff, read, syncDir } from './storage.mjs'

// Never select the role or the expected recipe from a candidate's own metadata.
function repairRole(session, index) {
  const role = ['A', 'B', 'C'][index]
  requireThat(role, '仅接受三版演练原件')
  return { roundId: session.roundId, role, planSha256: role === 'B' ? session.planSha256 : null }
}

function readBundle(dir, { config: { trust, tools }, verifyApk, now, session }, index, stagedAt = now()) {
  if (session) requireThat(readdirSync(dir).length === 4, '演练原件目录不符')
  const raw = read(join(dir, 'manifest.json'))
  const manifest = verifyManifest(raw, trust, now())
  const candidate = read(join(dir, 'candidate.json'))
  const binding = verifyCandidate(candidate, trust)
  const source = read(join(dir, 'receipt.json'))
  const receipt = verifyReceipt(source, trust, now())
  requireThat(binding.manifestSha256 === sha256(raw) && binding.receiptSha256 === sha256(source) &&
    binding.keyId === manifest.keyId && binding.jobId === receipt.taskId, '构建记录与清单不匹配')
  for (const field of ['sourceCommit', 'versionCode', 'versionName', 'minSdk', 'notes']) {
    requireThat(receipt[field] === manifest[field], '来源不匹配 ' + field)
  }
  const apk = join(dir, 'app.apk')
  const repair = session && repairRole(session, index)
  if (repair) {
    requireThat(manifest.sequence === BigInt(20 + index) && manifest.versionCode === 2 + index &&
      manifest.versionName === '0.1.' + manifest.versionCode && manifest.sourceCommit === session.sourceCommit &&
      manifest.trustEpoch === (index === 0 ? 1 : 2) && manifest.keyId === parsePin(trust.manifestKeys[0]).id,
    '演练角色、受审提交、清单钥或发布号不符')
    requireThat(receipt.recipeSha256 === repairRecipeDigest(receipt, trust, repair), '演练构建配方不匹配')
  } else checkOrdinaryRecipe(receipt)
  verifyBytes(apk, manifest)
  verifyApk(apk, manifest, trust, tools, repair)
  const { sequence, versionCode, versionName, sourceCommit, signerSha256, apkBytes, apkSha256,
    trustEpoch, issuedAt, expiresAt, keyId, notes } = manifest
  return {
    fields: { sequence, versionCode, versionName, sourceCommit, signerSha256, apkBytes, apkSha256,
      trustEpoch, jobId: binding.jobId, manifestSha256: binding.manifestSha256 },
    notesSha256: sha256(notes), receiptSha256: binding.receiptSha256, keyId, issuedAt, expiresAt,
    ...repair && { stagedAt, candidateSha256: sha256(candidate), sourceApprovalId: receipt.approvalId,
      recipeSha256: receipt.recipeSha256 },
  }
}

function verifyBytes(path, expected) {
  const { apkSha256, apkBytes } = apkDigest(path)
  requireThat(apkBytes === expected.apkBytes && apkSha256 === expected.apkSha256, '成品摘要或长度错误')
}

export function verifyPublished({ releases }, current) {
  const dir = join(releases, String(current.sequence))
  requireThat(sha256(read(join(dir, 'manifest.json'))) === current.manifestSha256, '现行清单摘要错误')
  verifyBytes(join(dir, 'app.apk'), current)
}

export function verifyOriginal(ctx, record) {
  const index = ctx.session && [20n, 21n, 22n].indexOf(record.fields.sequence)
  const actual = readBundle(join(ctx.paths.vault, 'candidate-' + record.fields.sequence), ctx, index, record.stagedAt)
  requireThat(isDeepStrictEqual(actual, record), '暂存原件与账本不匹配')
}

function laterVersion(a, b) {
  const parts = b.split('.')
  for (const [i, n] of a.split('.').entries()) {
    if (n !== parts[i]) return BigInt(n) > BigInt(parts[i])
  }
  return false
}

export function forbidden(state, hash) {
  return state.disabled.some(item => item.apkSha256 === hash)
}

function reserve(state, record) {
  const f = record.fields
  requireThat(f.sequence > state.highestSequence && !forbidden(state, f.apkSha256), '已占用序号或禁止发布的成品')
  const last = state.versions.at(-1)
  if (last && f.versionCode === last.fields.versionCode) {
    const current = state.versions.find(item => item.fields.sequence === state.current?.sequence)
    requireThat(current && f.apkSha256 === current.fields.apkSha256 &&
      record.notesSha256 === current.notesSha256 && record.receiptSha256 === current.receiptSha256 &&
      f.versionName === current.fields.versionName && f.sourceCommit === current.fields.sourceCommit &&
      (record.expiresAt > current.expiresAt || record.keyId !== current.keyId), '仅允许原包续期或换清单钥')
  } else if (last) {
    requireThat(f.versionCode > last.fields.versionCode && laterVersion(f.versionName, last.fields.versionName) &&
      !state.versions.some(v => v.fields.jobId === f.jobId || v.fields.apkSha256 === f.apkSha256),
    '版本必须递增且任务与摘要不得复用')
  }
}

export function stage(ctx, state, source) {
  requireThat(!state.paused && !state.pending, '暂停或挑战处理中')
  const vault = ctx.paths.vault
  const temp = mkdtempSync(join(vault, 'handoff-'))
  try {
    copyBundle(source, temp)
    const record = readBundle(temp, ctx, state.versions.length)
    if (ctx.session) {
      requireThat(!state.versions.some(v => v.sourceApprovalId === record.sourceApprovalId) &&
        !state.receipts.some(r => r.approvalId === record.sourceApprovalId) &&
        !state.disabled.some(d => d.approvalId === record.sourceApprovalId), '演练批准号已占用')
    }
    reserve(state, record)
    const { sequence, versionCode, manifestSha256 } = record.fields
    const dest = join(vault, 'candidate-' + sequence)
    // A previous stage could have synced the immutable directory and died before committing.
    // Never replace that directory, including when a different bundle claims the same number.
    if (existsSync(dest)) verifyOriginal(ctx, record)
    else renameSync(temp, dest)
    syncDir(vault)
    state.versions.push(record)
    state.highestSequence = sequence
    state.highestVersionCode = versionCode
    return { status: 'staged', sequence, manifestSha256 }
  } finally {
    if (existsSync(temp)) dropHandoff(temp)
  }
}
