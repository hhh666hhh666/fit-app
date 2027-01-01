import test from 'node:test'
import { generateKeyPairSync, randomBytes, X509Certificate } from 'node:crypto'
import assert from 'node:assert/strict'
import { existsSync, mkdirSync, mkdtempSync, readFileSync, realpathSync, renameSync, rmSync, writeFileSync } from 'node:fs'
import { execFileSync } from 'node:child_process'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { collect, treeDigest } from './collector.mjs'
import { argumentsFor, checkPlan, recipeDigest, recipeFor, sourceFields } from './isolate.mjs'
import { repairRecipeDigest } from './recipe.mjs'
import { parseJson, seconds, sha256, stringify } from '../sign/json.mjs'
import { signManifest, verifyReceipt } from '../sign/protocol.mjs'
import { verifyApk, verifyUnsigned } from '../sign/apk.mjs'
import { probe, tool } from '../sign/io.mjs'
import { initKey, signAligned } from '../sign/keys.mjs'
import { synthetic } from '../sign/synthetic.mjs'
import { makeFault, makePlan } from '../repair/plan.mjs'
import { createHttpsFixture } from '../https/fixture.mjs'

function pair(id) {
  const { privateKey, publicKey } = generateKeyPairSync('ec', { namedCurve: 'prime256v1' })
  return { privateKey, pin: id + ':' + publicKey.export({ format: 'der', type: 'spki' }).toString('base64') }
}

function workspace(t) {
  const root = mkdtempSync(join(tmpdir(), 'fit-isolate-'))
  t.after(() => rmSync(root, { recursive: true, force: true }))
  const [source, dependencies, tasks, ciEvidence] = ['src', 'seed', 'jobs', 'ci'].map(n => join(root, n))
  for (const dir of [dependencies, tasks, ...['build', '.kotlin', 'app/build'].map(d => join(source, 'android-native', d))]) {
    mkdirSync(dir, { recursive: true })
  }
  const head = '1'.repeat(40)
  writeFileSync(ciEvidence, 'ci')
  const main = pair('main'), spare = pair('spare'), receipt = pair('receipt')
  const plan = {
    source, dependencies, tasks, ciEvidence, schema: 1, environment: 'isolated', repository: 'hhh666hhh666/fit-app',
    branch: 'master', channel: 'stable', head, ciResult: 'success', mergedCommit: head, ciCommit: head, ciRun: '1',
    recipeSha256: recipeDigest, taskId: '1'.repeat(32), approvalId: '2'.repeat(32),
    sourceSha256: treeDigest(source), dependenciesSha256: treeDigest(dependencies), environmentSha256: sha256('img'),
    ciEvidenceSha256: sha256('ci'), versionCode: 2, versionName: '0.1.2', image: 'sha256:' + sha256('img'),
    trust: { applicationId: 'com.fitapp.nativeapp.updateTest', apiOrigin: 'https://updates.test.invalid',
      signerSha256: sha256('apk'), trustEpoch: 1, manifestKeys: [main.pin, spare.pin],
      receiptKey: receipt.pin, signingApprovalKey: pair('sign').pin, approvalKey: pair('activate').pin },
  }
  return { root, main, spare, receipt, plan }
}
const check = p => checkPlan(p, sha256(stringify(p)))

test('离线任务固定提交、工具、依赖与空挂载点。拒绝混入产物、失败 CI 及重复任务', t => {
  const { plan } = workspace(t)
  const { source, head } = plan
  assert.equal(recipeDigest, 'a1aa529abb35909b04446aa1b401688b572f31f3338f7c3f420f9b71540cf5f2')
  const job = check(plan)
  const args = argumentsFor(plan, job, 1000, 1000)
  for (const flag of ['--network=none', '--pull=never', '--read-only', '--cap-drop=ALL']) assert(args.includes(flag))
  assert.throws(() => argumentsFor(plan, job, 0, 0))
  assert.throws(() => checkPlan(plan, ''))
  for (const bad of [{ ciResult: 'failure' }, { ciCommit: '2'.repeat(40) }, { image: 'latest' },
    { environment: 'production' }, { dependenciesSha256: head + head.slice(0, 24) }]) {
    assert.throws(() => check({ ...plan, ...bad }))
  }
  mkdirSync(job)
  assert.throws(() => check(plan), /任务号已用/)
  writeFileSync(join(source, 'android-native/app/build/old.apk'), 'old')
  assert.throws(() => check({ ...plan, taskId: '3'.repeat(32) }), /挂载点/)
})

