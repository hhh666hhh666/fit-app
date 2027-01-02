import assert from 'node:assert/strict'
import { createPrivateKey, randomBytes, X509Certificate } from 'node:crypto'
import { mkdtempSync, readdirSync, rmdirSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { before, test } from 'node:test'
import { tool } from '../sign/io.mjs'
import { sha256 } from '../sign/json.mjs'
import { createHttpsFixture, createRejectedDescription, createWrongHostFixture, createWrongHostPair } from './fixture.mjs'
import { inspectHttps, verifyHttps } from './policy.mjs'

const target = { roundId: randomBytes(16).toString('hex'), apiOrigin: 'https://127.0.0.1:18443' }
const bytes = value => Buffer.from(JSON.stringify(value))
const cert = encoded => new X509Certificate(Buffer.from(encoded, 'base64'))
const check = (raw, changes, now) => verifyHttps(raw, { ...target, httpsSha256: sha256(raw), ...changes }, now)

function fresh(run) {
  const dir = mkdtempSync(join(tmpdir(), 'fit h1 cert-'))
  try {
    return run(dir)
  } finally {
    assert.deepEqual(readdirSync(dir), [])
    rmdirSync(dir)
  }
}

let raw, policy
before(() => {
  const server = fresh(dir => createHttpsFixture(dir, target))
  assert.ok(!Object.hasOwn(server, 'alternate') && server.httpsSha256 === sha256(server.raw))
  raw = server.raw
  policy = JSON.parse(raw)
  const leaf = new X509Certificate(server.cert)
  assert.ok(leaf.checkPrivateKey(createPrivateKey(server.key)))
  assert.equal(sha256(leaf.raw), policy.leafSha256)
  server.key.fill(0)
})

test('H01 逐字节绑定唯一描述、应用、轮次与规范源', () => {
  assert.equal(policy.applicationId, 'com.fitapp.nativeapp.repair9.updateTest')
  assert.ok(bytes(check(structuredClone(raw))).equals(raw))
  for (const applicationId of ['com.fitapp.nativeapp.updateTest', 'com.fitapp.nativeapp.d48.updateTest',
    'com.fitapp.nativeapp.repair90.updateTest', 'com.fitapp.nativeapp']) {
    const changed = bytes({ ...policy, applicationId })
    const expected = { ...target, httpsSha256: sha256(changed) }
    assert.throws(() => verifyHttps(changed, expected), /应用标识/)
    assert.throws(() => inspectHttps(changed, expected), /应用标识/)
  }
  for (const change of [
    { schema: 2 }, { roundId: '0'.repeat(32) },
    { channel: 'dev' }, { caSha256: policy.leafSha256 }, { leafSha256: policy.caSha256 },
    { unknown: null }, { notAfter: undefined }, { notBefore: String(policy.notBefore) },
  ]) assert.throws(() => check(bytes({ ...policy, ...change })))
  for (const value of [
    raw.toString() + '\n', ' ' + raw, '\ufeff' + raw, raw + '{}', '{"schema":1,' + raw.subarray(1),
    raw.toString().replace('schema', 'sch\\u0065ma'), raw.toString().replace(':1,', ':1.0,'),
    JSON.stringify(Object.fromEntries(Object.entries(policy).reverse())),
    Buffer.alloc(16 * 1024 + 1), Buffer.from([0xfe]), Buffer.alloc(0),
  ]) assert.throws(() => check(Buffer.from(value)))
  assert.throws(() => check(raw, { httpsSha256: sha256('other') }), /摘要/)
  assert.throws(() => check(raw, { apiOrigin: 'https://127.0.0.1:18444' }), /源/)
  for (const roundId of ['A'.repeat(32), 'f'.repeat(31), null]) {
    assert.throws(() => check(bytes({ ...policy, roundId }), { roundId }), /轮次/)
  }
  for (const apiOrigin of ['http://127.0.0.1:1024', 'https://localhost:1024', 'https://10.0.2.2:1024',
    'https://127.0.0.1:1023', 'https://127.0.0.1:01024', 'https://127.0.0.1:65536', target.apiOrigin + '/',
    target.apiOrigin + '#', target.apiOrigin + '@localhost', target.apiOrigin + '?']) {
    assert.throws(() => check(bytes({ ...policy, apiOrigin }), { apiOrigin }), /源/)
  }
  for (const apiOrigin of ['https://127.0.0.1:1024', 'https://127.0.0.1:65535']) {
    assert.equal(check(bytes({ ...policy, apiOrigin }), { apiOrigin }).apiOrigin, apiOrigin)
  }
})

test('H03 每次核对时间、签名公钥与独立工具目录，缓存不延长授权', () => {
  const start = policy.notBefore + 5
  const scoped = bytes({ ...policy, notBefore: start, notAfter: start + 2 })
  assert.equal(check(scoped, {}, start).notAfter, start + 2)
  assert.equal(check(scoped, {}, start + 1).notBefore, start)
  for (const now of [start - 1, start + 2, NaN, start + 0.5]) assert.throws(() => check(scoped, {}, now), /期限/)
  for (const change of [{ notBefore: policy.notBefore - 1 }, { notAfter: policy.notAfter + 1 }]) {
    assert.throws(() => check(bytes({ ...policy, ...change })), /期限/)
  }
  for (const der of [policy.caDer, policy.leafDer]) {
    const spki = cert(der).publicKey.export({ format: 'der', type: 'spki' })
    assert.throws(() => check(raw, { manifestKeys: ['sign:' + spki.toString('base64')] }), /复用/)
    assert.throws(() => check(raw, { oldKeys: [{ keyId: 'old', spkiSha256: sha256(spki) }] }), /退役公钥/)
  }
  assert.throws(() => check(raw, { oldKeys: [{}] }), /退役公钥/)
  assert.equal(check(raw, { oldKeys: [{ keyId: 'old', spkiSha256: sha256('old') }] }).roundId, target.roundId)
  assert.throws(() => check(raw, { javaHome: '.' }), /绝对目录/)
  fresh(dir => {
    assert.throws(() => check(raw, { javaHome: dir }), /JDK/)
    assert.throws(() => createHttpsFixture(dir, { ...target, javaHome: dir }), /^Error: keytool 执行失败$/)
  })
  const malformed = Buffer.from('{"secret":invalid-private-text}')
  assert.throws(() => check(malformed), /^Error: HTTPS 描述编码或字段无效$/)
})

test('H03 过期证书可复核历史，不能用于当前授权或实时构建', () => {
  const past = fresh(dir => createRejectedDescription(dir, target, 'expired'))
  const expected = { ...target, httpsSha256: sha256(past) }
  const { caDer, leafDer, notBefore, notAfter } = JSON.parse(past)
  assert.ok(cert(caDer).validToDate.getTime() < Date.now())
  assert.ok(cert(leafDer).validToDate.getTime() < Date.now())
  assert.throws(() => verifyHttps(past, expected), /期限/)
  assert.equal(inspectHttps(past, expected).notBefore, notBefore)
  assert.equal(verifyHttps(past, expected, notAfter - 1).notAfter, notAfter)
  assert.throws(() => verifyHttps(past, expected, notBefore - 1), /期限/)
  assert.throws(() => verifyHttps(past, expected, notAfter), /期限/)
  assert.throws(() => inspectHttps(past, { ...expected, httpsSha256: sha256('swapped') }), /摘要/)
  assert.throws(() => verifyHttps(past, expected), /期限/)
  // Exercise the same two-line invocation as Gradle, without the archival arguments.
  const invoke = (...args) => tool({ javaHome: process.env.JAVA_HOME }, 'java',
    ['--class-path', import.meta.dirname, join(import.meta.dirname, 'Certificates.java'), ...args], caDer + '\n' + leafDer)
  assert.throws(() => invoke(), /java 执行失败/)
  assert.throws(() => invoke('archive', String(notBefore - 1)), /java 执行失败/)
})

test('H03 拒绝证书非标准编码、超限、串联、尾随字节和坏签名，即使重算全部摘要', () => {
  for (const kind of ['ca', 'leaf']) {
    const der = Buffer.from(policy[kind + 'Der'], 'base64')
    const corrupt = Buffer.from(der)
    corrupt[corrupt.length - 1] ^= 1
    for (const sample of [Buffer.alloc(4097), Buffer.concat([der, der]), Buffer.concat([der, Buffer.of(0)]), corrupt]) {
      const changed = { ...policy, [kind + 'Der']: sample.toString('base64'), [kind + 'Sha256']: sha256(sample) }
      assert.throws(() => check(bytes(changed)), /HTTPS 证书/)
    }
    assert.throws(() => check(bytes({ ...policy, [kind + 'Der']: der.toString('base64') + '\n' })), /编码/)
  }
})

test('H03a 两叶签验都成功，但原登记只接受第一份证书', () => {
  const server = fresh(dir => createHttpsFixture(dir, { ...target, alternate: true }))
  const first = check(server.raw)
  const second = new X509Certificate(server.alternate.cert)
  assert.ok(second.checkPrivateKey(createPrivateKey(server.alternate.key)))
  assert.ok(!second.publicKey.equals(cert(first.leafDer).publicKey))
  const swapped = bytes({ ...first, leafDer: second.raw.toString('base64'), leafSha256: sha256(second.raw),
    notBefore: second.validFromDate.getTime() / 1000, notAfter: second.validToDate.getTime() / 1000 })
  assert.equal(check(swapped).caSha256, first.caSha256)
  assert.throws(() => check(swapped, { httpsSha256: server.httpsSha256 }), /摘要/)
  server.key.fill(0)
  server.alternate.key.fill(0)
})

test('H03 握手对照使用同根同期限的正确 IP 与错误 IP，错误叶不能替代批准描述', () => {
  const server = fresh(dir => createWrongHostPair(dir, target))
  try {
    const first = check(server.raw)
    const other = JSON.parse(server.alternate.raw)
    const a = cert(first.leafDer), b = cert(other.leafDer)
    assert.equal(first.caSha256, other.caSha256)
    assert.equal(first.notBefore, other.notBefore)
    assert.equal(first.notAfter, other.notAfter)
    assert.ok(!a.publicKey.equals(b.publicKey) && b.verify(cert(first.caDer).publicKey))
    assert.equal(a.subjectAltName, 'IP Address:127.0.0.1')
    assert.equal(b.subjectAltName, 'IP Address:127.0.0.2')
    assert.equal(sha256(new X509Certificate(server.alternate.cert).raw), other.leafSha256)
    assert.throws(() => check(server.alternate.raw), /证书校验失败/)
    assert.throws(() => inspectHttps(server.alternate.raw,
      { ...target, httpsSha256: sha256(server.alternate.raw) }), /证书校验失败/)
  } finally {
    server.key.fill(0)
    server.alternate.key.fill(0)
  }
})

test('H03 一根一叶错误 IP 和不同根均停在证书校验', () => {
  const server = fresh(dir => createWrongHostFixture(dir, target))
  const wrong = JSON.parse(server.raw)
  assert.ok(cert(wrong.leafDer).verify(cert(wrong.caDer).publicKey))
  assert.equal(cert(wrong.leafDer).checkIP('127.0.0.2'), '127.0.0.2')
  assert.throws(() => check(server.raw), /证书校验失败/)
  assert.throws(() => check(bytes({ ...policy, caDer: wrong.caDer, caSha256: wrong.caSha256 })), /证书校验失败/)
  fresh(dir => assert.throws(() => createWrongHostFixture(dir, { ...target, alternate: true }), /H03a/))
  server.key.fill(0)
})

for (const defect of ['extraName', 'extraUsage', 'leafOutlivesRoot']) {
  test('H03 独立签发的证书必须满足用途、唯一身份和有效期约束 ' + defect, () => {
    const sample = fresh(dir => createRejectedDescription(dir, target, defect))
    const { caDer, leafDer } = JSON.parse(sample)
    const ca = cert(caDer), leaf = cert(leafDer)
    assert.ok(leaf.verify(ca.publicKey))
    assert.equal(leaf.checkIP('127.0.0.1'), '127.0.0.1')
    if (defect === 'extraName') assert.equal(leaf.checkHost('localhost'), 'localhost')
    if (defect === 'extraUsage') assert.ok(leaf.keyUsage.includes('1.3.6.1.5.5.7.3.2'))
    if (defect === 'leafOutlivesRoot') assert.ok(leaf.validToDate > ca.validToDate)
    assert.throws(() => check(sample), /证书校验失败/)
  })
}
