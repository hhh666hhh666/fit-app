import test from 'node:test'
import assert from 'node:assert/strict'
import { generateKeyPairSync, randomBytes } from 'node:crypto'
import {
  copyFileSync, existsSync, linkSync, mkdtempSync, readFileSync, readdirSync,
  rmSync, unlinkSync, writeFileSync,
} from 'node:fs'
import { spawnSync } from 'node:child_process'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { recipeDigest, repairRecipeDigest } from '../build/recipe.mjs'
import { httpsApp, signApproval, signCandidate, signManifest, signReceipt, verifyApproval } from '../sign/protocol.mjs'
import { initKey } from '../sign/keys.mjs'
import { parseJson, seconds, sha256, stringify } from '../sign/json.mjs'
import { execute } from './validator.mjs'
import { exclusive, id, loadCurrent, paths } from './storage.mjs'

function pair(name) {
  const { privateKey, publicKey } = generateKeyPairSync('ec', { namedCurve: 'prime256v1' })
  return { privateKey, pin: name + ':' + publicKey.export({ type: 'spki', format: 'der' }).toString('base64') }
}

function fixture(t) {
  const dir = mkdtempSync(join(tmpdir(), 'native-control-'))
  t.after(() => rmSync(dir, { force: true, recursive: true }))
  const root = join(dir, 'channel')
  const { api, state, vault, releases } = paths(root)
  const approval = pair('approval')
  const audience = pair('audience')
  const resume = pair('resume')
  const receipt = pair('receipt')
  const manifest = pair('manifest')
  const backup = pair('backup')
  const origin = {
    applicationId: 'com.fitapp.nativeapp.updateTest', apiOrigin: 'https://updates.test.invalid',
    trustEpoch: 1, signerSha256: sha256('cert'),
  }
  const config = {
    root, environment: 'isolated', resumeKey: resume.pin, audienceKey: audience.pin,
    trust: { ...origin, approvalKey: approval.pin, signingApprovalKey: pair('authorize').pin,
      receiptKey: receipt.pin, manifestKeys: [manifest.pin, backup.pin] },
  }
  let time = seconds()
  let allowed = true
  let apkValid = true
  const now = () => time
  const deps = {
    now, verifyApk(file, payload) {
      assert.ok(apkValid)
      assert.equal(sha256(readFileSync(file)), payload.apkSha256)
    },
    verifyAudience(directory, grants, epoch) {
      assert.equal(directory, api)
      assert.ok(grants.length && allowed)
      assert.equal(readFileSync(join(api, 'migration.ready'), 'utf8'), epoch)
    },
  }
  const run = (...args) => execute(config, args, deps)
  const save = raw => {
    const path = join(dir, id())
    writeFileSync(path, raw)
    return path
  }
  const write = value => save(stringify(value))
  const sign = (body, key) => save(signApproval(body, key ?? (
    body.action === 'audience' ? audience : body.action.startsWith('resume') ? resume : approval
  ).privateKey, time))
  const issue = (...args) => sign(run('challenge', ...args))
  const apply = (...args) => run('submit', issue(...args))
  const ready = () => writeFileSync(join(api, 'migration.ready'), run('inspect').authEpoch)
  const open = () => {
    ready()
    apply('audience', write([id(), id()]))
    apply('resume-empty')
  }
  function bundle(seq, version, { from, apk = 'test' + version, otherKey = false, changes = {},
    versionName = '1.0.' + version, recipe = () => recipeDigest } = {}) {
    const result = mkdtempSync(join(dir, 'bundle-'))
    const build = {
      ...origin, schema: 1, sourceCommit: sha256('code' + version).slice(0, 40), minSdk: 26,
      versionName, versionCode: version, notes: '测试 ' + version,
    }
    const keyId = otherKey ? 'backup' : 'manifest'
    const key = otherKey ? backup.privateKey : manifest.privateKey
    const payload = {
      ...build, keyId: 'receipt', issuedAt: time, taskId: id(), approvalId: id(), ciRun: '123',
      sourceSha256: sha256('src'), environmentSha256: sha256('env'),
      dependenciesSha256: sha256('deps'), unsignedBytes: 10, unsignedSha256: sha256('unsigned'),
    }
    const source = from ? readFileSync(join(from, 'receipt.json'), 'utf8') : signReceipt({
      ...payload, recipeSha256: recipe(payload),
    }, receipt.privateKey, time)
    const { taskId } = parseJson(Buffer.from(parseJson(source).payload, 'base64url'))
    const raw = signManifest({
      ...build, keyId, channel: 'stable', sequence: BigInt(seq), apkSha256: sha256(apk),
      apkBytes: Buffer.byteLength(apk), issuedAt: time, expiresAt: time + 86400 * 90, ...changes,
    }, key, time)
    writeFileSync(join(result, 'manifest.json'), raw)
    writeFileSync(join(result, 'receipt.json'), source)
    writeFileSync(join(result, 'app.apk'), apk)
    writeFileSync(join(result, 'candidate.json'), signCandidate({
      schema: 1, keyId, jobId: taskId, manifestSha256: sha256(raw), receiptSha256: sha256(source),
    }, key))
    return result
  }
  run('init')
  return {
    run, issue, apply, sign, open, ready, bundle, config, write, deps, now, approval, grantKey: audience.privateKey,
    dir, api, state, vault, releases, advance(n) { time += n }, allow(v) { allowed = v }, valid(v) { apkValid = v },
  }
}