function drill(t, apiOrigin = 'https://updates.test.invalid') {
  const { root, main, spare, receipt, plan } = workspace(t)
  const toolsDir = join(root, 'host')
  mkdirSync(toolsDir)
  const oldTrust = { ...plan.trust, apiOrigin }
  const newTrust = { ...oldTrust, trustEpoch: 2, manifestKeys: [pair('new-main').pin, pair('new-spare').pin] }
  const { applicationId, signerSha256 } = oldTrust
  const now = seconds()
  const rawA = signManifest({
    schema: 1, keyId: 'main', applicationId, apiOrigin, signerSha256, trustEpoch: 1, channel: 'stable',
    sequence: 20n, versionCode: 2, versionName: '0.1.2', minSdk: 26, notes: 'Updates.', sourceCommit: plan.head,
    apkBytes: 10, apkSha256: sha256('A'), issuedAt: now, expiresAt: now + 3600,
  }, main.privateKey, now)
  const rawX = makeFault(rawA, oldTrust, spare.privateKey, now)
  const raw = makePlan({ oldTrust, newTrust, rawA, rawX, id: 'a'.repeat(32), now })
  const repairPlan = join(root, 'repair-plan.json')
  writeFileSync(repairPlan, raw)
  function build(role, versionCode) {
    const p = {
      ...plan, trust: role === 'A' ? oldTrust : newTrust, versionCode, versionName: '0.1.' + versionCode,
      repair: { roundId: 'b'.repeat(32), role, planSha256: role === 'B' ? sha256(raw) : null },
      notes: 'Updates.', tools: { javaHome: toolsDir, buildTools: toolsDir },
    }
    if (role === 'B') p.repairPlan = repairPlan
    return { ...p, recipeSha256: recipeFor(p) }
  }
  return { root, raw, privateKey: receipt.privateKey, ordinary: plan, a: build('A', 2), b: build('B', 3), c: build('C', 4) }
}

test('A、B、C 独立绑定命令、岗位、版本、轮次与来源，只有 B 挂载冻结计划', t => {
  const { a, b, c, ordinary, raw } = drill(t)
  assert.equal(new Set([a, b, c, ordinary].map(p => p.recipeSha256)).size, 4)
  for (const p of [a, b, c]) {
    const job = check(p)
    const args = argumentsFor(p, job, 1000, 1000)
    const command = args.at(-1)
    assert.equal(command.includes('Release'), false)
    assert.ok(command.includes('-PupdateTestRepairRole=' + p.repair.role))
    assert.equal(command.includes('-PupdateTestRepairPlan=/repair-plan.json'), p === b)
    assert.equal(args.includes('type=bind,source=' + join(job, 'repair-plan.json') +
      ',target=/repair-plan.json,readonly'), p === b)
    assert.ok(!args.join(' ').includes(b.repairPlan))
    assert.throws(() => check({ ...p, recipeSha256: recipeDigest }))
    for (const patch of [{ notes: 'changed' }, { taskId: 'd'.repeat(32) }, { sourceSha256: sha256('other') },
      { trust: { ...p.trust, manifestKeys: [pair('main').pin, p.trust.manifestKeys[1]] } },
      { repair: { ...p.repair, roundId: 'f'.repeat(32) } }]) assert.throws(() => check({ ...p, ...patch }))
  }
  for (const p of [ordinary, a, c]) assert.throws(() => check({ ...p, repairPlan: b.repairPlan }), /只有修复版/)
  assert.throws(() => check({ ...ordinary, recipeSha256: a.recipeSha256 }))
  assert.throws(() => check({ ...b, repair: { ...b.repair, planSha256: null } }))
  assert.throws(() => check({ ...b, tools: { ...b.tools, javaHome: b.source } }), /验包工具/)
  assert.throws(() => check({ ...b, repairPlan: undefined }), /绝对路径/)
  assert.throws(() => check({ ...b, versionCode: 4, versionName: '0.1.4' }), /信任代次/)
  writeFileSync(b.repairPlan, Buffer.concat([raw, Buffer.from('\n')]))
  assert.throws(() => check(b), /摘要/)
  for (const invalid of [Buffer.from(raw.toString().replace('{', '{"schema":1,')),
    Buffer.from(raw.toString().replace('{', '{"unknown":1,')), Buffer.from([0xff]), Buffer.alloc(16385)]) {
    writeFileSync(b.repairPlan, invalid)
    const changed = { ...b, repair: { ...b.repair, planSha256: sha256(invalid) } }
    assert.throws(() => check({ ...changed, recipeSha256: recipeFor(changed) }))
  }
})

