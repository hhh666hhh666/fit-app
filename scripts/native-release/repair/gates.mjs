// RFC 0007 §4.4 and §6. All network and identity checks belong to trusted, isolated adapters.
import { existsSync, readdirSync, unlinkSync } from 'node:fs'
import { dirname, join } from 'node:path'
import { isDeepStrictEqual as same } from 'node:util'
import { newPrivateDir, readFile, saveNew, syncDir } from '../sign/io.mjs'
import { parseJson, requireThat, seconds, sha256, stringify } from '../sign/json.mjs'
import { checkAppMode, checkTrust, parsePin, verifyManifest } from '../sign/protocol.mjs'
import { verifyHttps } from '../https/policy.mjs'
import { httpsBinding } from './registration.mjs'

const path = '/api/native-updates/stable'
const apk = sequence => path + '/' + sequence + '/apk'
const id = value => typeof value === 'string' && /^[a-f0-9]{32}$/.test(value)
const hash = value => typeof value === 'string' && /^[a-f0-9]{64}$/.test(value)
const digest = value => sha256(stringify(value))

function registrationKey(roundId, mode) {
  const { httpsSha256 } = httpsBinding(mode)
  // The legacy reader requires exactly 32 bytes, so cannot reuse a dedicated registry.
  return httpsSha256 ? roundId + ':' + httpsSha256 : roundId
}

export function initDeliveries(directory, roundId, mode = {}) {
  requireThat(id(roundId), '交付轮次无效')
  const key = registrationKey(roundId, mode)
  newPrivateDir(directory)
  saveNew(join(directory, 'round'), key)
  syncDir(dirname(directory))
}

function expectedInventory({ roundId, instanceId, authEpoch, readers, routesSha256, preflightBootId, trust }, mode) {
  checkTrust(trust)
  requireThat(trust.trustEpoch === 2 && trust.manifestKeys.length === 2 &&
    [roundId, instanceId, authEpoch, preflightBootId].every(id) && hash(routesSha256), '读服务登记或新信任无效')
  requireThat(Array.isArray(readers) && readers.length > 0 &&
    readers.every(r => id(r.id) && id(r.bootId)) &&
    new Set(readers.map(r => r.id)).size === readers.length &&
    new Set([preflightBootId, ...readers.map(r => r.bootId)]).size === readers.length + 1, '读实例重复或登记缺失')
  const { applicationId, apiOrigin, signerSha256, trustEpoch, manifestKeys } = trust
  const configSha256 = digest({ applicationId, apiOrigin, signerSha256, trustEpoch, manifestKeys, ...mode,
    authEpoch, migrationReady: authEpoch, readOnly: true, flyway: false, logsMigrate: false })
  return {
    roundId, ...mode, routesSha256, readers: readers.map(({ id, bootId }) => ({ id, bootId, configSha256 })),
    oldIsolated: true, drained: true, cacheDisabled: true, privateNetwork: true, noBypass: true,
    deviceBlocked: true, terminalAuthorized: true, rolesSeparated: true,
  }
}

async function responseBytes(response, url, status, limit, binary) {
  try {
    const h = response.headers
    const length = h.get('content-length')
    const type = h.get('content-type')
    requireThat(!response.redirected && (!response.url || response.url === url) && response.status === status &&
      h.get('cache-control') === 'private, no-store' && h.get('x-content-type-options') === 'nosniff' &&
      !h.has('age') && !h.has('content-encoding') && !h.has('content-range') &&
      (!h.has('transfer-encoding') || (length === null && h.get('transfer-encoding') === 'chunked')),
    '读服务状态、来源或缓存策略错误')
    requireThat(binary ? type === 'application/vnd.android.package-archive' && length === String(limit)
      : /^application\/json(?:\s*;\s*charset\s*=\s*(?:"utf-8"|utf-8))?$/i.test(type) &&
        (length === null || (/^[1-9]\d*$/.test(length) && Number(length) <= limit)), '响应类型或声明长度错误')
    const chunks = []
    let total = 0
    for await (const part of response.body) {
      total += part.length
      requireThat(total <= limit, '读服务响应超限')
      chunks.push(part)
    }
    requireThat(length === null || total === Number(length), '响应截断')
    return Buffer.concat(chunks)
  } finally {
    if (response?.body && !response.bodyUsed) await response.body.cancel()
  }
}

