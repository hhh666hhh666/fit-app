import { readdirSync } from 'node:fs'
import { join } from 'node:path'
import { isDeepStrictEqual } from 'node:util'
import { checkTransition } from '../repair/plan.mjs'
import { checkBinding, checkLiveHttps, registeredBinding } from '../repair/registration.mjs'
import { requireThat } from '../sign/json.mjs'
import { verifyOriginal } from './artifacts.mjs'
import { digest, id, read } from './storage.mjs'

const hex = (value, length) => typeof value === 'string' && value.length === length && /^[a-f0-9]+$/.test(value)
const changing = phase => phase === 'frozen' || phase === 'adopted'

// The trusted coordinator supplies both sets of pins, independently of the snapshot
// and candidate. A persisted epoch selects which set is active after a restart.
export function prepareRepair(config, session, op, authority) {
  requireThat(session && session.root === config.root && hex(session.roundId, 32) && hex(session.rotationId, 32) &&
    session.roundId !== session.rotationId && hex(session.sourceCommit, 40) &&
    typeof session.checkFence === 'function' && typeof session.verifyRotation === 'function' &&
    (op === 'init' ? session.expectedSha256 === null : hex(session.expectedSha256, 64)), '缺失演练登记或操作前态')
  const { oldTrust, newTrust } = session
  registeredBinding(session)
  requireThat(isDeepStrictEqual(config.trust, oldTrust), '演练须从第一代固定配置启动')
  checkTransition(oldTrust, newTrust, [config.resumeKey, config.audienceKey])
  return { 1: authority(config), 2: authority({ ...config, trust: newTrust }) }
}

export function initialRepair({ session, authorities }) {
  const { roundId, sourceCommit, root } = session
  const binding = registeredBinding(session)
  const registrationSha256 = digest({ root, authorities, ...binding })
  return { ...binding.httpsSha256 && { schema: 2, ...binding },
    roundId, sourceCommit, registrationSha256, trustEpoch: 1, phase: 'initial', rotationId: null, handoffSha256: null,
    planSha256: null, usedRotationIds: [], invalidated: false }
}

export function fence(ctx, stage, digest, state) {
  requireThat(ctx.session.checkFence(stage, digest, structuredClone(state)) === true, '演练独占登记核对失败')
}

function rotation(ctx, stage, state) {
  requireThat(ctx.session.verifyRotation(stage, structuredClone(state)) === true, '演练换代证明核对失败')
}

function assertState(ctx, state) {
  const { session, authorities } = ctx
  requireThat([state.instanceId, state.authEpoch, state.audienceId].every(value => hex(value, 32)) &&
    [state.versions, state.receipts, state.disabled].every(Array.isArray) &&
    Number.isSafeInteger(state.withdrawnThrough) && state.withdrawnThrough >= 0 &&
    state.withdrawnThrough <= state.highestVersionCode && Number.isSafeInteger(state.updatedAt) &&
    (state.pending === null || hex(state.pending?.approvalId, 32)), '演练私有字段缺失或损坏')
  const { phase, trustEpoch, invalidated } = state.repair
  const expected = initialRepair(ctx)
  requireThat(['initial', 'frozen', 'adopted', 'complete'].includes(phase) && typeof invalidated === 'boolean' &&
    (!invalidated || changing(phase)), '演练换代阶段不符')
  if (phase !== 'initial') {
    Object.assign(expected, { phase, rotationId: session.rotationId, invalidated })
  }
  if (phase === 'adopted' || phase === 'complete') {
    const { planSha256, handoffSha256 } = session
    requireThat(hex(planSha256, 64) && hex(handoffSha256, 64), '缺少交接或计划摘要')
    Object.assign(expected, { trustEpoch: 2, planSha256, handoffSha256, usedRotationIds: [session.rotationId] })
  }
  requireThat(isDeepStrictEqual(state.repair, expected) && state.authority === authorities[trustEpoch],
    '演练登记与私有快照不符')
  ctx.config = { ...ctx.config, trust: trustEpoch === 1 ? session.oldTrust : session.newTrust }
}