const javaHome = process.env.NATIVE_TEST_JAVA_HOME
const buildTools = process.env.NATIVE_TEST_BUILD_TOOLS
const loopback = 'https://127.0.0.1:18443'

function withHttps(plan, isolatedHttps, httpsSha256) {
  const task = { ...plan, repair: { ...plan.repair, httpsSha256 }, isolatedHttps }
  return { ...task, recipeSha256: recipeFor(task) }
}

test('H01 仅专用三版挂载描述副本。拒绝错源、漏项、额外参数及新旧配方互换', t => {
  const { root, ordinary, a, b, c } = drill(t, loopback)
  const path = join(root, 'description')
  const digest = sha256('approved')
  for (const old of [ordinary, a, b, c]) {
    assert.throws(() => check({ ...old, isolatedHttps: path }), /描述文件/)
    const job = check(old)
    for (const extra of [{ httpsPolicy: '{}' }, { httpsSha256: digest }, { updateTestHttps: path },
      { updateTestHttpsRound: 'a'.repeat(32) }, { updateTestHttpsSha256: digest }, { isolatedHttps: path }]) {
      const misplaced = [{ ...old, trust: { ...old.trust, ...extra } }, { ...old, tools: { ...old.tools, ...extra } }]
      if (!extra.isolatedHttps) misplaced.push({ ...old, ...extra })
      for (const input of misplaced) {
        const decoded = parseJson(stringify(input))
        assert.throws(() => check(decoded), /参数位置/)
        assert.throws(() => argumentsFor(decoded, job, 1000, 1000), /参数位置/)
      }
    }
    assert.ok(!argumentsFor(old, job, 1000, 1000).join(' ').includes('isolated-https'))
    if (old === ordinary) continue
    const plan = withHttps(old, path, digest)
    const args = argumentsFor(plan, job, 1000, 1000)
    assert.ok(args.includes('type=bind,source=' + join(job, 'isolated-https.json') + ',target=/isolated-https.json,readonly'))
    assert.ok(!args.join(' ').includes(path))
    assert.ok(args.at(-1).includes('-PupdateTestHttps=/isolated-https.json -PupdateTestHttpsSha256=' + digest +
      ' -PupdateTestHttpsRound=' + old.repair.roundId))
    assert.equal(args.at(-1).includes('repair-plan.json'), old === b)
    assert.notEqual(plan.recipeSha256, old.recipeSha256)
    assert.notEqual(plan.recipeSha256, withHttps(old, path, sha256('different')).recipeSha256)
    assert.throws(() => check({ ...old, recipeSha256: plan.recipeSha256 }), /批准/)
    assert.throws(() => check({ ...plan, recipeSha256: old.recipeSha256 }), /批准/)
    assert.throws(() => check({ ...plan, isolatedHttps: 'relative' }), /绝对路径/)
    const { isolatedHttps, ...missing } = plan
    assert.throws(() => check(missing), /描述文件/)
    for (const invalid of [null, undefined, '', digest.toUpperCase(), 'x']) {
      assert.throws(() => withHttps(old, path, invalid), /httpsSha256/)
    }
  }
  for (const apiOrigin of ['https://updates.test.invalid', 'https://10.0.2.2:18443', 'https://127.0.0.1:1023']) {
    assert.throws(() => withHttps({ ...a, trust: { ...a.trust, apiOrigin } }, path, digest))
  }
  const misplaced = join(a.dependencies, 'description')
  writeFileSync(misplaced, 'bad')
  assert.throws(() => check(withHttps(a, misplaced, digest)), /独立于/)
})

