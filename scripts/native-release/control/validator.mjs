import { join } from 'node:path'
import { isDeepStrictEqual } from 'node:util'
import { checkTrust, parsePin } from '../sign/protocol.mjs'
import { parseJson, requireThat, seconds } from '../sign/json.mjs'
import { challenge, invalidate, scope, submit } from './approval.mjs'
import { forbidden, stage, verifyPublished } from './artifacts.mjs'
import { commit, digest, exclusive, id, initialize, loadCurrent, paths, quarantine, read, reconcile } from './storage.mjs'

function authority({ environment, trust, resumeKey, audienceKey }) {
  requireThat(environment === 'isolated' && trust.approvalKey && trust.signingApprovalKey &&
    trust.receiptKey && resumeKey && audienceKey && trust.manifestKeys?.length === 2,
    '仅允许隔离演练，需固定所有审批与来源公钥')
  checkTrust(trust)
  const pins = [...trust.manifestKeys, trust.receiptKey, trust.signingApprovalKey, trust.approvalKey, resumeKey, audienceKey]
  const parsed = pins.map(parsePin)
  requireThat(new Set(parsed.map(p => p.id)).size === pins.length &&
    new Set(parsed.map(p => p.b64)).size === pins.length, '公钥重复')
  return digest({ environment, trustEpoch: trust.trustEpoch, pins })
}

function identity({ trust: { applicationId, apiOrigin, signerSha256 } }) {
  return digest({ applicationId, apiOrigin, signerSha256 })
}

function initial(config) {
  return {
    schema: 1, instanceId: id(), identity: identity(config), authority: authority(config),
    paused: true, authEpoch: id(), audience: [], audienceId: id(), current: null, generation: 1,
    highestSequence: 0n, highestVersionCode: 0, withdrawnThrough: 0,
    versions: [], receipts: [], disabled: [], pending: null,
  }
}

function checkpoint(state) {
  const { identity, versions, disabled, receipts, highestSequence, highestVersionCode, withdrawnThrough, current } = state
  return digest({ identity, versions, disabled, receipts, highestSequence, highestVersionCode, withdrawnThrough, current })
}

function summary(state, time) {
  const { instanceId, paused, current, generation, authEpoch, highestSequence, highestVersionCode, pending } = state
  const record = state.versions.find(r => r.fields.sequence === current?.sequence)
  const last = state.versions.at(-1)?.fields
  const staged = last && last.sequence !== current?.sequence && last.versionCode > state.withdrawnThrough &&
    !forbidden(state, last.apkSha256) ? { sequence: last.sequence, manifestSha256: last.manifestSha256 } : null
  const days = record ? Math.ceil((record.expiresAt - time) / 86400) : null
  return {
    instanceId, paused, current, staged, generation, authEpoch, highestSequence, highestVersionCode, pending: pending?.action ?? null,
    ledgerSha256: checkpoint(state), audienceCount: state.audience.length, audienceSha256: scope(state.audience),
    expiresAt: record?.expiresAt ?? null,
    renewal: days === null || days > 30 ? null : days <= 0 ? 'expired' : days <= 7 ? '7d' : '30d',
  }
}

function validateState(state, config) {
  const last = state.versions.at(-1)
  requireThat(state.schema === 1 && state.identity === identity(config) && typeof state.paused === 'boolean' &&
    state.highestSequence === (last?.fields.sequence ?? 0n) &&
    state.highestVersionCode === (last?.fields.versionCode ?? 0) &&
    Number.isSafeInteger(state.generation) && state.generation > 0 && (state.paused || state.audience.length),
  '通道状态与账本不一致')
  scope(state.audience)
  if (state.current === null) return
  const { sequence, apkSha256, manifestSha256 } = state.current
  const record = state.versions.find(v => v.fields.sequence === sequence)
  requireThat(record && record.fields.apkSha256 === apkSha256 && record.fields.manifestSha256 === manifestSha256 &&
    !forbidden(state, apkSha256), '指针与账本不一致')
  return record
}

function persist(ctx, state, receipt) {
  const release = validateState(state, ctx.config)
  state.updatedAt = Math.max(state.updatedAt ?? 0, ctx.now())
  commit(ctx.paths, state, point => {
    ctx.fault(point)
    if (receipt && point === 'before-commit') {
      const now = ctx.now()
      requireThat(now >= state.updatedAt && now < receipt.expiresAt, '提交前批准已失效')
      if (['activate', 'resume'].includes(receipt.action)) requireThat(now < release.expiresAt, '提交前清单已失效')
    }
  })
  reconcile(ctx.paths, state)
}