function verifyHistory(ctx, state) {
  const { versions, current, repair } = state
  const count = versions.length
  requireThat(count <= (repair.trustEpoch === 1 ? 1 : 3) && (repair.phase === 'initial' || count >= 1) &&
    (!changing(repair.phase) || count === 1 && state.paused && !current), '演练版本历史或暂停状态不符')
  const tasks = new Set()
  const approvals = new Set()
  const apks = new Set()
  for (const [i, record] of versions.entries()) {
    const f = record.fields
    requireThat(f.sequence === BigInt(20 + i) && Number.isSafeInteger(record.stagedAt) &&
      record.stagedAt <= state.updatedAt && record.stagedAt >= (versions[i - 1]?.stagedAt ?? 1) &&
      !tasks.has(f.jobId) && !apks.has(f.apkSha256) && !approvals.has(record.sourceApprovalId), '演练历史断档或重复')
    tasks.add(f.jobId)
    apks.add(f.apkSha256)
    approvals.add(record.sourceApprovalId)
    const trust = i === 0 ? ctx.session.oldTrust : ctx.session.newTrust
    // The staging time is bound by the external snapshot. Live actions separately
    // recheck the same bytes with today's clock and the currently active pins.
    verifyOriginal({ ...ctx, config: { ...ctx.config, trust }, now: () => record.stagedAt }, record, { at: record.stagedAt })
  }
  verifyReceipts(state, approvals)
  if (repair.phase !== 'initial') withdrawnA(state)
}

function verifyReceipts(state, approvals) {
  let current = null
  let generation = 0
  for (const r of state.receipts) {
    checkBinding(state.repair, r)
    requireThat(hex(r.approvalId, 32) && !approvals.has(r.approvalId) && r.time < r.expiresAt &&
      r.time <= state.updatedAt && r.generation > generation && r.generation <= state.generation &&
      (current?.sequence ?? null) === r.previousSequence && (current?.manifestSha256 ?? null) === r.previousManifestSha256,
    '演练审批收据重复、时间或前任不符')
    generation = r.generation
    approvals.add(r.approvalId)
    if (r.action === 'audience') continue
    if (r.action === 'resume-empty') {
      requireThat(current === null, '恢复空通道时仍有指针')
      continue
    }
    const record = state.versions.find(v => v.fields.sequence === r.sequence)
    requireThat(record && record.fields.manifestSha256 === r.manifestSha256, '审批收据与原件不符')
    const { sequence, manifestSha256, apkSha256 } = record.fields
    if (r.action === 'activate') {
      requireThat(r.time >= record.stagedAt && r.time < record.expiresAt &&
        r.previousSequence === (sequence === 22n ? 21n : null), '演练放行前任或时点错误')
      current = { sequence, manifestSha256, apkSha256 }
    } else {
      requireThat((r.action === 'reject' || r.action === 'withdraw' && current?.sequence === sequence) &&
        state.disabled.some(d => d.reason === r.action && d.approvalId === r.approvalId &&
          d.apkSha256 === apkSha256 && d.sequence === sequence), '演练禁用记录缺失')
      if (r.action === 'withdraw') current = null
    }
  }
  requireThat(isDeepStrictEqual(current, state.current), '现行指针与放行历史不符')
}

function withdrawnA({ versions, receipts, disabled, withdrawnThrough }) {
  const a = versions[0].fields
  const activation = receipts.find(r => r.action === 'activate' && r.sequence === a.sequence)
  const withdrawn = receipts.find(r => r.action === 'withdraw' && r.sequence === a.sequence)
  requireThat(activation?.manifestSha256 === a.manifestSha256 && withdrawn?.manifestSha256 === a.manifestSha256 &&
    activation.generation < withdrawn.generation && withdrawnThrough >= a.versionCode &&
    disabled.some(d => d.reason === 'withdraw' && d.approvalId === withdrawn.approvalId &&
      d.sequence === a.sequence && d.apkSha256 === a.apkSha256), '缺少原版放行、撤下或禁用记录')
}

