import assert from 'node:assert/strict'
import { existsSync, mkdtempSync, readdirSync, realpathSync, rmSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import test from 'node:test'
import { readFile } from '../sign/io.mjs'
import { parseJson, sha256, stringify } from '../sign/json.mjs'
import { httpsApp, ordinaryApp, verifyManifest } from '../sign/protocol.mjs'
import { buildRound } from './bundles.mjs'
import { gradleFailure } from './gradle.mjs'
import { extractAndroid, extractBackend } from './source.mjs'

function temporary(t) {
  const root = mkdtempSync(join(realpathSync(tmpdir()), 'fit-single-build-'))
  t.after(() => rmSync(root, { recursive: true, maxRetries: 3 }))
  return root
}

const roundId = '1'.repeat(32)
function description(overrides = {}) {
  // Deliberately inert. Every negative case must stop before key generation or Gradle.
  const raw = Buffer.from(stringify({
    schema: 1, roundId, applicationId: httpsApp, apiOrigin: 'https://127.0.0.1:19443', channel: 'stable',
    caDer: '', leafDer: '', caSha256: '', leafSha256: '', notBefore: 1, notAfter: 2, ...overrides,
  }))
  return { raw, cert: Buffer.alloc(0), httpsSha256: sha256(raw) }
}

test('单机打包入口拒绝导入包、计划、私钥、工具参数和已用目录', async t => {
  const root = temporary(t), tools = { javaHome: root, buildTools: root }, tls = description()
  const options = { root, tools, tls, roundId }
  for (const change of [{ directory: root }, { plan: {} }, { tls: { ...tls, key: Buffer.alloc(0) } },
    { tools: { ...tools, command: 'ignored' } }, { tls: { ...tls, httpsSha256: sha256('other') } }]) {
    await assert.rejects(buildRound({ ...options, ...change }), /字段/)
  }
  assert.deepEqual(readdirSync(root), [])
  writeFileSync(join(root, 'app.apk'), 'old')
  await assert.rejects(buildRound(options), /空目录/)
  assert.deepEqual(readdirSync(root), ['app.apk'])
})

test('单机打包在调用工具前拒绝不同轮次、通道、应用和服务地址', async t => {
  const root = temporary(t), tools = { javaHome: root, buildTools: root }
  for (const point of [{ roundId: '2'.repeat(32) }, { channel: 'preview' }, { applicationId: ordinaryApp },
    { apiOrigin: 'https://127.0.0.1:18443' }, { apiOrigin: 'https://10.0.2.2:19443' }]) {
    await assert.rejects(buildRound({ root, roundId, tools, tls: description(point) }), /轮次|通道|应用标识|源不符/)
    assert.deepEqual(readdirSync(root), [])
  }
})

test('从本地提交读取独立构建输入，不带旧产物或本地设置，签前发现源码变化即停', t => {
  const job = temporary(t)
  const source = extractAndroid(job)
  source.check()
  assert.match(source.sourceCommit, /^[a-f0-9]{40}$/)
  assert.notEqual(source.sourceCommit, '0'.repeat(40))
  const android = join(job, 'android-native')
  for (const name of ['local.properties', '.gradle', 'app/build', 'build']) {
    assert.equal(existsSync(join(android, name)), false)
  }
  assert.throws(() => extractAndroid(job), /须为空/)
  writeFileSync(join(android, 'app/src/other.kt'), 'unexpected')
  assert.throws(source.check, /源码/)
})

test('SignedVectors 从临时 app 目录可读取整组签名样本，替换样本后停止构建', t => {
  const job = temporary(t)
  const source = extractAndroid(job)
  const vectors = join(job, 'android-native/app', '../../scripts/native-release/vectors')
  const sample = name => readFile(join(vectors, name))
  const trust = { ...parseJson(sample('meta.json')), manifestKeys: sample('keys.txt').toString().trim().split(',') }
  assert.equal(verifyManifest(sample('valid.json'), trust, trust.now).sequence, 5n)
  const invalid = readdirSync(vectors).filter(name => name.startsWith('invalid-'))
  assert.ok(invalid.length >= 15)
  for (const name of invalid) assert.throws(() => verifyManifest(sample(name), trust, trust.now))
  writeFileSync(join(vectors, 'valid.json'), sample(invalid[0]))
  assert.throws(source.check, /源码/)
})

test('Gradle 失败诊断只保留已知任务、错误类别和合理的单测计数', () => {
  const stdout = Buffer.from('> Task :app:testUpdateTestUnitTest FAILED\r\n/path/to/report\r\n')
  const stderr = Buffer.from('323 tests completed, 35 failed\r\nextra input\r\n')
  assert.equal(gradleFailure({ stdout, stderr }), ':app:testUpdateTestUnitTest 单测失败（完成 323，失败 35）')
  for (const bad of ['1 test completed, 2 failed', '1 test completed, 1 failed other', '123456 tests completed, 1 failed']) {
    assert.equal(gradleFailure({ stdout, stderr: bad }), ':app:testUpdateTestUnitTest 执行失败')
  }
  assert.equal(gradleFailure({ stdout: '> Task :app:other FAILED', stderr }), '执行失败')
  assert.equal(gradleFailure({ stderr: "Execution failed for task ':app:compileUpdateTestKotlin'.\nCompilation error details" }),
    ':app:compileUpdateTestKotlin 编译失败')
  assert.equal(gradleFailure({ stderr: 'No cached version of sample available for offline mode.' }), '离线依赖缺失')
  assert.equal(gradleFailure({ error: { code: 'ETIMEDOUT', message: 'details' } }), '执行超时')
  assert.equal(gradleFailure({ error: { code: 'ENOBUFS', message: 'details' } }), '输出超限')
  assert.equal(gradleFailure({ error: { code: 'ENOENT', path: '/path/to/java' } }), '进程启动失败')
  assert.equal(gradleFailure({ signal: 'SIGTERM' }), '进程中断')
})

test('后端只提取同一提交的构建源码和最小授权脚本，禁止沿用已有 JAR', t => {
  const job = temporary(t)
  const source = extractBackend(job)
  source.check()
  const backend = join(job, 'backend')
  assert.deepEqual(readdirSync(backend).sort(), ['pom.xml', 'src'])
  assert.deepEqual(readdirSync(join(backend, 'src/test/resources')), ['fit-service.sql'])
  writeFileSync(join(backend, 'src/test/resources/fit-service.sql'), 'changed')
  assert.throws(source.check, /源码/)
})
