import { join } from 'node:path'
import { isDeepStrictEqual } from 'node:util'
import { checkLiveHttps, httpsBinding } from '../repair/registration.mjs'
import { parseJson, requireThat, sha256 } from '../sign/json.mjs'
import { parsePin, verifyApproval } from '../sign/protocol.mjs'
import { forbidden, verifyOriginal, verifyPublished } from './artifacts.mjs'
import { digest, id, publish, read, saveScope } from './storage.mjs'

export function scope(grants) {
  requireThat(Array.isArray(grants) && grants.every(g => typeof g === 'string' && /^[a-f0-9]{32}$/.test(g)) &&
    new Set(grants).size === grants.length, '邀请号必须唯一且为 128 位')
  // Lower-case fixed-width hex has the same lexical order as the raw octets.
  return sha256(Buffer.from(grants.toSorted().join(''), 'hex'))
}

export function invalidate(state, reason) {
  if (state.pending) state.disabled.push({ reason, approvalId: state.pending.approvalId })
  state.pending = null
}

function key(config, action) {
  switch (action) {
    case 'audience': return config.audienceKey
    case 'resume':
    case 'resume-empty': return config.resumeKey
    case 'activate':
    case 'reject':
    case 'withdraw': return config.trust.approvalKey
    default: throw new Error('未知批准动作')
  }
}

function validateScope(ctx, grants, epoch) {
  requireThat(grants.length > 0 && read(join(ctx.paths.api, 'migration.ready'), 32).equals(Buffer.from(epoch)),
    '未核实迁移标记或范围为空')
  ctx.verifyAudience(ctx.paths.api, grants, epoch)
}

function recordFor(state, sequence) {
  const record = state.versions.find(v => v.fields.sequence === sequence)
  requireThat(record && !forbidden(state, record.fields.apkSha256), '无记录或已禁用')
  return record
}

function expected(ctx, state, request, grants) {
  const { action, challenge, approvalId, issuedAt, expiresAt } = request
  const { config: { trust, environment } } = ctx
  const { current, paused, authEpoch, highestSequence, highestVersionCode } = state
  const body = {
    schema: 1, keyId: parsePin(key(ctx.config, action)).id, action, environment, instanceId: state.instanceId,
    apiOrigin: trust.apiOrigin, applicationId: trust.applicationId, channel: 'stable', authEpoch,
    audienceId: action === 'audience' ? request.audienceId : state.audienceId, audienceSha256: scope(grants),
    previousSequence: current?.sequence ?? null, previousManifestSha256: current?.manifestSha256 ?? null,
    generation: state.generation, challenge, approvalId, issuedAt, expiresAt,
    highestSequence, highestVersionCode, disabledSha256: digest(state.disabled),
  }

  if (action === 'audience') {
    const old = new Set(state.audience)
    if (state.repair) {
      ctx.safeAfterExpiry = grants.length < old.size && grants.every(g => old.has(g))
      requireThat(state.repair.phase === 'initial' || ctx.safeAfterExpiry, '冻结后仅可紧急收窄受众')
      if (!ctx.safeAfterExpiry) checkLiveHttps(ctx.session, ctx.now)
    }
    // Revocation must remain possible after account deletion or loss of the database.
    if (grants.some(grant => !old.has(grant))) validateScope(ctx, grants, authEpoch)
  } else if (action === 'withdraw') {
    requireThat(paused && current, '须先暂停现行版本')
  } else if (action === 'resume' || action === 'resume-empty') {
    requireThat(paused && (action === 'resume') === !!current, '当前指针与恢复动作不符')
    validateScope(ctx, grants, authEpoch)
    if (current) verifyOriginal(ctx, recordFor(state, current.sequence))
  } else {
    const record = recordFor(state, request.sequence)
    const f = record.fields
    requireThat(f.sequence > (current?.sequence ?? 0n), '不能重复激活或拒发已放行版本')
    if (action === 'activate') {
      requireThat(!paused && f.sequence === highestSequence && f.versionCode > state.withdrawnThrough, '须开放通道并换用最新可放行版本')
      validateScope(ctx, grants, authEpoch)
      verifyOriginal(ctx, record)
    } else {
      requireThat(current?.apkSha256 !== f.apkSha256, '同一成品须暂停并撤下')
    }
    Object.assign(body, f)
  }
  return body
}