test('独立批准、准确范围、一致前任和十分钟有效期', t => {
  const f = fixture(t)
  const { run, write, sign, ready, grantKey, advance } = f
  assert.throws(() => run('init'))
  const reused = { ...f.config, root: join(f.dir, 'reused'), audienceKey: f.config.trust.signingApprovalKey }
  assert.throws(() => execute(reused, ['init'], f.deps))
  assert.equal(existsSync(reused.root), false)
  assert.throws(() => run('challenge', 'resume-empty'))
  const grants = ['f'.repeat(32), '0'.repeat(32)]
  const file = write(grants)
  assert.throws(() => run('challenge', 'audience', file))
  ready()
  assert.throws(() => run('challenge', 'audience', write([...grants, grants[0]])))
  const scope = run('challenge', 'audience', file)
  assert.equal(scope.audienceSha256, sha256(Buffer.from(grants.toSorted().join(''), 'hex')))
  assert.throws(() => run('submit', sign(scope, f.approval.privateKey)))
  f.allow(false)
  assert.throws(() => run('submit', sign(scope)))
  f.allow(true)
  run('submit', sign(scope))
  const resume = run('challenge', 'resume-empty')
  assert.throws(() => run('submit', sign({ ...resume, action: 'resume' })))
  assert.throws(() => run('submit', sign(resume, grantKey)))
  run('submit', sign(resume))
  run('stage', f.bundle(1, 2))
  const request = run('challenge', 'activate', '1')
  assert.equal(request.previousSequence, null)
  assert.equal(request.previousManifestSha256, null)
  assert.throws(() => run('submit', write(request)))
  for (const changes of [
    { action: 'reject' }, { instanceId: id() }, { authEpoch: id() }, { challenge: id() },
    { previousSequence: 1n, previousManifestSha256: sha256('wrong') },
    { jobId: id() }, { audienceSha256: sha256('extra') }, { disabledSha256: sha256('missing') },
  ]) assert.throws(() => run('submit', sign({ ...request, ...changes })))
  const stale = sign(request)
  f.deps.fault = step => { if (step === 'before-commit') advance(600) }
  assert.throws(() => run('submit', stale), /提交前批准已失效/)
  assert.deepEqual(readdirSync(f.releases), [])
  delete f.deps.fault
  assert.throws(() => run('submit', stale))
  run('cancel')
  assert.equal(run('inspect').current, null)
  assert.throws(() => run('submit', stale))
})

test('普通通道在暂存前拒绝已签的专用配方与任意配方，即使候选绑定有效', t => {
  const { open, run, bundle, config, vault } = fixture(t)
  open()
  const repair = { role: 'A', roundId: id(), planSha256: null }
  const versionName = '0.1.2'
  const before = readdirSync(vault).sort()
  for (const recipe of [p => repairRecipeDigest(p, config.trust, repair), () => sha256('unknown')]) {
    const path = bundle(20, 2, { recipe, versionName })
    assert.throws(() => run('stage', path), /普通构建配方/)
    assert.equal(run('inspect').highestSequence, 0n)
    assert.deepEqual(readdirSync(vault).sort(), before)
  }
  run('stage', bundle(20, 2, { versionName }))
})

