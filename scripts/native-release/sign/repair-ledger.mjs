// Each round starts with A. Neither legacy ledger can be converted to schema 3.
import { randomUUID } from 'node:crypto'
import { existsSync, mkdirSync, readdirSync, renameSync, rmdirSync, unlinkSync } from 'node:fs'
import { dirname, join } from 'node:path'
import { isDeepStrictEqual } from 'node:util'
import { repairRecipeDigest } from '../build/recipe.mjs'
import { checkTransition } from '../repair/plan.mjs'
import { checkBinding, checkLiveHttps, httpsBinding, registeredBinding, repairRole } from '../repair/registration.mjs'
import { verifyApk } from './apk.mjs'
import { checkDirectory, newPrivateDir, readFile, saveNew, syncDir } from './io.mjs'
import { parseJson, requireThat, seconds, sha256, stringify, utf8 } from './json.mjs'
import { checkTrust, parsePin, verifyBuildApproval, verifyCandidate, verifyManifest, verifyReceipt } from './protocol.mjs'

const maxLedger = 16 * 1024 * 1024
const filename = reg => httpsBinding(reg).httpsSha256 ? 'ledger-https.json' : 'ledger.json'
export function repairLedgerPath(ledger, reg = {}) {
  const name = filename(reg)
  const other = name === 'ledger.json' ? 'ledger-https.json' : 'ledger.json'
  requireThat(!existsSync(join(ledger, other)), '禁止混用签名账本')
  return join(ledger, name)
}
const path = ctx => repairLedgerPath(ctx.ledger, ctx)
const hex = (value, length) => typeof value === 'string' && value.length === length && /^[a-f0-9]+$/.test(value)
const maxVersions = 3

function encode(state) {
  const raw = Buffer.from(stringify({ ...state, checksum: sha256(stringify(state)) }))
  requireThat(raw.length <= maxLedger, '专用签名账本超限')
  return raw
}

// Only an observation for the external journal, never authority to reset expectedSha256.
export function repairLedgerSha256(ledger, reg = {}) {
  const raw = readFile(repairLedgerPath(ledger, reg), maxLedger)
  const state = parseJson(raw)
  checkBinding(reg, state)
  requireThat(reg.httpsSha256 ? state.schema === 3 : [1, 2].includes(state.schema), '签名账本模式不符')
  return sha256(raw)
}

function configuration(trust) {
  checkBinding({}, trust)
  checkTrust(trust)
  const { applicationId, apiOrigin, signerSha256, receiptKey, signingApprovalKey, approvalKey,
    trustEpoch, manifestKeys } = trust
  requireThat(manifestKeys.length === 2 && receiptKey && signingApprovalKey && approvalKey, '专用签名配置不完整')
  return { applicationId, apiOrigin, signerSha256, receiptKey, signingApprovalKey, approvalKey, trustEpoch, manifestKeys }
}

export const repairPins = trust => sha256(stringify(configuration(trust)))

// Positions are one-based, null at both ends until the first reservation.
function generation(trust, first, last) {
  const empty = last < first
  return { trust, pinned: repairPins(trust), first: empty ? null : first, last: empty ? null : last }
}

// Rebuild the entire header from independently registered pins and the length of the
// single history. Recompute the exact immutable A prefix, including its original checksum.
function snapshot(ctx, phase, records) {
  const { roundId, sourceCommit, rotationId, handoffSha256, planSha256 } = ctx
  const binding = registeredBinding(ctx)
  const old = configuration(ctx.oldTrust)
  requireThat(hex(roundId, 32) && hex(sourceCommit, 40) && old.trustEpoch === 1, '专用账本须从第一代开始')
  const generations = [generation(old, 1, Math.min(1, records.length))]
  const rotated = phase === 'adopted' || phase === 'complete'
  if (phase !== 'initial') requireThat(hex(rotationId, 32) && rotationId !== roundId, '换代编号错误')
  const validLength = {
    initial: records.length <= 1, frozen: records.length === 1, adopted: records.length === 1,
    complete: records.length >= 1 && records.length <= maxVersions,
  }
  requireThat(typeof phase === 'string' && validLength[phase] === true, '签名阶段或占用历史不符')
  let frozenSha256 = null
  if (rotated) {
    requireThat(hex(handoffSha256, 64) && hex(planSha256, 64), '缺少交接或计划登记')
    const next = configuration(ctx.newTrust)
    checkTransition(old, next)
    generations.push(generation(next, 2, records.length))
    frozenSha256 = sha256(encode(snapshot(ctx, 'frozen', records.slice(0, 1))))
  }
  return {
    schema: binding.httpsSha256 ? 3 : 2, ...binding, roundId, sourceCommit, phase,
    pinned: generations.at(-1).pinned, generations,
    rotationId: phase === 'initial' ? null : rotationId, handoffSha256: rotated ? handoffSha256 : null,
    planSha256: rotated ? planSha256 : null, frozenSha256, records,
  }
}