function checkState(state, registration, stage, manifest, raw) {
  const { roundId, instanceId, authEpoch } = registration
  const versionCode = stage === 'B' ? 3 : stage === 'C' ? 4 : 2
  const sequence = BigInt(versionCode + 18)
  requireThat(state.repair?.roundId === roundId && state.repair.phase === 'complete' && state.repair.trustEpoch === 2 &&
    same(httpsBinding(state.repair), httpsBinding(registration)) &&
    state.repair.planSha256 === registration.planSha256 && state.repair.invalidated === false &&
    state.instanceId === instanceId && state.authEpoch === authEpoch && state.paused === (stage === 'paused') &&
    state.pending === null && state.staged === null && state.withdrawnThrough === 2 && state.highestSequence === sequence &&
    state.highestVersionCode === versionCode && Number.isSafeInteger(state.generation) && state.generation > 0 &&
    [state.snapshotSha256, state.ledgerSha256, state.disabledSha256, state.audienceSha256].every(hash) &&
    Number.isSafeInteger(state.audienceCount) && state.audienceCount > 0 &&
    hash(state.versions[0].fields.apkSha256), '交接、资格、暂停或发布上限不符')
  if (manifest) {
    requireThat(manifest.versionCode === versionCode && manifest.versionName === '0.1.' + versionCode &&
      manifest.sequence === sequence && manifest.keyId === parsePin(registration.trust.manifestKeys[0]).id &&
      same(state.current, { sequence, manifestSha256: sha256(raw), apkSha256: manifest.apkSha256 }),
    '清单与本轮现行版本不符')
  } else requireThat(state.current === null, '仍有旧指针')
}

// A missing claim or terminal record is not permission to try the same approval again.
function deliveries(directory) {
  const files = readdirSync(directory)
  const claims = files.filter(id)
  const other = files.filter(name => !['round', 'pending', 'closed'].includes(name))
  requireThat(other.length === 2 * claims.length, '交付登记文件不完整')
  return claims.map(name => {
    const scopeSha256 = readFile(join(directory, name), 64).toString()
    const result = readFile(join(directory, name + '.result'), 16).toString()
    requireThat(hash(scopeSha256) && ['cancelled', 'delivered'].includes(result), '交付结果记录损坏')
    return { scopeSha256, result }
  })
}

// A durable, exclusive registration precedes any handoff. Unknown results leave the lock intact.
async function inWindow(directory, action, run) {
  const lock = join(directory, 'pending')
  saveNew(lock, action)
  let uncertain = false
  try {
    const result = await run(() => { uncertain = true })
    uncertain = false
    return result
  } finally {
    if (!uncertain) {
      unlinkSync(lock)
      syncDir(directory)
    }
  }
}