test('拒绝链接、额外交接文件、换包、验签失败和已拒发成品', t => {
  const f = fixture(t)
  const { run, open, bundle, apply, valid } = f
  open()
  const first = bundle(7, 2)
  const extra = join(first, 'extra.apk')
  writeFileSync(extra, 'x')
  assert.throws(() => run('stage', first))
  unlinkSync(extra)
  const alias = join(f.dir, 'alias')
  linkSync(join(first, 'app.apk'), alias)
  assert.throws(() => run('stage', first))
  unlinkSync(alias)
  valid(false)
  assert.throws(() => run('stage', first))
  valid(true)
  const tampered = bundle(6, 2)
  copyFileSync(join(first, 'candidate.json'), join(tampered, 'candidate.json'))
  assert.throws(() => run('stage', tampered))
  writeFileSync(join(tampered, 'app.apk'), 'abc')
  assert.throws(() => run('stage', tampered))
  run('stage', first)
  assert.throws(() => run('stage', first))
  assert.throws(() => run('stage', bundle(8, 2, { apk: 'fake' })))
  const old = f.issue('activate', '7')
  run('cancel')
  apply('reject', '7')
  assert.throws(() => run('submit', old))
  assert.throws(() => run('challenge', 'activate', '7'))
  assert.throws(() => run('stage', bundle(8, 3, { apk: 'test2' })))
  assert.throws(() => run('stage', bundle(8, 3, { changes: { notes: '改动' } })))
  assert.equal(run('inspect').highestSequence, 7n)
  assert.deepEqual(readdirSync(f.releases), [])
})

test('V11 切换前后中断、互斥和重试只读原收据', t => {
  const f = fixture(t)
  const { run, issue, open, bundle, deps, state, releases } = f
  open()
  run('stage', bundle(1, 2))
  f.apply('activate', '1')
  run('stage', bundle(2, 3))
  const file = issue('activate', '2')
  exclusive(paths(f.config.root), () => assert.throws(() => run('submit', file)))
  deps.fault = point => { if (point === 'before-commit') throw new Error('ENOSPC') }
  assert.throws(() => run('submit', file), /ENOSPC/)
  assert.equal(parseJson(readFileSync(state)).current.sequence, 1n)
  assert.equal(run('inspect').current.sequence, 1n)
  assert.deepEqual(readdirSync(releases), ['1'])
  deps.fault = point => { if (point === 'after-commit') throw new Error('lost reply') }
  assert.throws(() => run('submit', file), /lost reply/)
  assert.equal(parseJson(readFileSync(state)).current.sequence, 2n)
  const bytes = readFileSync(state)
  const receipt = run('submit', file)
  assert.deepEqual(readFileSync(state), bytes)
  assert.equal(receipt.sequence, 2n)
  assert.deepEqual(run('receipt', receipt.approvalId), receipt)
  assert.deepEqual(readdirSync(releases), ['2'])
  delete deps.fault
  run('pause')
  assert.throws(() => run('submit', file))
  assert.deepEqual(run('receipt', receipt.approvalId), receipt)
})

test('V11 复制后第二次核验资格失败保留旧版，重试只新增一份收据', t => {
  const { open, run, bundle, apply, issue, config, deps, state, releases } = fixture(t)
  open()
  run('stage', bundle(1, 2))
  apply('activate', '1')
  run('stage', bundle(2, 3))
  const file = issue('activate', '2')
  const ledger = () => loadCurrent(paths(config.root))
  const before = ledger()
  const bytes = readFileSync(state)
  const { verifyAudience } = deps
  let checks = 0
  deps.verifyAudience = (...args) => {
    verifyAudience(...args)
    if (++checks === 2) {
      assert.deepEqual(readdirSync(releases).sort(), ['1', '2'])
      assert.deepEqual(readFileSync(state), bytes)
      throw new Error('模拟资格失效')
    }
  }
  assert.throws(() => run('submit', file), /模拟资格失效/)
  assert.deepEqual(readFileSync(state), bytes)
  assert.deepEqual(readdirSync(releases), ['1'])
  assert.deepEqual(ledger(), before)
  assert.throws(() => run('receipt', before.pending.approvalId), /无此审批收据/)
  assert.equal(run('inspect').current.sequence, 1n)

  const receipt = run('submit', file)
  assert.equal(checks, 4)
  assert.equal(receipt.approvalId, before.pending.approvalId)
  assert.equal(run('inspect').current.sequence, 2n)
  assert.deepEqual(readdirSync(releases), ['2'])
  const committed = readFileSync(state)
  assert.deepEqual(run('submit', file), receipt)
  assert.deepEqual(readFileSync(state), committed)
  assert.deepEqual(ledger().receipts, [...before.receipts, receipt])
})