function target(state, index) {
  const trust = state.generations[index === 0 ? 0 : 1].trust
  return { trust, repair: repairRole(state, index) }
}

function checkRequest(state, index, source, approved, receipt) {
  const { trust, repair } = target(state, index)
  requireThat(source.sourceCommit === state.sourceCommit && source.versionCode === index + 2
    && source.versionName === '0.1.' + source.versionCode && approved.sequence === 20n + BigInt(index)
    && approved.manifestKeyId === parsePin(trust.manifestKeys[0]).id, '角色、来源、版本、序号或主清单钥错误')
  requireThat(approved.receiptSha256 === sha256(receipt) && approved.jobId === source.taskId
    && approved.approvalId === source.approvalId && approved.sourceCommit === source.sourceCommit
    && approved.versionCode === source.versionCode && approved.versionName === source.versionName,
  '签包批准与历史来源不符')
  requireThat(source.recipeSha256 === repairRecipeDigest(source, trust, repair), '专用配方或计划不符')
  requireThat(!state.records.slice(0, index).some(r => r.approvalId === source.approvalId || r.taskId === source.taskId),
    '跨代重复任务或批准')
}

function contents(dir, names) {
  checkDirectory(dir)
  requireThat(isDeepStrictEqual(readdirSync(dir).sort(), names.sort()), '账本目录或原件清单不符')
}

function auditRecord(ctx, state, index, archived = false) {
  const record = state.records[index]
  const { trust, repair } = target(state, index)
  const { reservedAt, signedAt, approval } = record
  requireThat(record.status === 'signed' && reservedAt >= (state.records[index - 1]?.signedAt ?? 1)
    && signedAt >= reservedAt && signedAt <= seconds(), '未核清的预留或签发时点错误')
  const dir = join(ctx.ledger, String(20 + index))
  contents(dir, ['app.apk', 'manifest.json', 'receipt.json', 'candidate.json'])
  const receipt = readFile(join(dir, 'receipt.json'))
  const source = verifyReceipt(receipt, trust, reservedAt)
  const approved = verifyBuildApproval(approval, trust, 'sign', reservedAt)
  verifyBuildApproval(approval, trust, 'sign', signedAt)
  checkRequest(state, index, source, approved, receipt)
  const raw = readFile(join(dir, 'manifest.json'))
  const manifest = verifyManifest(raw, trust, signedAt)
  const candidate = readFile(join(dir, 'candidate.json'))
  const binding = verifyCandidate(candidate, trust)
  const { apkSha256, apkBytes, expiresAt } = manifest
  const { sequence, manifestKeyId, action, receiptSha256 } = approved
  const manifestSha256 = sha256(raw)
  requireThat(isDeepStrictEqual(record, {
    ...source, ...httpsBinding(state), sourceApprovalId: source.approvalId, approvalSha256: sha256(approval), approval,
    action, receiptSha256, manifestKeyId, channel: 'stable', sequence, status: 'signed', reservedAt,
    signedAt, expiresAt, manifestSha256, apkBytes, apkSha256, candidateSha256: sha256(candidate),
  }) && isDeepStrictEqual(binding, {
    schema: 1, keyId: manifestKeyId, jobId: source.taskId, manifestSha256, receiptSha256,
  }), '签包历史或候选绑定不符')
  requireThat(manifest.keyId === manifestKeyId && manifest.sequence === sequence
    && manifest.issuedAt === signedAt && expiresAt === signedAt + 180 * 86400
    && ['sourceCommit', 'versionCode', 'versionName', 'minSdk', 'notes'].every(key => manifest[key] === source[key])
    && !state.records.slice(0, index).some(r => r.apkSha256 === apkSha256), '清单与来源冲突或成品重复')
  // Only a record from the independently anchored history has a trusted past time.
  verifyApk(join(dir, 'app.apk'), manifest, trust, ctx.tools, repair, archived ? { at: signedAt } : undefined)
}

function fence(ctx, stage, digest, state) {
  requireThat(ctx.checkFence(stage, digest, structuredClone(state)) === true, '签名端缺少有效独占登记')
}

function rotation(ctx, stage, state) {
  requireThat(ctx.verifyRotation(stage, structuredClone(state)) === true, '签名端交接证明未通过')
}

