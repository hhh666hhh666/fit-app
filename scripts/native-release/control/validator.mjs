import { existsSync } from 'node:fs'
import { join } from 'node:path'
import { isDeepStrictEqual } from 'node:util'
import { checkBinding, checkLiveHttps, httpsBinding } from '../repair/registration.mjs'
import { checkAppMode, checkTrust, parsePin } from '../sign/protocol.mjs'
import { parseJson, requireThat, seconds } from '../sign/json.mjs'
import { challenge, invalidate, scope, submit } from './approval.mjs'
import { forbidden, stage, verifyPublished } from './artifacts.mjs'
import { advanceRepair, fence, guardRepair, initialRepair, invalidateRotation, prepareRepair } from './repair.mjs'
import { commit, digest, exclusive, id, initialize, load, loadCurrent, paths, quarantine, read, reconcile,
  repairPaths } from './storage.mjs'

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
  return digest({ identity, versions, disabled, receipts, highestSequence, highestVersionCode, withdrawnThrough, current,
    ...state.repair && httpsBinding(state.repair) })
}

function summary(state, time, snapshotSha256) {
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
    ...state.repair && {
      repair: state.repair, snapshotSha256, disabledSha256: digest(state.disabled),
      identity: state.identity, authority: state.authority, withdrawnThrough: state.withdrawnThrough,
      versions: state.versions, receipts: state.receipts,
    },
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
  const committed = commit(ctx.paths, state, (point, hash) => {
    ctx.fault(point)
    if (ctx.session && point === 'before-commit') {
      if (!ctx.safeAfterExpiry) checkLiveHttps(ctx.session, ctx.now)
      fence(ctx, 'commit', hash, state)
      if (ctx.snapshotSha256 === null) requireThat(!existsSync(ctx.paths.state), '禁止覆盖已初始化通道')
      else loadCurrent(ctx.paths, ctx.snapshotSha256)
      ctx.recheck?.()
    }
    if (receipt && point === 'before-commit') {
      const now = ctx.now()
      requireThat(now >= state.updatedAt && now < receipt.expiresAt, '提交前批准已失效')
      if (['activate', 'resume'].includes(receipt.action)) requireThat(now < release.expiresAt, '提交前清单已失效')
    }
    if (point === 'before-commit' && !ctx.safeAfterExpiry) checkLiveHttps(ctx.session, ctx.now)
  })
  if (ctx.session) {
    ctx.snapshotSha256 = committed
    ctx.fault('after-sync')
    requireThat(isDeepStrictEqual(loadCurrent(ctx.paths, committed), state), '演练提交回读不一致')
    ctx.fault('after-readback')
  }
  reconcile(ctx.paths, state)
}

function stop(ctx, state) {
  invalidateRotation(state)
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
  const binding = state.repair && httpsBinding(state.repair)
  requireThat(state.audience.includes(grantId) && isDeepStrictEqual(request,
    { grantId, authEpoch, ledgerSha256: checkpoint(state), ...state.current, ...binding }), '交付范围或原件不符')
  ctx.verifyAudience(ctx.paths.api, [grantId], authEpoch)
  const time = ctx.now()
  checkLiveHttps(ctx.session, ctx.now)
  requireThat(time >= state.updatedAt && time < current.expiresAt, '清单已过期或时钟异常')
  const { versionName, versionCode, signerSha256 } = current.fields
  return { ...state.current, versionName, versionCode, signerSha256, checkedAt: time, ...binding }
}