test('V12 暂停、原指针恢复、撤下、空通道独立重开与更高码修复', t => {
  const f = fixture(t)
  const { run, issue, open, bundle, apply, releases } = f
  open()
  run('stage', bundle(5, 3))
  const approval = issue('activate', '5')
  run('submit', approval)
  assert.throws(() => run('challenge', 'withdraw'))
  run('stage', bundle(6, 4))
  const late = issue('activate', '6')
  assert.equal(run('pause').current.sequence, 5n)
  assert.deepEqual(readdirSync(releases), [])
  assert.throws(() => run('challenge', 'resume-empty'))
  apply('resume')
  assert.deepEqual(readdirSync(releases), ['5'])
  assert.throws(() => run('submit', late))
  assert.throws(() => run('submit', approval))
  run('pause')
  apply('withdraw')
  const withdrawn = run('inspect')
  assert.equal(withdrawn.paused, true)
  assert.equal(withdrawn.current, null)
  assert.equal(withdrawn.highestVersionCode, 4)
  assert.throws(() => run('challenge', 'resume'))
  assert.throws(() => run('stage', bundle(7, 5)))
  const reopen = issue('resume-empty')
  assert.throws(() => run('submit', late))
  run('submit', reopen)
  assert.throws(() => run('submit', reopen))
  assert.throws(() => run('submit', approval))
  assert.throws(() => run('challenge', 'activate', '6'))
  assert.deepEqual(readdirSync(releases), [])
  assert.throws(() => run('stage', bundle(7, 5, { apk: 'test3' })))
  run('stage', bundle(7, 5))
  const repair = issue('activate', '7')
  assert.throws(() => run('submit', reopen))
  run('submit', repair)
  assert.deepEqual(readdirSync(releases), ['7'])
  assert.equal(run('inspect').current.sequence, 7n)
})

test('独立进程在替换两侧退出，自动释放写锁，暂存孤立目录只能由原件继续', t => {
  const f = fixture(t)
  f.open()
  const bundle = f.bundle(1, 2)
  const config = f.write(f.config)
  const interrupted = (op, file, point) => {
    const program = `
      import { execute } from './validator.mjs'
      import { read } from './storage.mjs'
      import { parseJson } from '../sign/json.mjs'
      const [config, op, file, point, time] = process.argv.slice(1)
      execute(parseJson(read(config)), [op, file], {
        verifyApk() {}, verifyAudience() {}, now: () => Number(time),
        fault(step) { if (step === point) process.exit(83) }
      })
    `
    const child = spawnSync(process.execPath, ['--input-type=module', '-e', program, config, op, file, point, String(f.now())],
      { cwd: import.meta.dirname, windowsHide: true, encoding: 'utf8', timeout: 20000 })
    assert.equal(child.status, 83, child.stderr)
  }
  interrupted('stage', bundle, 'before-commit')
  assert.equal(f.run('inspect').highestSequence, 0n)
  assert.throws(() => f.run('stage', f.bundle(1, 3)))
  assert.equal(f.run('stage', bundle).status, 'staged')
  const file = f.issue('activate', '1')
  interrupted('submit', file, 'before-commit')
  assert.equal(f.run('inspect').current, null)
  assert.deepEqual(readdirSync(f.releases), [])
  interrupted('submit', file, 'after-commit')
  assert.equal(f.run('inspect').current.sequence, 1n)
  assert.equal(f.run('submit', file).sequence, 1n)
  assert.deepEqual(readdirSync(f.releases), ['1'])
})

test('灾备比对独立账本，换实例、清资格和重新认证', t => {
  const f = fixture(t)
  const { run, ready, open, write, apply, issue, state } = f
  open()
  const old = run('inspect')
  assert.throws(() => run('restore', old.ledgerSha256))
  run('pause')
  const late = issue('resume-empty')
  assert.throws(() => run('restore', sha256('stale')))
  const previous = loadCurrent(paths(f.config.root))
  const restored = run('restore', old.ledgerSha256)
  assert.equal(restored.paused, true)
  assert.notEqual(restored.authEpoch, previous.authEpoch)
  assert.notEqual(loadCurrent(paths(f.config.root)).instanceId, previous.instanceId)
  assert.equal(restored.audienceCount, 0)
  assert.throws(() => run('challenge', 'audience', write([id()])))
  assert.throws(() => run('submit', late))
  ready()
  const grant = id()
  apply('audience', write([grant, id()]))
  apply('resume-empty')
  f.allow(false)
  apply('audience', write([grant]))
  assert.equal(run('inspect').audienceCount, 1)
  apply('audience', write([]))
  assert.equal(run('inspect').paused, true)
  assert.ok(!readFileSync(state, 'utf8').includes(grant))
})