test('H01 核对三版唯一的 HTTPS 资产、登记摘要、轮次及实际 DEX，B 同时核对计划',
  { skip: !javaHome && !buildTools }, t => {
    const { root, a, b, c, raw, privateKey } = drill(t, loopback)
    // Register real directories for the isolated task. The fixture separately needs
    // the configured SDK layout to locate platforms/android-34 beside build-tools.
    const tools = { javaHome, buildTools }
    const hostTools = { javaHome: realpathSync(javaHome), buildTools: realpathSync(buildTools) }
    const directory = () => mkdtempSync(join(root, 'https-'))
    const { roundId } = a.repair
    const { raw: policy, httpsSha256, key } = createHttpsFixture(directory(), { apiOrigin: loopback, roundId, javaHome })
    key.fill(0)
    const path = join(root, 'policy')
    writeFileSync(path, policy)
    const task = old => withHttps({ ...old, tools: hostTools }, path, httpsSha256)
    const checkFile = (apk, plan) => {
      const bytes = readFileSync(apk)
      verifyUnsigned(apk, { ...sourceFields(plan), unsignedBytes: bytes.length, unsignedSha256: sha256(bytes) },
        plan.trust, tools, plan.repair)
    }
    const add = (apk, name, bytes) => {
      const temp = directory()
      mkdirSync(join(temp, 'assets'))
      writeFileSync(join(temp, name), bytes)
      execFileSync(join(javaHome, 'bin/jar'), ['--update', '--file', apk, '--no-manifest', '-C', temp, name],
        { windowsHide: true })
    }
    for (const old of [a, b, c]) {
      const plan = task(old)
      check(plan)
      const { repair, trust, sourceSha256 } = plan
      const output = directory()
      const apk = join(output, 'app-updateTest-unsigned.apk')
      renameSync(synthetic(directory(), tools, trust, repair, old === b ? raw : undefined, policy), apk)
      const result = collect({ directory: output, target: directory(), approved: sourceFields(plan),
        before: sourceSha256, after: sourceSha256, privateKey, trust, tools, repair })
      const receipt = verifyReceipt(result.receipt, trust)
      assert.equal(receipt.recipeSha256, plan.recipeSha256)
      assert.ok(!Object.hasOwn(receipt, 'httpsSha256'))
      assert.throws(() => checkFile(apk, old), /HTTPS 描述资产/)
      assert.throws(() => checkFile(apk, { ...plan, recipeSha256: old.recipeSha256 }), /配方摘要/)
      if (old === a) {
        assert.throws(() => checkFile(apk, { ...plan, recipeSha256: recipeDigest, repair: undefined }), /HTTPS 描述资产/)
        const changed = task({ ...a, repair: { ...a.repair, roundId: 'd'.repeat(32) } })
        assert.throws(() => checkFile(apk, changed), /轮次/)
        const swapped = Buffer.from(policy.toString().replace(roundId, changed.repair.roundId))
        add(apk, 'assets/isolated-https.json', swapped)
        assert.throws(() => checkFile(apk, plan), /摘要/)
        assert.throws(() => checkFile(apk, withHttps(changed, path, sha256(swapped))), /DEX/)
      } else if (old === b) {
        const changed = parseJson(raw)
        const ca = new X509Certificate(Buffer.from(parseJson(policy).caDer, 'base64'))
        changed.oldKeys[0].spkiSha256 = sha256(ca.publicKey.export({ format: 'der', type: 'spki' }))
        const repairPlan = join(root, 'reused-plan')
        writeFileSync(repairPlan, stringify(changed))
        const reused = task({ ...b, repairPlan, repair: { ...b.repair, planSha256: sha256(stringify(changed)) } })
        assert.throws(() => check(reused), /HTTPS 退役公钥/)
        add(apk, 'assets/repair-plan.json', Buffer.from(stringify(changed)))
        assert.throws(() => checkFile(apk, reused), /HTTPS 退役公钥/)
        add(apk, 'assets/repair-plan.json', Buffer.from('unapproved'))
        assert.throws(() => checkFile(apk, plan), /计划摘要/)
      } else {
        add(apk, 'assets/ISOLATED-HTTPS.JSON', policy)
        assert.throws(() => checkFile(apk, plan), /java 执行失败/)
      }
    }
    const legacy = synthetic(directory(), tools, c.trust, { ...c.repair, httpsSha256: '' })
    checkFile(legacy, c)
    assert.throws(() => checkFile(legacy, task(c)), /缺少描述资产/)
    add(legacy, 'assets/isolated-https.json', policy)
    assert.throws(() => checkFile(legacy, task(c)), /DEX/)
    add(legacy, 'assets/isolated-https.jsom', policy)
    const duplicate = readFileSync(legacy).toString('latin1').replaceAll('isolated-https.jsom', 'isolated-https.json')
    writeFileSync(legacy, Buffer.from(duplicate, 'latin1'))
    assert.throws(() => probe(tools, 'unsigned', legacy), /java 执行失败/)
    writeFileSync(path, Buffer.concat([policy, Buffer.from('\n')]))
    assert.throws(() => check(task(c)), /摘要/)
  })