export function challenge(ctx, state, action, arg) {
  requireThat(!state.pending, '先取消未用挑战')
  const issuedAt = ctx.now()
  const request = { action, challenge: id(), approvalId: id(), issuedAt, expiresAt: issuedAt + 600 }
  let grants = state.audience
  if (action === 'audience') {
    grants = parseJson(read(arg, 1024 * 1024))
    request.audienceId = id()
  } else if (action === 'activate' || action === 'reject') {
    requireThat(typeof arg === 'string' && /^[1-9]\d{0,18}$/.test(arg), '序号无效')
    request.sequence = BigInt(arg)
  } else {
    requireThat(arg === undefined, '此动作不接受附加参数')
  }
  const body = expected(ctx, state, request, grants)
  if (action === 'audience') saveScope(ctx.paths, body.audienceId, grants)
  state.pending = body
  return body
}

function apply(ctx, state, body, grants) {
  const { action, approvalId } = body
  switch (action) {
    case 'withdraw':
    case 'reject': {
      const { apkSha256, sequence } = action === 'withdraw' ? state.current : body
      state.disabled.push({ reason: action, approvalId, apkSha256, sequence })
      if (action === 'withdraw') {
        state.withdrawnThrough = state.highestVersionCode
        state.current = null
      }
      break
    }
    case 'audience':
      state.audience = grants
      state.audienceId = body.audienceId
      if (!grants.length) state.paused = true
      break
    case 'resume-empty':
      state.paused = false
      break
    case 'activate':
    case 'resume': {
      const { fields, expiresAt } = recordFor(state, body.sequence ?? state.current.sequence)
      const { sequence, manifestSha256, apkSha256 } = fields
      publish(ctx.paths, sequence)
      verifyPublished(ctx.paths, fields)
      validateScope(ctx, grants, body.authEpoch)
      requireThat(ctx.now() < expiresAt, '清单已过期')
      state.current = { sequence, manifestSha256, apkSha256 }
      state.paused = false
      break
    }
    default: throw new Error('无效的批准动作')
  }
}

export function submit(ctx, state, file) {
  const raw = read(file)
  const approvalSha256 = sha256(raw)
  const last = state.receipts.at(-1)
  if (last && last.approvalSha256 === approvalSha256) {
    requireThat(last.action === 'activate' && last.generation === state.generation && !state.paused &&
      state.current?.sequence === last.sequence && ctx.now() < last.expiresAt &&
      ctx.now() < recordFor(state, last.sequence).expiresAt, '仅可查询历史收据')
    return { receipt: last, replay: true }
  }

  const request = state.pending
  requireThat(request, '没有待批准的挑战')
  const { action, approvalId, expiresAt, audienceId, audienceSha256 } = request
  const trust = { ...ctx.config.trust, approvalKey: key(ctx.config, action) }
  const approved = verifyApproval(raw, trust, action, ctx.now())
  requireThat(isDeepStrictEqual(approved, request), '批准与挑战不匹配')
  const grants = action === 'audience' ? parseJson(read(join(ctx.paths.vault, audienceId), 1024 * 1024)) : state.audience
  requireThat(isDeepStrictEqual(expected(ctx, state, request, grants), approved), '状态或授权范围已变更')
  apply(ctx, state, approved, grants)
  const time = ctx.now()
  requireThat(time >= request.issuedAt && time < expiresAt, '批准已过期或时钟异常')
  const receipt = {
    approvalId, action, approvalSha256, audienceSha256, time, expiresAt, generation: state.generation + 1,
    sequence: approved.sequence ?? approved.previousSequence,
    manifestSha256: approved.manifestSha256 ?? approved.previousManifestSha256,
    ...state.repair && { ...httpsBinding(state.repair), instanceId: approved.instanceId,
      previousSequence: approved.previousSequence, previousManifestSha256: approved.previousManifestSha256 },
  }
  state.pending = null
  state.receipts.push(receipt)
  return { receipt, replay: false }
}