test('V12 灾备换代后旧批准与旧邀请失效，重邀并重新批准才能交付原件', t => {
  const { run, open, bundle, apply, issue, write, ready, deps, state, releases } = fixture(t)
  open()
  run('stage', bundle(1, 2))
  const activation = issue('activate', '1')
  const receipt = run('submit', activation)
  const original = () => ['app.apk', 'manifest.json'].map(name => readFileSync(join(releases, '1', name)))
  const bytes = original()
  const old = run('inspect')
  const oldGrant = parseJson(readFileSync(state)).audience[0]
  const request = ({ current, authEpoch, ledgerSha256 }, grantId) => ({ ...current, authEpoch, ledgerSha256, grantId })
  const oldRequest = write(request(old, oldGrant))
  assert.equal(run('check-delivery', oldRequest).sequence, 1n)
  run('pause')
  const late = issue('resume')
  const restored = run('restore', run('inspect').ledgerSha256)
  assert.notEqual(restored.instanceId, old.instanceId)
  assert.notEqual(restored.authEpoch, old.authEpoch)
  assert.equal(restored.audienceCount, 0)
  assert.equal(restored.paused, true)
  assert.deepEqual(restored.current, old.current)
  assert.deepEqual(readdirSync(releases), [])
  assert.deepEqual(run('receipt', receipt.approvalId), receipt)
  assert.throws(() => run('submit', activation))
  assert.throws(() => run('check-delivery', oldRequest))

  const grant = id()
  const audience = write([grant])
  assert.throws(() => run('challenge', 'audience', audience), /未核实迁移标记/)
  ready()
  const { verifyAudience } = deps
  deps.verifyAudience = (directory, grants, epoch) => {
    verifyAudience(directory, grants, epoch)
    if (grants.includes(oldGrant)) throw new Error('模拟旧邀请失效')
  }
  assert.throws(() => run('challenge', 'audience', write([oldGrant])), /模拟旧邀请失效/)
  apply('audience', audience)
  const resume = issue('resume')
  assert.throws(() => run('submit', late), /批准与挑战不匹配/)
  run('submit', resume)
  const fresh = request(run('inspect'), grant)
  assert.deepEqual(original(), bytes)
  assert.throws(() => run('check-delivery', oldRequest), /交付范围或原件不符/)
  assert.throws(() => run('check-delivery', write({ ...fresh, grantId: oldGrant })), /交付范围或原件不符/)
  assert.throws(() => run('check-delivery', write({ ...fresh, authEpoch: old.authEpoch })), /交付范围或原件不符/)
  assert.equal(run('check-delivery', write(fresh)).sequence, 1n)
})

test('更高序号、相同成品的续期与备用清单钥，保留正 64 位精度', t => {
  const f = fixture(t)
  const { open, bundle, run, apply, advance } = f
  open()
  const first = bundle(1, 2)
  run('stage', first)
  apply('activate', '1')
  advance(61 * 86400)
  assert.equal(run('inspect').renewal, '30d')
  advance(23 * 86400)
  assert.equal(run('inspect').renewal, '7d')
  advance(7 * 86400)
  assert.equal(run('inspect').renewal, 'expired')
  const next = 9223372036854775806n
  run('stage', bundle(next, 2, { from: first }))
  apply('activate', String(next))
  const backup = bundle(next + 1n, 2, { from: first, otherKey: true })
  run('stage', backup)
  apply('activate', String(next + 1n))
  assert.equal(run('inspect').current.sequence, next + 1n)
  assert.equal(run('inspect').renewal, null)
})

test('锁内再验原件、现行字节和迁移标记，异常关闭', t => {
  const f = fixture(t)
  const { run, valid, open, bundle, apply, issue, state, releases, api } = f
  open()
  run('stage', bundle(1, 2))
  const signed = issue('activate', '1')
  valid(false)
  assert.throws(() => run('submit', signed))
  assert.equal(run('inspect').current, null)
  valid(true)
  run('submit', signed)
  unlinkSync(join(releases, '1', 'app.apk'))
  assert.throws(() => run('inspect'))
  assert.equal(run('inspect').paused, true)
  apply('resume')
  assert.ok(existsSync(join(releases, '1', 'app.apk')))
  unlinkSync(join(api, 'migration.ready'))
  assert.throws(() => run('inspect'))
  assert.equal(run('inspect').paused, true)
  writeFileSync(state, '{}')
  assert.throws(() => run('inspect'))
  assert.throws(() => run('challenge', 'resume-empty'))
  assert.throws(() => run('init'))
})