test('H01 签后历史复核按登记时点检查，过期后不能签发或用于当前交付', { skip: !javaHome && !buildTools }, t => {
  const { root, a } = drill(t, loopback)
  const tools = { javaHome, buildTools }
  const { roundId } = a.repair
  const sample = createHttpsFixture(mkdtempSync(join(root, 'tls-')), { apiOrigin: loopback, roundId, javaHome })
  sample.key.fill(0)
  const parsed = parseJson(sample.raw)
  const at = parsed.notBefore
  const policy = Buffer.from(stringify({ ...parsed, notAfter: at + 1 }))
  const dir = join(root, 'signer')
  const pass = randomBytes(24).toString('hex')
  const signerSha256 = initKey(dir, pass, 'apk', tools)
  const trust = { ...a.trust, signerSha256 }
  const repair = { ...a.repair, httpsSha256: sha256(policy) }
  const unsigned = synthetic(root, tools, trust, repair, undefined, policy)
  const bytes = readFileSync(unsigned)
  const source = { ...sourceFields(a), signerSha256, unsignedSha256: sha256(bytes), unsignedBytes: bytes.length }
  source.recipeSha256 = repairRecipeDigest(source, trust, repair)
  assert.ok(seconds() > at)
  assert.throws(() => verifyUnsigned(unsigned, source, trust, tools, repair, { at }), /授权期限/)
  // Construct an inert signed fixture directly. No signing ledger or channel is opened.
  const aligned = join(root, 'aligned.apk'), apk = join(root, 'signed.apk')
  tool(tools, 'zipalign', ['-p', '4', unsigned, aligned])
  signAligned(tools, aligned, apk, dir, pass, signerSha256)
  const signed = readFileSync(apk)
  const manifest = { ...source, apkSha256: sha256(signed), apkBytes: signed.length }
  verifyApk(apk, manifest, trust, tools, repair, { at })
  assert.throws(() => verifyApk(apk, manifest, trust, tools, repair, { at: at + 1 }), /授权期限/)
  assert.throws(() => verifyApk(apk, manifest, trust, tools, repair), /授权期限/)
  for (const audit of [{}, { at: undefined }, { at: seconds() + 3600 }, { at, override: true }]) {
    assert.throws(() => verifyApk(apk, manifest, trust, tools, repair, audit), /字段/)
  }
})