function ready(ctx, state) {
  requireThat(state.paused && !state.current && !state.pending && !state.repair.invalidated &&
    state.highestSequence === 20n && state.highestVersionCode === 2 && state.withdrawnThrough === 2 &&
    state.versions.length === 1 && state.disabled.filter(d => d.apkSha256).length === 1 &&
    !state.receipts.some(r => r.action === 'reject'), '换代须已暂停、撤下且只有原版历史')
  const candidates = readdirSync(ctx.paths.vault).filter(name => name.startsWith('candidate-'))
  requireThat(candidates.length === 1 && candidates[0] === 'candidate-20', '存在未核清的候选')
  requireThat(state.audience.length && read(join(ctx.paths.api, 'migration.ready'), 32).equals(Buffer.from(state.authEpoch)),
    '未核实认证代次或范围为空')
  ctx.verifyAudience(ctx.paths.api, state.audience, state.authEpoch)
}

export function guardRepair(ctx, state, [op, arg]) {
  assertState(ctx, state)
  const { phase, invalidated } = state.repair
  const action = op === 'challenge' ? arg : op === 'submit' ? state.pending?.action : null
  // Only audit and risk-reducing changes survive expiration. Audience changes
  // are classified after the controller has read and compared the actual grants.
  ctx.safeAfterExpiry = ['inspect', 'receipt', 'pause', 'cancel'].includes(op) ||
    ['withdraw', 'reject'].includes(action)
  if (!ctx.safeAfterExpiry && action !== 'audience') checkLiveHttps(ctx.session, ctx.now)
  // Revocation and pause remain available even if an original or a proof was lost.
  if (op === 'pause' || phase !== 'initial' && (action === 'audience' || op === 'cancel')) return
  requireThat(!['rotate', 'restore'].includes(op) && action !== 'resume', '演练禁止普通轮换、恢复或重开原指针')
  verifyHistory(ctx, state)
  if (state.repair.trustEpoch === 2) rotation(ctx, 'history', state)
  if (['inspect', 'receipt'].includes(op)) return
  requireThat(!invalidated && (!changing(phase) || ['adopt', 'complete'].includes(op)), '换代条件已失效或未完成')
  if (op === 'check-delivery') {
    requireThat(phase === 'complete' && !state.pending && state.current?.sequence === 21n &&
      state.highestSequence === 21n, '只可核对现行修复版')
  }
  if (op === 'stage' || action === 'resume-empty') {
    const n = state.versions.length
    requireThat(phase === 'initial' && n === 0 || phase === 'complete' &&
      (n === 1 && !state.current || op === 'stage' && n === 2 && state.current?.sequence === 21n),
    '演练前任不符或已占用发布号')
  }
}

export function invalidateRotation(state) {
  if (state.repair && changing(state.repair.phase)) state.repair.invalidated = true
}

export function advanceRepair(ctx, state, op) {
  const { session: { rotationId, handoffSha256, planSha256, newTrust } } = ctx
  const r = state.repair
  const from = { freeze: 'initial', adopt: 'frozen', complete: 'adopted' }
  requireThat(from[op] === r.phase, '演练换代步骤不符或编号已使用')
  ready(ctx, state)
  const preimage = structuredClone(state)
  if (op === 'freeze') {
    Object.assign(r, { phase: 'frozen', rotationId })
    withdrawnA(state)
  } else {
    rotation(ctx, op, preimage)
    if (op === 'adopt') {
      requireThat(hex(planSha256, 64) && hex(handoffSha256, 64), '交接或计划摘要错误')
      Object.assign(r, { phase: 'adopted', trustEpoch: 2, handoffSha256, planSha256 })
      r.usedRotationIds.push(rotationId)
      ctx.config = { ...ctx.config, trust: newTrust }
      state.authority = ctx.authorities[2]
      state.instanceId = id()
    } else {
      r.phase = 'complete'
    }
  }
  // Recheck the precise old state and the approval window immediately before publication.
  ctx.recheck = () => {
    ready(ctx, preimage)
    if (op !== 'freeze') rotation(ctx, op, preimage)
  }
}