test('换钥与回拨作废挑战，失效审批无法恢复', t => {
  const f = fixture(t)
  f.open()
  f.run('pause')
  const old = f.issue('resume-empty')
  const ledger = f.run('inspect').ledgerSha256
  f.config.resumeKey = pair('new').pin
  assert.throws(() => f.run('submit', old))
  f.run('rotate', ledger)
  assert.throws(() => f.run('submit', old))
  const request = f.run('challenge', 'resume-empty')
  f.advance(-10)
  assert.throws(() => f.run('cancel'))
  f.run('pause')
  assert.notEqual(f.run('inspect').generation, request.generation)
})

test('手工交付限正在授权的当前原件，公开目录不展示旧账本', t => {
  const f = fixture(t)
  const { run, apply, write, open, bundle, state, allow, vault } = f
  open()
  run('stage', bundle(1, 2))
  apply('activate', '1')
  const grantId = parseJson(readFileSync(state)).audience[0]
  const { current, authEpoch, ledgerSha256 } = run('inspect')
  const target = { ...current, authEpoch, ledgerSha256, grantId }
  const file = write(target)
  assert.equal(run('check-delivery', file).versionCode, 2)
  for (const changes of [{ grantId: id() }, { authEpoch: id() }, { ledgerSha256: sha256('stale') }]) {
    assert.throws(() => run('check-delivery', write({ ...target, ...changes })))
  }
  allow(false)
  assert.throws(() => run('check-delivery', file))
  allow(true)
  run('pause')
  assert.throws(() => run('check-delivery', file))
  apply('withdraw')
  apply('resume-empty')
  assert.throws(() => run('check-delivery', file))
  run('stage', bundle(2, 3))
  apply('activate', '2')
  assert.throws(() => run('check-delivery', file))
  assert.ok(!readFileSync(state, 'utf8').includes(current.manifestSha256))
  const snapshot = parseJson(readFileSync(state))
  assert.deepEqual(Object.keys(snapshot), [
    'schema', 'paused', 'current', 'authEpoch', 'audience', 'generation', 'pending', 'snapshotSha256', 'checksum',
  ])
  unlinkSync(join(vault, 'snapshot-' + snapshot.snapshotSha256))
  assert.throws(() => run('inspect'))
  assert.equal(existsSync(state), false)
  assert.deepEqual(readdirSync(f.releases), [])
  assert.throws(() => run('challenge', 'activate', '2'))
})

test('独立审批 CLI 绑定核准摘要，输出不含解锁材料', t => {
  const f = fixture(t)
  const dir = join(f.dir, 'key')
  const input = randomBytes(32).toString('hex')
  const approvalKey = initKey(dir, input, 'approval')
  const data = f.run('inspect')
  f.config.resumeKey = approvalKey
  f.run('rotate', data.ledgerSha256)
  f.ready()
  f.apply('audience', f.write([id()]))
  const challenge = f.run('challenge', 'resume-empty')
  const file = f.write(challenge)
  const sign = hash => spawnSync(process.execPath, [join(import.meta.dirname, 'approve.mjs'), file, dir, hash],
    { input: input + '\n', windowsHide: true, encoding: 'utf8' })
  assert.equal(sign(sha256('not reviewed')).status, 1)
  const result = sign(sha256(readFileSync(file)))
  assert.equal(result.status, 0)
  assert.ok(!(result.stderr + result.stdout).includes(input))
  assert.deepEqual(verifyApproval(result.stdout, { ...f.config.trust, approvalKey }, 'resume-empty'), challenge)
  const r9 = stringify({ ...challenge, applicationId: httpsApp, apiOrigin: 'https://127.0.0.1:18443' })
  writeFileSync(file, r9)
  const rejected = sign(sha256(r9))
  assert.equal(rejected.status, 1)
  assert.equal(rejected.stdout, '')
  const config = f.write(f.config)
  const info = spawnSync(process.execPath, [join(import.meta.dirname, 'channel.mjs'), 'inspect', config],
    { windowsHide: true, encoding: 'utf8' })
  assert.equal(info.status, 0)
  assert.equal(parseJson(info.stdout).pending, 'resume-empty')
})
