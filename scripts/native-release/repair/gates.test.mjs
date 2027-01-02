import assert from 'node:assert/strict'
import { generateKeyPairSync } from 'node:crypto'
import { existsSync, mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import test from 'node:test'
import { digest, id } from '../control/storage.mjs'
import { parseJson, sha256, stringify } from '../sign/json.mjs'
import { httpsApp, signManifest } from '../sign/protocol.mjs'
import { createGates, initDeliveries } from './gates.mjs'
import { simulatedGates } from './simulated-gates.mjs'

const path = '/api/native-updates/stable'
const headers = { 'Cache-Control': 'private, no-store', 'X-Content-Type-Options': 'nosniff' }
function key(name) {
  const { publicKey, privateKey } = generateKeyPairSync('ec', { namedCurve: 'prime256v1' })
  return { privateKey, pin: name + ':' + publicKey.export({ type: 'spki', format: 'der' }).toString('base64') }
}
const primary = key('new')
const standardTrust = {
  applicationId: 'com.fitapp.nativeapp.updateTest', apiOrigin: 'https://updates.test.invalid',
  signerSha256: sha256('cert'), trustEpoch: 2, manifestKeys: [primary.pin, key('reserve').pin],
}
const json = (status, data) => new Response(stringify({ code: status === 200 ? 0 : status, data }),
  { status, headers: { ...headers, 'Content-Type': 'application/json' } })
const apk = bytes => new Response(bytes, { headers: { ...headers,
  'Content-Type': 'application/vnd.android.package-archive', 'Content-Length': String(bytes.length) } })

function fixture(t, tls) {
  const mode = tls ? { httpsSha256: sha256(tls.raw) } : {}
  const trust = tls ? { ...standardTrust, applicationId: httpsApp, apiOrigin: tls.apiOrigin } : standardTrust
  const start = tls?.now ?? 1000
  const base = mkdtempSync(join(tmpdir(), 'repair-gates-'))
  t.after(() => rmSync(base, { recursive: true, force: true }))
  const directory = join(base, 'book')
  const readers = [1, 2].map(() => ({ id: id(), bootId: id() }))
  const roundId = tls?.roundId ?? id()
  const authEpoch = id()
  const planSha256 = sha256('plan')
  const routesSha256 = digest(readers)
  const instanceId = id()
  const preflightBootId = id()
  const registration = { directory, readers, roundId, authEpoch, instanceId, planSha256, routesSha256, trust, preflightBootId }
  if (tls) Object.assign(registration, mode, { httpsPolicy: tls.raw })
  initDeliveries(directory, roundId, mode)
  const configSha256 = digest({ ...trust, ...mode, authEpoch, migrationReady: authEpoch, readOnly: true, flyway: false, logsMigrate: false })
  const inventory = {
    roundId, ...mode, routesSha256, readers: readers.map(r => ({ ...r, configSha256 })),
    oldIsolated: true, drained: true, cacheDisabled: true, privateNetwork: true, noBypass: true,
    deviceBlocked: true, terminalAuthorized: true, rolesSeparated: true,
  }
  const state = {
    repair: { roundId, ...mode, trustEpoch: 2, phase: 'complete', invalidated: false, planSha256 },
    authEpoch, instanceId, generation: 4, pending: null, staged: null, withdrawnThrough: 2,
    ledgerSha256: sha256('ledger'), disabledSha256: sha256('disabled'),
    audienceCount: 1, audienceSha256: sha256('invite'), versions: [{ fields: { apkSha256: sha256('A') } }],
  }
  const conditions = {
    identityVerified: true, invited: true, offline: true, loggedIn: true, draftMatched: true,
    draftBytes: 20, draftUnsubmitted: true, trainingCount: 2, trainingMatched: true, syncReconciled: true,
    unsaved: false, pending: 0, activeWrites: false, installSession: false, installedSha256: sha256('A'), consent: true,
  }
  const clearance = { ...mode, deliveriesClosed: true, copiesIsolated: true, normalMigrated: true, anomalyMigrated: true }
  const f = { now: start, base, registration, state, inventory, conditions, clearance, grantId: id(),
    requests: [], checks: 0, handoffs: 0, apkCalls: 0 }
  f.set = stage => {
    const code = stage === 'B' ? 3 : stage === 'C' ? 4 : 2
    const sequence = BigInt(18 + code)
    const bytes = Buffer.from('file-' + stage)
    f.bytes = bytes
    const { manifestKeys, ...target } = trust
    f.manifest = { schema: 1, keyId: 'new', ...target, channel: 'stable', versionName: '0.1.' + code,
      versionCode: code, sequence, apkSha256: sha256(bytes), apkBytes: bytes.length, sourceCommit: 'f'.repeat(40),
      minSdk: 26, notes: 'isolated', issuedAt: start - 100, expiresAt: start + 4000 }
    f.raw = code > 2 ? signManifest(f.manifest, primary.privateKey, f.now) : undefined
    Object.assign(state, { generation: state.generation + 1, paused: stage === 'paused', highestSequence: sequence,
      highestVersionCode: code, snapshotSha256: sha256(stage),
      current: f.raw ? { sequence, apkSha256: sha256(bytes), manifestSha256: sha256(f.raw) } : null })
    if (f.raw) state.versions[code - 2] = { fields: { ...state.current } }
  }
  function get(req) {
    f.requests.push(req)
    assert.equal(req.origin, trust.apiOrigin)
    assert.equal(req.method, 'GET')
    assert.equal(req.redirect, 'error')
    if (['device', 'direct'].includes(req.actor)) return null
    if (req.route === 'preflight' && req.path.endsWith('/apk')) return null
    const bootId = req.route === 'preflight' ? preflightBootId : (readers.find(r => req.route === r.id) ?? readers[0]).bootId
    const response = state.paused ? json(503) : req.actor === 'uninvited' ? json(403)
      : req.path === path ? json(200, f.raw && parseJson(f.raw))
        : req.path === path + '/' + state.current?.sequence + '/apk' ? apk(f.bytes) : json(404)
    return { response, bootId }
  }
  const adapters = {
    now: () => f.now, inspect: () => state, inventory: () => inventory,
    preflight: stage => ({
      roundId, ...mode, stage, ...state.current, apiOrigin: trust.apiOrigin, syntheticOnly: true,
      independent: true, readOnly: true, noDelivery: true, loginHttps: true, updateHttps: true,
      ...stage === 'B' ? { bootId: preflightBootId, installedA: sha256('A'), baselineVerified: true,
        rejectedFloor: true } : { sameVersion: true },
    }),
    get(req) {
      const observation = get(req)
      return f.mutate ? f.mutate(req, observation) : observation
    },
    verifyApk(bytes, manifest) {
      f.apkCalls++
      assert.deepEqual(manifest, f.manifest)
      return bytes.equals(f.bytes) && !f.wrongSigner
    },
    conditions: () => conditions, approval: () => f.record, clearance: () => clearance,
    checkDelivery(request) {
      f.checks++
      assert.deepEqual(request, { ...mode, grantId: f.grantId, authEpoch, ledgerSha256: state.ledgerSha256, ...state.current })
      f.duringCheck?.()
      const { versionCode, versionName, signerSha256 } = f.manifest
      return { ...state.current, ...mode, versionCode, versionName, signerSha256, checkedAt: f.now }
    },
    handoff(approvalId, original) {
      f.handoffs++
      assert.equal(approvalId, f.record.approvalId)
      assert.equal(original.apkSha256, state.current.apkSha256)
      assert.equal(readFileSync(join(directory, 'pending'), 'utf8'), approvalId)
      assert.equal(readFileSync(join(directory, approvalId), 'utf8'), digest(f.gate.deliveryScope()))
      return f.result ?? 'delivered'
    },
  }
  f.adapters = adapters
  f.restart = () => createGates(registration, adapters)
  f.gate = f.restart()
  f.approve = () => {
    f.record = { ...f.gate.deliveryScope(), grantId: f.grantId, approvalId: id(), emergencyId: id(),
      issuedAt: f.now, expiresAt: f.now + 600 }
  }
  f.deliver = () => f.gate.deliver(f.record.approvalId, f.grantId)
  f.probe = stage => f.gate.probe(stage, f.raw)
  f.set('B')
  return f
}

test('暂停、空通道、B、C 依次经每个实例和负载入口回读，设备及直连均阻断', async t => {
  const f = fixture(t)
  const routes = [...f.registration.readers.map(r => r.id), 'balance']
  for (const stage of ['paused', 'empty', 'B', 'C']) {
    f.set(stage)
    f.requests = []
    assert.equal((await f.probe(stage)).readers, 2)
    for (const route of routes) {
      const seen = actor => f.requests.filter(r => r.route === route && r.actor === actor).map(r => r.path)
      const pair = [path, path + '/' + f.state.highestSequence + '/apk']
      assert.deepEqual(seen('device'), pair)
      if (route !== 'balance') assert.deepEqual(seen('direct'), pair)
      if (stage !== 'paused') assert.deepEqual(seen('uninvited'), pair)
      assert.deepEqual(seen('invited').slice(-2), pair)
      if (stage === 'C') assert.deepEqual(seen('invited').slice(0, 2), [path + '/20/apk', path + '/21/apk'])
    }
    if (stage === 'B') {
      f.approve()
      assert.deepEqual(await f.deliver(), { approvalId: f.record.approvalId, result: 'delivered' })
      assert.equal(f.checks, 2)
      assert.equal(f.handoffs, 1)
      assert.deepEqual(await f.gate.migrationClearance(), {
        stage: 'migrated', readers: 2, snapshotSha256: f.state.snapshotSha256,
      })
    } else assert.throws(() => f.gate.deliveryScope(), /回读 B/)
  }
  assert.equal(f.apkCalls, 6)
  assert.equal((await f.gate.openC()).snapshotSha256, f.state.snapshotSha256)
  await assert.rejects(f.gate.openC(), /回读 C/)
})

test('拒绝常规源、重名实例、未完成交接、仅有空响应或旧版指针', async t => {
  const f = fixture(t)
  const reg = f.registration
  for (const apiOrigin of ['http://127.0.0.1:8080', 'https://example.com', 'https://updates.test.invalid/foo']) {
    assert.throws(() => createGates({ ...reg, trust: { ...reg.trust, apiOrigin } }, f.adapters))
  }
  assert.throws(() => createGates({ ...reg, readers: [reg.readers[0], reg.readers[0]] }, f.adapters), /重复/)
  f.state.repair.phase = 'adopted'
  await assert.rejects(f.probe('B'), /交接/)
  f.state.repair.phase = 'complete'
  f.set('empty')
  await f.probe('empty')
  f.set('B')
  await assert.rejects(f.gate.deliver(id(), id()), /回读 B/)
  f.state.current.sequence = 20n
  await assert.rejects(f.probe('B'), /现行版本/)
})

test('漏切、旧配置、重启、路由漂移、缓存、岗位失效使全量回读作废', async t => {
  const f = fixture(t)
  const old = structuredClone(f.inventory)
  for (const change of [
    i => i.readers.pop(), i => { i.readers[1].configSha256 = sha256('epoch1') },
    i => { i.readers[0].bootId = id() }, i => { i.routesSha256 = sha256('changed') },
    ...Object.keys(old).filter(k => old[k] === true).map(k => i => { i[k] = false }),
  ]) {
    await f.probe('B')
    f.approve()
    change(f.inventory)
    await assert.rejects(f.deliver(), /读实例/)
    Object.assign(f.inventory, structuredClone(old))
    await assert.rejects(f.deliver(), /回读 B/)
  }
  await f.probe('B')
  f.approve()
  await assert.rejects(f.restart().deliver(f.record.approvalId, f.grantId), /回读 B/)
  assert.equal(f.handoffs, 0)
})

test('拒绝错误定向、空或错清单、错包、截断、503、拒绝及缓存策略失效', async t => {
  const f = fixture(t)
  const second = f.registration.readers[1].id
  const change = (actor, target, update, route = second) => (req, original) =>
    req.route === route && req.actor === actor && req.path === target ? update(original) : original
  const file = path + '/21/apk'
  for (const mutation of [
    change('invited', path, o => ({ ...o, bootId: f.registration.readers[0].bootId })),
    change('invited', path, o => ({ ...o, response: json(200) })),
    change('invited', path, o => ({ ...o, response: json(200, { ...parseJson(f.raw), signature: 'invalid' }) })),
    change('invited', path, o => ({ ...o, response: json(503) }), 'balance'),
    change('invited', file, o => ({ ...o, response: apk(Buffer.from('file-X')) })),
    change('invited', file, o => ({ ...o, response: apk(Buffer.from('short')) })),
    change('invited', file, o => ({ ...o, response: new Response('short', { headers: o.response.headers }) })),
    change('invited', file, o => { o.response.headers.set('Age', '0'); return o }),
    change('invited', path, o => { o.response.headers.delete('Cache-Control'); return o }),
    change('invited', path + '/20/apk', o => ({ ...o, response: apk(f.bytes) })),
    change('uninvited', file, o => ({ ...o, response: apk(f.bytes) })),
    change('uninvited', path, o => ({ ...o, response: json(200, parseJson(f.raw)) })),
    change('device', file, () => ({ response: apk(f.bytes) })),
    change('direct', path, () => ({ response: json(403) })),
  ]) {
    f.mutate = mutation
    await assert.rejects(f.probe('B'))
    assert.throws(() => f.gate.deliveryScope(), /回读 B/)
  }
  f.mutate = null
  f.wrongSigner = true
  await assert.rejects(f.probe('B'), /验包/)
  f.wrongSigner = false
  f.mutate = change('invited', file, o => { f.state.generation++; return o })
  await assert.rejects(f.probe('B'), /控制状态/)
})

test('审批逐字段绑定，撤销、过期或超时限均不交付', async t => {
  const f = fixture(t)
  await f.probe('B')
  for (const field of Object.keys(f.gate.deliveryScope()).concat('grantId')) {
    f.approve()
    f.record[field] = 'different'
    await assert.rejects(f.deliver(), /应急范围/)
    await f.probe('B')
  }
  f.approve()
  const { approvalId, expiresAt } = f.record
  f.record.expiresAt++
  await assert.rejects(f.deliver(), /应急范围/)
  await f.probe('B')
  f.now = expiresAt
  f.record.expiresAt = expiresAt
  await assert.rejects(f.deliver(), /应急范围/)
  await f.probe('B')
  f.record = null
  await assert.rejects(f.gate.deliver(approvalId, f.grantId), /应急范围/)
  assert.equal(f.handoffs, 0)
})

test('实装、身份、同意、非空草稿和训练、待传、在途写入与安装会话均逐项阻断', async t => {
  const f = fixture(t)
  for (const [name, value] of Object.entries(f.conditions)) {
    await f.probe('B')
    f.approve()
    f.conditions[name] = typeof value === 'boolean' ? !value : value === 0 ? 1 : 0
    await assert.rejects(f.deliver(), /业务基准/)
    f.conditions[name] = value
  }
  assert.equal(f.handoffs, 0)
})

test('核对时撤权或暂停会阻止已获批准的 B', async t => {
  const f = fixture(t)
  await f.probe('B')
  f.approve()
  f.duringCheck = () => { f.record = null }
  await assert.rejects(f.deliver(), /应急范围/)
  await f.probe('B')
  f.approve()
  f.duringCheck = () => { f.state.paused = true }
  await assert.rejects(f.deliver(), /控制状态/)
  assert.equal(f.handoffs, 0)
})

test('占用后撤权和交出结果不明均保留未决登记，重启及另批均不得继续', async t => {
  for (const reason of ['revoked', 'unknown']) {
    const f = fixture(t)
    await f.probe('B')
    f.approve()
    if (reason === 'revoked') f.duringCheck = () => { if (f.checks === 2) f.record = null }
    else f.result = 'unknown'
    const { approvalId } = f.record
    await assert.rejects(f.deliver(), /应急范围|待核实/)
    assert.equal(f.handoffs, reason === 'revoked' ? 0 : 1)
    assert.ok(existsSync(join(f.registration.directory, approvalId)))
    await assert.rejects(f.restart().probe('B', f.raw), /未决/)
    f.set('C')
    await assert.rejects(f.probe('C'), /未决/)
  }
})

test('取消后重新核实 A，重启不能重放，另批才可重新交付', async t => {
  const f = fixture(t)
  let cancelled = false
  f.adapters.conditions = (grant, afterCancel) => {
    assert.equal(grant, f.grantId)
    if (afterCancel) cancelled = true
    return f.conditions
  }
  await f.probe('B')
  f.approve()
  f.result = 'cancelled'
  assert.equal((await f.deliver()).result, 'cancelled')
  assert.ok(cancelled)
  f.gate = f.restart()
  await f.probe('B')
  await assert.rejects(f.deliver(), /已占用/)
  await f.probe('B')
  f.approve()
  f.result = 'delivered'
  await f.deliver()
  assert.equal(f.handoffs, 2)
  await assert.rejects(f.deliver(), /已占用/)
})

test('同一交付窗口的并发请求只允许一次交出', async t => {
  const f = fixture(t)
  await f.probe('B')
  f.approve()
  const other = f.restart()
  await other.probe('B', f.raw)
  const attempts = await Promise.allSettled([f.deliver(), other.deliver(f.record.approvalId, f.grantId)])
  assert.equal(attempts.filter(a => a.status === 'fulfilled').length, 1)
  assert.equal(f.handoffs, 1)
})

test('C 开放前复查 B 序号拒绝、迁移结果、临时副本、实例与交付终态', async t => {
  const f = fixture(t)
  await f.probe('B')
  f.approve()
  await f.deliver()
  await f.gate.migrationClearance()
  f.set('C')
  f.mutate = (req, o) => req.path.endsWith('/21/apk') ? { ...o, response: apk(f.bytes) } : o
  await assert.rejects(f.probe('C'))
  f.mutate = null
  for (const key of Object.keys(f.clearance)) {
    await f.probe('C')
    f.clearance[key] = false
    await assert.rejects(f.gate.openC(), /未核清/)
    f.clearance[key] = true
  }
  await f.probe('C')
  f.inventory.readers[0].bootId = id()
  await assert.rejects(f.gate.openC(), /读实例/)
})

test('本地模拟真实读发布目录，替换或缺少文件时不能通过', async t => {
  const f = fixture(t)
  const root = join(f.base, 'control')
  const api = join(root, 'public')
  const dir = join(api, 'releases', '21')
  mkdirSync(dir, { recursive: true })
  const { authEpoch, current } = f.state
  const view = { authEpoch, current, audience: [f.grantId], paused: false }
  writeFileSync(join(api, 'state.json'), stringify({ ...view, checksum: digest(view) }))
  writeFileSync(join(api, 'migration.ready'), authEpoch)
  writeFileSync(join(dir, 'manifest.json'), f.raw)
  const gate = await simulatedGates({ ...f.registration, ...f.adapters, root, grantId: f.grantId,
    checkDelivery: file => f.adapters.checkDelivery(parseJson(readFileSync(file))) })
  await assert.rejects(gate.probe('B', f.raw))
  writeFileSync(join(dir, 'app.apk'), Buffer.from('file-X'))
  await assert.rejects(gate.probe('B', f.raw), /摘要/)
  writeFileSync(join(dir, 'app.apk'), f.bytes)
  await gate.probe('B', f.raw)
  const approvalId = gate.approve()
  assert.equal((await gate.deliver(approvalId, f.grantId)).result, 'delivered')
  assert.equal(f.checks, 2)
  assert.equal((await gate.migrationClearance()).stage, 'migrated')
})

test('独立 B 预检副本只准受控端取同一清单，拒绝文件及错误的设备证据', async t => {
  const f = fixture(t)
  const preflight = f.adapters.preflight
  for (const change of [{ installedA: '' }, { loginHttps: false }, { baselineVerified: false },
    { rejectedFloor: false }, { noDelivery: false }, { apkSha256: sha256('other') }]) {
    f.adapters.preflight = stage => ({ ...preflight(stage), ...change })
    await assert.rejects(f.probe('B'), /预检证据/)
  }
  f.adapters.preflight = preflight
  f.mutate = (req, o) => req.route === 'preflight' && req.path.endsWith('/apk') ? { response: apk(f.bytes) } : o
  await assert.rejects(f.probe('B'), /预检文件/)
  f.mutate = (req, o) => req.route === 'preflight' && req.actor === 'invited' && req.path === path
    ? { ...o, response: json(200) } : o
  await assert.rejects(f.probe('B'), /预检清单/)
})

test('离开 B 前需已交付且两组迁移核清，窗口关闭后不准补交 B', async t => {
  const f = fixture(t)
  await f.probe('B')
  await assert.rejects(f.gate.migrationClearance(), /没有已完成/)
  await f.probe('B')
  f.approve()
  f.result = 'cancelled'
  await f.deliver()
  await assert.rejects(f.gate.migrationClearance(), /没有已完成/)
  await f.probe('B')
  f.approve()
  f.result = 'delivered'
  await f.deliver()
  f.clearance.anomalyMigrated = false
  await assert.rejects(f.gate.migrationClearance(), /未核清/)
  f.clearance.anomalyMigrated = true
  await f.probe('B')
  const proof = await f.gate.migrationClearance()
  f.gate = f.restart()
  await f.probe('B')
  assert.deepEqual(await f.gate.migrationClearance(), proof)
  f.approve()
  await assert.rejects(f.deliver(), /已关闭/)
  assert.equal(f.handoffs, 2)
})

test('在线回执必须为本次核对、现行原件及同一证书，时钟回退和清单过期均阻断', async t => {
  const f = fixture(t)
  const verify = f.adapters.checkDelivery
  for (const change of [{ checkedAt: f.now - 1 }, { signerSha256: sha256('wrong') }, { sequence: 20n }]) {
    await f.probe('B')
    f.approve()
    f.adapters.checkDelivery = request => ({ ...verify(request), ...change })
    await assert.rejects(f.deliver(), /在线交付/)
  }
  await f.probe('B')
  f.approve()
  f.now--
  await assert.rejects(f.deliver(), /时钟/)
  f.now++
  await f.probe('B')
  f.approve()
  f.now = f.manifest.expiresAt
  await assert.rejects(f.deliver(), /清单已过期/)
  assert.equal(f.handoffs, 0)
})

test('隔离 HTTPS 交付须从独立登记一直核对到在线回执、重启、迁移封存与开放', async t => {
  const { createHttpsFixture } = await import('../https/fixture.mjs')
  const base = mkdtempSync(join(tmpdir(), 'https-gates-'))
  t.after(() => rmSync(base, { recursive: true, force: true }))
  const roundId = id(), apiOrigin = 'https://127.0.0.1:18843'
  const { raw } = createHttpsFixture(base, { roundId, apiOrigin })
  const now = Math.floor(Date.now() / 1000)
  const tls = { raw: Buffer.from(stringify({ ...parseJson(raw), notAfter: now + 900 })), roundId, apiOrigin, now }
  const f = fixture(t, tls)
  const expected = sha256(tls.raw)
  const { httpsPolicy, ...noPolicy } = f.registration
  assert.throws(() => createGates(noPolicy, f.adapters), /策略/)
  assert.throws(() => createGates({ ...f.registration, httpsSha256: sha256('swapped') }, f.adapters), /摘要/)
  const { httpsSha256, ...noBinding } = noPolicy
  assert.throws(() => createGates(noBinding, f.adapters), /应用标识/)
  const legacy = { ...standardTrust, apiOrigin }
  assert.throws(() => createGates({ ...f.registration, trust: legacy }, f.adapters), /应用标识/)
  await assert.rejects(createGates({ ...noBinding, trust: legacy }, f.adapters).probe('B', f.raw))
  delete f.state.repair.httpsSha256
  await assert.rejects(f.probe('B'), /交接/)
  f.state.repair.httpsSha256 = expected
  f.inventory.httpsSha256 = sha256('wrong')
  await assert.rejects(f.probe('B'), /配置/)
  f.inventory.httpsSha256 = expected
  const preflight = f.adapters.preflight
  f.adapters.preflight = stage => ({ ...preflight(stage), httpsSha256: sha256('swapped') })
  await assert.rejects(f.probe('B'), /预检/)
  f.adapters.preflight = preflight
  assert.equal((await f.probe('B')).httpsSha256, expected)
  f.approve()
  assert.equal(f.record.httpsSha256, expected)
  const check = f.adapters.checkDelivery
  f.adapters.checkDelivery = request => ({ ...check(request), httpsSha256: sha256('stale') })
  await assert.rejects(f.deliver(), /交付复核/)
  assert.equal(f.handoffs, 0)
  f.adapters.checkDelivery = check
  await f.probe('B')
  f.approve()
  await f.deliver()
  assert.equal((await f.gate.migrationClearance()).httpsSha256, expected)
  f.gate = f.restart()
  f.set('C')
  await f.probe('C')
  assert.equal((await f.gate.openC()).httpsSha256, expected)
  const expired = fixture(t, tls)
  await expired.probe('B')
  expired.approve()
  expired.duringCheck = () => { expired.now += 900 }
  await assert.rejects(expired.deliver(), /有效期/)
  assert.equal(expired.handoffs, 0)
  assert.throws(() => expired.restart(), /期限/)
})

test('交付占用或结束记录丢失不允许重放', async t => {
  for (const suffix of ['', '.result']) {
    const f = fixture(t)
    await f.probe('B')
    f.approve()
    await f.deliver()
    rmSync(join(f.registration.directory, f.record.approvalId + suffix))
    await assert.rejects(f.restart().probe('B', f.raw), /交付登记文件不完整/)
    assert.equal(f.handoffs, 1)
  }
})