// The lock covers re-reading and checking the current bytes as well as the final rename.
// Malformed approvals fail without modifying state. Damage to a live installation closes it.
function run(ctx, args) {
  const [op, arg, extra] = args
  const { paths, now, session } = ctx
  if (op === 'init') {
    const state = initial(ctx.config)
    if (session) state.repair = initialRepair(ctx)
    persist(ctx, state)
    return summary(state, now(), ctx.snapshotSha256)
  }
  let state
  try {
    state = loadCurrent(paths, ctx.snapshotSha256)
  } catch (error) {
    // A stale executor must not move a newer pointer. Repair ingress defaults
    // closed outside the controller, including on missing or conflicting evidence.
    if (!session) quarantine(paths)
    throw error
  }
  requireThat(Object.hasOwn(state, 'repair') === !!session, '通道模式与私有快照不符')
  checkBinding({}, state)
  if (session) {
    fence(ctx, 'before', ctx.snapshotSha256, state)
    guardRepair(ctx, state, args)
  }
  const { config } = ctx
  const current = validateState(state, config)
  if (op === 'pause') {
    stop(ctx, state)
    return summary(state, now(), ctx.snapshotSha256)
  }
  if (!state.paused) {
    try {
      requireThat(now() >= state.updatedAt && authority(config) === state.authority, '时钟回退或信任配置变更')
      requireThat(read(join(paths.api, 'migration.ready'), 32).equals(Buffer.from(state.authEpoch)), '迁移标记不匹配')
      if (current) verifyPublished(paths, current.fields)
    } catch (error) {
      if (!session) stop(ctx, state)
      throw error
    }
  }
  reconcile(paths, state)
  if (op === 'inspect') return summary(state, now(), ctx.snapshotSha256)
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
    case 'freeze':
    case 'adopt':
    case 'complete':
      advanceRepair(ctx, state, op)
      break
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
      if (receipt.action === 'audience') invalidateRotation(state)
      result = receipt
      break
    }
    default: throw new Error('未知命令')
  }
  if (op !== 'challenge') state.generation++
  persist(ctx, state, op === 'submit' ? result : undefined)
  return result ?? summary(state, now(), ctx.snapshotSha256)
}

function dispatch(config, args, { verifyApk, verifyAudience, now = seconds, fault = () => {} }, session) {
  const [op] = args
  const arity = {
    init: 1, pause: 1, inspect: 1, receipt: 2, restore: 2, rotate: 2, cancel: 1,
    stage: 2, submit: 2, 'check-delivery': 2,
    ...session && { freeze: 1, adopt: 1, complete: 1 },
  }
  requireThat(op === 'challenge' ? [2, 3].includes(args.length) : args.length === arity[op], '管理命令或参数错误')
  checkBinding({}, config, config.trust)
  checkAppMode(config.trust, !!session?.httpsSha256)
  const target = session ? repairPaths(config.root, session) : paths(config.root)
  const ctx = { config, paths: target, verifyApk, verifyAudience, now, fault, session }
  if (session) {
    ctx.authorities = prepareRepair(config, session, op, authority)
    ctx.snapshotSha256 = session.expectedSha256
  }
  if (op === 'init') {
    authority(config)
    checkLiveHttps(session, now)
    if (session) fence(ctx, 'before', null, null)
    initialize(ctx.paths)
  }
  return exclusive(ctx.paths, () => {
    try {
      const result = run(ctx, args)
      if (session) fence(ctx, 'after', ctx.snapshotSha256, loadCurrent(ctx.paths, ctx.snapshotSha256))
      return result
    } catch (error) {
      // A failed submit may already have synced a publication directory. Re-read the sole
      // commit point, even if rename succeeded but the reply or final directory sync failed.
      if (op === 'submit' && !session) reconcile(ctx.paths, loadCurrent(ctx.paths))
      throw error
    }
  })
}

export function execute(config, args, checks) {
  return dispatch(config, args, checks)
}

export function executeRepair(config, args, checks, session) {
  requireThat(session, '缺少演练外部登记')
  return dispatch(config, args, checks, session)
}

// Bind the exact, public handoff summary to the private snapshot before the
// writer leaves the freeze operation. A frozen channel has no live time fields.
export function frozenSummary(state, snapshotSha256) {
  requireThat(state.paused && !state.current && !state.pending && state.repair?.phase === 'frozen',
    '非冻结控制快照')
  return summary(state, state.updatedAt, snapshotSha256)
}

// Diagnostic read for the independent coordinator. Never grants admission.
export function repairSnapshot(config, reg = {}) {
  const target = repairPaths(config.root, reg)
  const hash = load(target.state).snapshotSha256
  const { repair } = loadCurrent(target, hash)
  requireThat(repair && (reg.httpsSha256 ? repair.schema === 2 : !Object.hasOwn(repair, 'schema')), '通道模式不符')
  checkBinding(reg, repair)
  return hash
}