test('仅旧受控普通任务兼容宿主的固定工具目录，三版和显式配置不允许回退', async t => {
  const { root, ordinary, a } = drill(t)
  const jdk = join(root, 'jdk'), sdk = join(root, 'sdk'), android = join(sdk, 'build-tools', '34.0.0')
  mkdirSync(jdk)
  mkdirSync(android, { recursive: true })
  writeFileSync(join(jdk, 'release'), 'JAVA_VERSION="21.0.5"')
  writeFileSync(join(android, 'source.properties'), 'Pkg.Revision=34.0.0')
  const { JAVA_HOME, ANDROID_HOME } = process.env
  let legacyHostTools
  try {
    process.env.JAVA_HOME = jdk
    process.env.ANDROID_HOME = sdk
    legacyHostTools = (await import('./isolate.mjs?host-test')).legacyHostTools
  } finally {
    if (JAVA_HOME === undefined) delete process.env.JAVA_HOME
    else process.env.JAVA_HOME = JAVA_HOME
    if (ANDROID_HOME === undefined) delete process.env.ANDROID_HOME
    else process.env.ANDROID_HOME = ANDROID_HOME
  }
  assert.deepEqual(legacyHostTools(ordinary), { javaHome: jdk, buildTools: android })
  assert.throws(() => legacyHostTools(a))
  assert.throws(() => legacyHostTools({ ...ordinary, tools: null }))
  assert.throws(() => legacyHostTools({ ...ordinary, source: jdk }), /独立/)
  writeFileSync(join(android, 'source.properties'), 'Pkg.Revision=33.0.0')
  assert.throws(() => legacyHostTools(ordinary), /版本不符/)
})

test('普通收集器只允许固定命令或受信的本地两版脚本，不能自行登记配方', t => {
  const { root, privateKey, a } = drill(t)
  const directory = join(root, 'output')
  const target = join(root, 'handoff')
  mkdirSync(directory)
  mkdirSync(target)
  const approved = sourceFields(a)
  const input = { directory, target, before: a.sourceSha256, after: a.sourceSha256, privateKey }
  for (const recipeSha256 of [approved.recipeSha256, sha256('unknown'), undefined]) {
    assert.throws(() => collect({ ...input, approved: { ...approved, recipeSha256 } }), /普通构建配方/)
    assert.ok(!existsSync(join(target, 'receipt.json')))
  }
  for (const options of [{}, { trust: a.trust }, { tools: a.tools }]) {
    assert.throws(() => collect({ ...input, approved: { ...approved, recipeSha256: recipeDigest }, ...options }), /完整验包/)
    assert.ok(!existsSync(join(target, 'receipt.json')))
  }
})

test('H01 受控普通收集与本地两版均拒绝无资产但 DEX 带 HTTPS 常量的 APK', { skip: !javaHome && !buildTools }, t => {
  const { root, privateKey, a } = drill(t)
  const tools = { javaHome, buildTools }
  const { trust, sourceSha256 } = a
  const original = process.env.JAVA_HOME
  process.env.JAVA_HOME = javaHome
  t.after(() => {
    if (original === undefined) delete process.env.JAVA_HOME
    else process.env.JAVA_HOME = original
  })
  const local = sha256(readFileSync(join(import.meta.dirname, '../drill.mjs')))
  const build = (httpsSha256, asset) => {
    const directory = mkdtempSync(join(root, 'output-'))
    const role = { role: '', planSha256: null, roundId: a.repair.roundId, httpsSha256 }
    const apk = synthetic(mkdtempSync(join(root, 'source-')), tools, trust, role, undefined, asset)
    renameSync(apk, join(directory, 'app-updateTest-unsigned.apk'))
    return directory
  }
  const ordinary = build('')
  const badDex = build(sha256('unexpected'))
  const badAsset = build('', Buffer.from('unexpected'))
  for (const recipeSha256 of [recipeDigest, local]) {
    const approved = { ...sourceFields(a), recipeSha256 }
    const input = { approved, before: sourceSha256, after: sourceSha256, privateKey,
      ...(recipeSha256 === local ? {} : { tools, trust }) }
    const target = mkdtempSync(join(root, 'accepted-'))
    const { receipt } = collect({ ...input, directory: ordinary, target })
    assert.equal(verifyReceipt(receipt, trust).recipeSha256, recipeSha256)
    for (const [directory, failure] of [[badDex, /DEX/], [badAsset, /资产/]]) {
      const rejected = mkdtempSync(join(root, 'denied-'))
      assert.throws(() => collect({ ...input, directory, target: rejected }), failure)
      assert.ok(!existsSync(join(rejected, 'receipt.json')))
    }
  }
})