export function createGates(input, adapters) {
  const registration = structuredClone(input)
  const { roundId, trust, planSha256, directory, preflightBootId } = registration
  const closed = join(directory, 'closed')
  const { now: clock = seconds, inspect, inventory, get, verifyApk } = adapters
  const mode = httpsBinding(registration)
  checkAppMode(trust, !!mode.httpsSha256)
  const expected = expectedInventory(registration, mode)
  requireThat(!!mode.httpsSha256 === Object.hasOwn(registration, 'httpsPolicy'), '交付连接策略缺失或多余')
  let previous = mode.httpsSha256 ? clock() : 1
  const policy = mode.httpsSha256 && verifyHttps(registration.httpsPolicy, {
    ...mode, roundId, apiOrigin: trust.apiOrigin, manifestKeys: trust.manifestKeys,
  })
  if (policy) requireThat(Number.isSafeInteger(previous) && previous >= policy.notBefore && previous < policy.notAfter,
    '交付连接策略不在授权期限内')
  const registry = registrationKey(roundId, mode)
  const routes = [...expected.readers.map(r => r.id), 'balance']
  requireThat(hash(planSha256), '缺少受审计划摘要')
  let evidence
  let busy = false

  function now() {
    const time = clock()
    requireThat(Number.isSafeInteger(time) && time >= previous, '核验时钟无效或回退')
    if (policy) requireThat(time >= policy.notBefore && time < policy.notAfter, '交付连接策略不在有效期')
    previous = time
    return time
  }

  function registered() {
    requireThat(readFile(join(directory, 'round'), registry.length).toString() === registry, '交付登记不符')
    requireThat(!existsSync(join(directory, 'pending')), '交付未决，先核实结果')
    deliveries(directory)
  }

  async function exclusive(action) {
    requireThat(!busy, '门禁正在核验')
    busy = true
    try {
      registered()
      return await action()
    } catch (error) {
      evidence = undefined
      throw error
    } finally { busy = false }
  }

  async function isolated() {
    requireThat(same(await inventory(), expected), '读实例、隔离、路由、配置或授权不符')
  }

  async function recheck({ state, manifest, checkedAt }) {
    await isolated()
    requireThat(same(await inspect(), state), '回读期间控制状态改变')
    const time = now()
    requireThat(time >= checkedAt && (!manifest || time < manifest.expiresAt),
      '清单已过期或时钟回退')
  }

  async function read(route, actor, target, status, manifest) {
    await isolated()
    const origin = trust.apiOrigin
    if (policy) now()
    const observed = await get({ route, actor, origin, ...mode, path: target, method: 'GET', redirect: 'error',
      headers: { 'Accept-Encoding': 'identity', 'Cache-Control': 'no-cache, no-store' } })
    if (actor === 'device' || actor === 'direct' || (route === 'preflight' && target !== path)) {
      // Only a positively observed network denial may return null. Timeout and unknown must throw.
      if (observed?.response?.body) await observed.response.body.cancel()
      requireThat(observed === null, '设备或预检文件入口未隔断')
      return
    }
    const { response, bootId } = observed
    if (route === 'preflight' ? bootId !== preflightBootId :
      !expected.readers.some(r => r.bootId === bootId && (route === 'balance' || route === r.id))) {
      if (response?.body) await response.body.cancel()
      throw new Error('定向回读命中错误进程')
    }
    const bytes = await responseBytes(response, origin + target, status, manifest?.apkBytes ?? 49152, !!manifest)
    if (manifest) {
      requireThat(sha256(bytes) === manifest.apkSha256 && await verifyApk(bytes, structuredClone(manifest)) === true,
        '文件摘要或验包结果不符')
      return
    }
    const body = parseJson(bytes)
    requireThat(body?.code === (status === 200 ? 0 : status) &&
      Object.keys(body).every(k => ['code', 'message', 'timestamp', 'data'].includes(k)) &&
      (!Object.hasOwn(body, 'message') || typeof body.message === 'string') &&
      (!Object.hasOwn(body, 'timestamp') || Number.isSafeInteger(body.timestamp)) &&
      (status === 200 || body.data == null), '清单或拒绝响应不符')
    return body.data ?? null
  }

  async function blocked(sequence) {
    for (const route of routes) {
      await read(route, 'device', path)
      await read(route, 'device', apk(sequence))
      if (route !== 'balance') {
        await read(route, 'direct', path)
        await read(route, 'direct', apk(sequence))
      }
    }
  }

  async function probe(stage, raw) {
    evidence = undefined
    const active = stage === 'B' || stage === 'C'
    requireThat(active || ((stage === 'paused' || stage === 'empty') && raw === undefined), '读服务阶段无效')
    const checkedAt = now()
    if (active) raw = Buffer.from(raw)
    const manifest = active ? verifyManifest(raw, trust, checkedAt) : null
    const envelope = active ? parseJson(raw) : null
    const state = structuredClone(await inspect())
    checkState(state, registration, stage, manifest, raw)
    const sequence = manifest?.sequence ?? 20n
    await blocked(sequence)
    for (const route of routes) {
      if (stage === 'paused') {
        await read(route, 'invited', path, 503)
        await read(route, 'invited', apk(20), 503)
        continue
      }
      for (const target of [path, apk(sequence)]) await read(route, 'uninvited', target, 403)
      for (let old = 20n; old < sequence; old++) await read(route, 'invited', apk(old), 404)
      const actual = await read(route, 'invited', path, 200)
      requireThat(same(actual, envelope), '回读信封与批准原件不符')
      if (manifest) {
        verifyManifest(stringify(actual), trust, now())
        await read(route, 'invited', apk(sequence), 200, manifest)
      } else await read(route, 'invited', apk(20), 404)
    }
    const proof = { state, stage, manifest, checkedAt }
    if (stage === 'B') {
      await read('preflight', 'uninvited', path, 403)
      await read('preflight', 'invited', apk(21))
      const replica = await read('preflight', 'invited', path, 200)
      requireThat(same(replica, envelope), '独立预检清单与 B 原件不符')
      verifyManifest(stringify(replica), trust, now())
    }
    if (active) await preflight(proof)
    await recheck(proof)
    registered()
    if (active) evidence = proof
    return { stage, ...mode, readers: routes.length - 1, snapshotSha256: state.snapshotSha256 }
  }

  async function preflight({ stage, state }) {
    requireThat(same(await adapters.preflight(stage), {
      roundId, ...mode, stage, ...state.current, apiOrigin: trust.apiOrigin, syntheticOnly: true,
      independent: true, readOnly: true, noDelivery: true, loginHttps: true, updateHttps: true,
      ...stage === 'B' ? { bootId: preflightBootId, installedA: state.versions[0].fields.apkSha256,
        baselineVerified: true, rejectedFloor: true } : { sameVersion: true },
    }), '签后原件的独立预检证据不符')
  }

  function deliveryScope() {
    requireThat(evidence?.stage === 'B', '须重新全量回读 B')
    const { state, manifest } = evidence
    const { instanceId, authEpoch, generation, audienceSha256, ledgerSha256, snapshotSha256 } = state
    const { versionCode, versionName, signerSha256, applicationId, apiOrigin } = manifest
    if (policy) now()
    return { roundId, ...mode, instanceId, authEpoch, generation, audienceSha256, ledgerSha256, snapshotSha256,
      inventorySha256: digest(expected), preflightBootId, planSha256, versionCode, versionName, signerSha256, applicationId,
      apiOrigin, channel: 'stable', ...state.current }
  }

  async function deliver(approvalId, grantId) {
    const scope = deliveryScope()
    requireThat(!existsSync(closed), 'B 交付窗口已关闭')
    requireThat(id(approvalId) && id(grantId), '交付编号无效')
    const { state } = evidence
    const request = { grantId, ...mode, authEpoch: state.authEpoch, ledgerSha256: state.ledgerSha256, ...state.current }
    const { versionName, versionCode, signerSha256 } = scope
    const original = { ...state.current, ...mode, versionName, versionCode, signerSha256 }
    let approved

    async function authorize() {
      const record = structuredClone(await adapters.approval(approvalId))
      const { issuedAt, expiresAt, emergencyId } = record ?? {}
      const time = now()
      requireThat(id(emergencyId) && emergencyId !== approvalId && Number.isSafeInteger(issuedAt) &&
        Number.isSafeInteger(expiresAt) && issuedAt > 0 && issuedAt <= time && time < expiresAt &&
        (!policy || (issuedAt >= policy.notBefore && expiresAt <= policy.notAfter)) &&
        expiresAt - issuedAt <= 600 && same(record, { ...scope, approvalId, emergencyId, grantId, issuedAt, expiresAt }) &&
        (!approved || same(record, approved)), '应急范围或收件批准无效')
      approved = record
    }

    async function baseline(afterCancel = false) {
      const b = await adapters.conditions(grantId, afterCancel)
      requireThat(b?.identityVerified === true && b.invited === true && b.offline === true && b.loggedIn === true &&
        b.draftMatched === true && b.draftUnsubmitted === true && b.trainingMatched === true &&
        Number.isSafeInteger(b.draftBytes) && b.draftBytes > 0 && Number.isSafeInteger(b.trainingCount) && b.trainingCount > 0 &&
        b.syncReconciled === true && b.unsaved === false && b.pending === 0 && b.activeWrites === false &&
        b.installSession === false && b.installedSha256 === state.versions[0].fields.apkSha256 &&
        (afterCancel || b.consent === true), '身份、原版或业务基准未核实')
    }

    async function verify() {
      await recheck(evidence)
      await preflight(evidence)
      await authorize()
      await baseline()
      const start = now()
      const result = await adapters.checkDelivery(structuredClone(request))
      const { checkedAt } = result
      requireThat(Number.isSafeInteger(checkedAt) && checkedAt >= start && checkedAt <= now() &&
        same(result, { ...original, checkedAt }), '在线交付复核不符')
      await recheck(evidence)
      await baseline()
      await authorize()
    }

    await verify()
    await blocked(21)
    const receipt = await inWindow(directory, approvalId, async mark => {
      const claim = join(directory, approvalId)
      requireThat(!existsSync(closed), 'B 交付窗口已关闭')
      requireThat(!existsSync(claim), '交付批准已占用')
      mark()
      saveNew(claim, digest(scope))
      await verify()
      if (policy) now()
      const result = await adapters.handoff(approvalId, structuredClone(original))
      requireThat(result === 'delivered' || result === 'cancelled', '交付结果待核实')
      if (result === 'cancelled') await baseline(true)
      saveNew(claim + '.result', result)
      return { approvalId, result }
    })
    await blocked(21)
    return receipt
  }

  async function cleared() {
    requireThat(same(await adapters.clearance(), {
      ...mode, deliveriesClosed: true, copiesIsolated: true, normalMigrated: true, anomalyMigrated: true,
    }), '交付、临时副本或迁移未核清')
  }

  function delivered(scopeSha256) {
    return deliveries(directory).some(entry => entry.scopeSha256 === scopeSha256 && entry.result === 'delivered')
  }

  async function migrationClearance() {
    const scope = deliveryScope()
    const scopeSha256 = digest(scope)
    return inWindow(directory, 'migrated', async mark => {
      requireThat(delivered(scopeSha256), '本次 B 没有已完成的交付')
      await blocked(21)
      await cleared()
      await recheck(evidence)
      const marker = { roundId, ...mode, planSha256, scopeSha256, ...evidence.state.current }
      if (existsSync(closed)) requireThat(same(parseJson(readFile(closed)), marker), '交付窗口封存记录不符')
      else {
        mark()
        saveNew(closed, stringify(marker))
      }
      return { stage: 'migrated', ...mode, readers: routes.length - 1, snapshotSha256: scope.snapshotSha256 }
    })
  }

  async function openC() {
    requireThat(evidence?.stage === 'C', '须重新全量回读 C')
    requireThat(existsSync(closed), 'B 交付窗口尚未关闭')
    const marker = parseJson(readFile(closed))
    const { scopeSha256 } = marker
    const { manifestSha256, apkSha256 } = evidence.state.versions[1].fields
    requireThat(same(marker, { roundId, ...mode, planSha256, scopeSha256, sequence: 21n, manifestSha256, apkSha256 }) &&
      hash(scopeSha256) && delivered(scopeSha256), 'B 交付历史不符')
    await blocked(22)
    await cleared()
    await preflight(evidence)
    await recheck(evidence)
    registered()
    const { snapshotSha256, generation } = evidence.state
    evidence = undefined
    return { roundId, ...mode, snapshotSha256, generation, inventorySha256: digest(expected) }
  }

  return { probe: (...args) => exclusive(() => probe(...args)), deliveryScope,
    deliver: (...args) => exclusive(() => deliver(...args)),
    migrationClearance: () => exclusive(migrationClearance), openC: () => exclusive(openC) }
}