function stop(ctx, state) {
  invalidate(state, 'pause')
  state.paused = true
  state.generation++
  persist(ctx, state)
}

// Recipient identity and the independent approval are checked outside this local tool.
// This response is a point-in-time comparison, never an access token or download URL.
function checkDelivery(ctx, state, current, path) {
  requireThat(!state.paused && current, '当前不可交付')
  const request = parseJson(read(path))
  const { grantId } = request
  const { authEpoch } = state
  requireThat(state.audience.includes(grantId) && isDeepStrictEqual(request,
    { grantId, authEpoch, ledgerSha256: checkpoint(state), ...state.current }), '交付范围或原件不符')
  ctx.verifyAudience(ctx.paths.api, [grantId], authEpoch)
  const time = ctx.now()
  requireThat(time >= state.updatedAt && time < current.expiresAt, '清单已过期或时钟异常')
  const { versionName, versionCode, signerSha256 } = current.fields
  return { ...state.current, versionName, versionCode, signerSha256, checkedAt: time }
}

// The lock covers re-reading and checking the current bytes as well as the final rename.
// Malformed approvals fail without modifying state. Damage to a live installation closes it.
function run(ctx, [op, arg, extra]) {
  const { config, paths, now } = ctx
  if (op === 'init') {
    const state = initial(config)
    persist(ctx, state)
    return summary(state, now())
  }
  let state
  try {
    state = loadCurrent(paths)
  } catch (error) {
    quarantine(paths)
    throw error
  }
  const current = validateState(state, config)
  if (op === 'pause') {
    stop(ctx, state)
    return summary(state, now())
  }
  if (!state.paused) {
    try {
      requireThat(now() >= state.updatedAt && authority(config) === state.authority, '时钟回退或信任配置变更')
      requireThat(read(join(paths.api, 'migration.ready'), 32).equals(Buffer.from(state.authEpoch)), '迁移标记不匹配')
      if (current) verifyPublished(paths, current.fields)
    } catch (error) {
      stop(ctx, state)
      throw error
    }
  }
  reconcile(paths, state)
  if (op === 'inspect') return summary(state, now())
  if (op === 'check-delivery') return checkDelivery(ctx, state, current, arg)
  if (op === 'receipt') {
    const prior = state.receipts.find(entry => entry.approvalId === arg)
    requireThat(prior, '无此审批收据')
    return prior
  }

  requireThat(now() >= state.updatedAt, '时钟回退')
  if (op !== 'rotate') requireThat(authority(config) === state.authority, '信任配置变更，须暂停并核对账本')
  let result
  switch (op) {
    case 'restore':
    case 'rotate':
      requireThat(state.paused && arg === checkpoint(state), '先暂停并比对外部账本')
      invalidate(state, op)
      state.instanceId = id()
      if (op === 'restore') {
        state.authEpoch = id()
        state.audienceId = id()
        state.audience = []
      } else {
        state.authority = authority(config)
      }
      break
    case 'challenge':
      result = challenge(ctx, state, arg, extra)
      break
    case 'cancel':
      requireThat(state.pending, '没有待取消挑战')
      invalidate(state, 'cancel')
      break
    case 'stage':
      result = stage(ctx, state, arg)
      break
    case 'submit': {
      const { receipt, replay } = submit(ctx, state, arg)
      if (replay) return receipt
      result = receipt
      break
    }
    default: throw new Error('未知命令')
  }
  if (op !== 'challenge') state.generation++
  persist(ctx, state, op === 'submit' ? result : undefined)
  return result ?? summary(state, now())
}

export function execute(config, args, { verifyApk, verifyAudience, now = seconds, fault = () => {} }) {
  const [op] = args
  const arity = {
    init: 1, pause: 1, inspect: 1, receipt: 2, restore: 2, rotate: 2, cancel: 1,
    stage: 2, submit: 2, 'check-delivery': 2,
  }
  requireThat(op === 'challenge' ? [2, 3].includes(args.length) : args.length === arity[op], '管理命令或参数错误')
  const ctx = { config, paths: paths(config.root), verifyApk, verifyAudience, now, fault }
  if (op === 'init') {
    authority(config)
    initialize(ctx.paths)
  }
  return exclusive(ctx.paths, () => {
    try {
      return run(ctx, args)
    } catch (error) {
      // A failed submit may already have synced a publication directory. Re-read the sole
      // commit point, even if rename succeeded but the reply or final directory sync failed.
      if (op === 'submit') reconcile(ctx.paths, loadCurrent(ctx.paths))
      throw error
    }
  })
}