test('收集器从冻结 APK 核对资产、DEX 与回执，拒绝交换、重复和跨模式', { skip: !javaHome && !buildTools }, t => {
  const { root, a, b, raw, privateKey } = drill(t)
  const { trust, repair } = b
  const tools = { javaHome, buildTools }
  const directory = join(root, 'output')
  const target = join(root, 'handoff')
  mkdirSync(directory)
  mkdirSync(target)
  const apk = join(directory, 'app-updateTest-unsigned.apk')
  renameSync(synthetic(root, tools, trust, repair, raw), apk)
  const approved = sourceFields(b)
  const input = { directory, target, approved, before: b.sourceSha256, after: b.sourceSha256, privateKey, trust, tools, repair }
  const result = collect(input)
  const receipt = verifyReceipt(result.receipt, trust)
  assert.equal(receipt.recipeSha256, repairRecipeDigest(receipt, trust, repair))
  assert.ok(!Object.hasOwn(receipt, 'repair'))
  function checkFile(path, source, pins, role) {
    const data = readFileSync(path)
    verifyUnsigned(path, { ...source, unsignedBytes: data.length, unsignedSha256: sha256(data) }, pins, tools, role)
  }
  assert.throws(() => checkFile(apk, { ...approved, recipeSha256: recipeDigest }, trust), /计划资产/)
  assert.throws(() => checkFile(apk, { ...approved, recipeSha256: recipeDigest }, trust, repair), /配方摘要/)
  function addAsset(file, name, bytes) {
    writeFileSync(join(root, name), bytes)
    execFileSync(join(javaHome, 'bin/jar'), ['--update', '--file', file, '--no-manifest', '-C', root, name],
      { windowsHide: true })
  }
  const swapped = Buffer.from(raw.toString().replace('a'.repeat(32), 'c'.repeat(32)))
  addAsset(apk, 'assets/repair-plan.json', swapped)
  const rejected = join(root, 'rejected')
  mkdirSync(rejected)
  assert.throws(() => collect({ ...input, target: rejected }), /计划摘要/)
  assert.ok(!existsSync(join(rejected, 'receipt.json')))
  const changed = { ...repair, planSha256: sha256(swapped) }
  const reapproved = { ...approved, recipeSha256: repairRecipeDigest(approved, trust, changed) }
  assert.throws(() => checkFile(apk, reapproved, trust, changed), /DEX/)
  addAsset(apk, 'assets/repair-plan.jsom', raw)
  const duplicate = readFileSync(apk).toString('latin1').replaceAll('assets/repair-plan.jsom', 'assets/repair-plan.json')
  writeFileSync(apk, Buffer.from(duplicate, 'latin1'))
  assert.throws(() => probe(tools, 'unsigned', apk), /java 执行失败/)
  assert.throws(() => checkFile(apk, reapproved, trust, changed), /执行失败/)
  const other = join(root, 'original')
  mkdirSync(other)
  const original = synthetic(other, tools, a.trust, a.repair)
  checkFile(original, sourceFields(a), a.trust, a.repair)
  assert.throws(() => checkFile(original, { ...sourceFields(a), recipeSha256: recipeDigest }, a.trust), /DEX/)
  addAsset(original, 'assets/repair-plan.json', raw)
  assert.throws(() => checkFile(original, sourceFields(a), a.trust, a.repair), /计划资产/)
  const malformed = join(root, 'nonascii')
  mkdirSync(malformed)
  const wrong = synthetic(malformed, tools, a.trust, { ...a.repair, planSha256: '\\u4e2d' })
  assert.throws(() => checkFile(wrong, sourceFields(a), a.trust, a.repair), /java 执行失败/)
  const ordinary = join(root, 'ordinary')
  mkdirSync(ordinary)
  const current = synthetic(ordinary, tools, a.trust, { role: '', planSha256: null })
  checkFile(current, { ...sourceFields(a), recipeSha256: recipeDigest }, a.trust)
  assert.throws(() => checkFile(current, sourceFields(a), a.trust), /普通构建配方/)
  assert.throws(() => checkFile(current, sourceFields(a), a.trust, a.repair), /DEX/)
})