function load(ctx) {
  const raw = readFile(path(ctx), maxLedger)
  const digest = sha256(raw)
  requireThat(digest === ctx.expectedSha256, '签名账本偏离独立登记')
  const { schema, phase, records } = parseJson(raw)
  requireThat(schema === (ctx.httpsSha256 ? 3 : 2) && Array.isArray(records), '仅允许专用签名账本')
  const state = snapshot(ctx, phase, records)
  requireThat(raw.equals(encode(state)), '签名账本校验和、配置或交接前缀不符')
  fence(ctx, 'before', digest, state)
  requireThat(records.every(r => r.status === 'signed'), '存在未核清的预留，禁止继续签发')
  contents(ctx.ledger, ['.signing', filename(ctx), ...records.map((_, i) => String(20 + i))])
  if (state.handoffSha256) rotation(ctx, 'history', state)
  for (let i = 0; i < records.length; i++) auditRecord(ctx, state, i, true)
  requireThat(repairLedgerSha256(ctx.ledger, ctx) === digest, '重验期间签名账本改变')
  return { state, sha256: digest }
}

function persist(ctx, previous, state, validate) {
  const raw = encode(state)
  const digest = sha256(raw)
  const temp = join(ctx.ledger, randomUUID() + '.tmp')
  saveNew(temp, raw)
  try {
    checkLiveHttps(ctx)
    fence(ctx, 'commit', digest, state)
    validate?.()
    requireThat(previous === null ? !existsSync(path(ctx)) : repairLedgerSha256(ctx.ledger, ctx) === previous,
      '签名账本提交前态改变')
    checkLiveHttps(ctx)
  } catch (error) {
    // Remove only our own uncommitted temp on an explicit veto. A crash leaves
    // its lock and any unknown files for independent reconciliation.
    unlinkSync(temp)
    throw error
  }
  renameSync(temp, path(ctx))
  syncDir(ctx.ledger)
  requireThat(readFile(path(ctx), maxLedger).equals(raw), '签名账本回读不一致')
  fence(ctx, 'after', digest, state)
  return { state, sha256: digest }
}

function locked(ctx, run) {
  checkDirectory(ctx.ledger)
  const lock = join(ctx.ledger, '.signing')
  mkdirSync(lock, { mode: 0o700 })
  try { return run() } finally { rmdirSync(lock) }
}

export function initRepairLedger(ctx) {
  requireThat(ctx.expectedSha256 === null, '不可覆盖签名账本')
  const state = snapshot(ctx, 'initial', [])
  checkLiveHttps(ctx)
  fence(ctx, 'before', null, null)
  newPrivateDir(ctx.ledger)
  syncDir(dirname(ctx.ledger))
  return locked(ctx, () => persist(ctx, null, state))
}

export const readRepairLedger = ctx => locked(ctx, () => load(ctx))

function transition(ctx, from, to, stage) {
  return locked(ctx, () => {
    checkLiveHttps(ctx)
    const { state, sha256 } = load(ctx)
    requireThat(state.phase === from && state.records.length === 1, '换代前态不符或动作已占用')
    const next = snapshot(ctx, to, state.records)
    const confirm = stage && (() => rotation(ctx, stage, state))
    confirm?.()
    return persist(ctx, sha256, next, confirm)
  })
}

export const freezeRepairLedger = ctx => transition(ctx, 'initial', 'frozen')
export const rotateRepairLedger = ctx => transition(ctx, 'frozen', 'adopted', 'adopt')
export const completeRepairLedger = ctx => transition(ctx, 'adopted', 'complete', 'complete')

// Called only inside offline.mjs's .signing lock. Each signing has two independently
// fenced commits. Never turn a reservation found on disk back into a signing job.
export function prepareRepairSigning(ctx, input) {
  checkDirectory(join(ctx.ledger, '.signing'))
  checkLiveHttps(ctx)
  const loaded = load(ctx)
  const { state } = loaded
  const index = state.records.length
  requireThat((state.phase === 'initial' && index === 0) || (state.phase === 'complete' && index < maxVersions),
    '冻结中、未对账或三版已占用')
  const { trust, repair } = target(state, index)
  requireThat(isDeepStrictEqual(configuration(input.trust), trust), '签包信任与代次登记不符')
  let reserved
  const live = () => verifyBuildApproval(input.approval, trust, 'sign')
  return {
    state, repair,
    checkRequest: (source, approved) => checkRequest(state, index, source, approved, input.receipt),
    reserve(record) {
      requireThat(record.reservedAt >= (state.records.at(-1)?.signedAt ?? 1), '签包时钟回退')
      Object.assign(record, httpsBinding(state))
      record.approval = utf8(input.approval)
      const next = snapshot(ctx, state.phase, [...state.records, record])
      reserved = persist(ctx, loaded.sha256, next, live).sha256
    },
    finish(record, binding) {
      checkLiveHttps(ctx)
      record.candidateSha256 = sha256(binding)
      const next = snapshot(ctx, state.phase, [...state.records, record])
      auditRecord(ctx, next, index)
      persist(ctx, reserved, next, live)
    },
  }
}
