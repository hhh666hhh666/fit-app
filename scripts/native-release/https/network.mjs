// Standalone H1 JVM test. No APK build, delivery authority or system trust changes.
import assert from 'node:assert/strict'
import { spawn } from 'node:child_process'
import { randomBytes, X509Certificate } from 'node:crypto'
import { once } from 'node:events'
import { mkdtempSync, readFileSync, rmSync } from 'node:fs'
import { createServer } from 'node:https'
import { tmpdir } from 'node:os'
import { join, resolve } from 'node:path'
import { saveNew } from '../sign/io.mjs'
import { sha256 } from '../sign/json.mjs'
import { createHttpsFixture, createWrongHostPair } from './fixture.mjs'

const host = '127.0.0.1'
const login = '/api/auth/login', manifest = '/api/native-updates/stable', apk = manifest + '/5/apk'
const routes = new Set([login, manifest, apk, '/redirect', '/redirect-port', '/warm', '/stream', '/retry',
  '/write', '/partial'])
const android = resolve(import.meta.dirname, '../../../android-native')
const directory = mkdtempSync(join(tmpdir(), 'fit-h1-public-'))
const servers = []

function issue(apiOrigin, name) {
  const work = mkdtempSync(join(tmpdir(), 'fit-h1-issuer-'))
  try {
    const options = { roundId: randomBytes(16).toString('hex'), apiOrigin }
    if (name === 'hostname') return createWrongHostPair(work, options)
    return createHttpsFixture(work, { ...options, alternate: name === 'twins' })
  } finally {
    rmSync(work, { recursive: true, force: true, maxRetries: 3 })
  }
}

// Keep only the known route, connection number and leaf fingerprint. Never print headers or bodies.
async function listen(name, redirect) {
  const requests = [], leaves = [], sockets = new WeakMap()
  let attempts = 0, resets = 0, partial = 0
  const server = createServer()
  servers.push(server)
  server.listen(0, host)
  await once(server, 'listening')
  const origin = 'https://' + host + ':' + server.address().port
  const fixture = issue(origin, name)
  const policy = JSON.parse(fixture.raw)
  if (name === 'hostname') {
    const leaf = new X509Certificate(fixture.alternate.cert)
    const ca = new X509Certificate(Buffer.from(policy.caDer, 'base64'))
    assert(leaf.verify(ca.publicKey))
    assert.equal(leaf.checkIP(host), undefined)
    assert.equal(leaf.checkIP('127.0.0.2'), '127.0.0.2')
    saveNew(join(directory, 'wrong-host.json'), fixture.alternate.raw)
  }
  // Force H04 to cross the authorization deadline while both certificates are still valid.
  if (name === 'main' || name === 'writes') policy.notAfter -= 3600
  saveNew(join(directory, name + '.json'), JSON.stringify(policy))
  function install({ cert, key }) {
    try { server.setSecureContext({ cert, key }) } finally { key.fill(0) }
  }
  install(fixture)
  server.on('connection', () => { attempts++ })
  server.on('tlsClientError', error => {
    // A peer can reject the SAN and immediately reset before Node announces secureConnection.
    if (name === 'hostname' && requests.length === 2 && error.code === 'ECONNRESET') resets++
  })
  server.on('secureConnection', socket => {
    leaves.push(sha256(socket.getCertificate().raw))
    sockets.set(socket, leaves.length)
  })
  let valid = true
  server.on('request', (request, response) => {
    const path = routes.has(request.url) ? request.url : 'unexpected'
    requests.push([request.method, path, sockets.get(request.socket)])
    valid &&= request.headers.authorization?.startsWith('Bearer ')
    let size = 0
    request.on('data', data => {
      size += data.length
      if (path === '/partial') {
        valid &&= size === 1
        // The client advances its clock only once the server actually has the first byte.
        if (size === 1) saveNew(join(directory, 'byte-' + ++partial), '1')
      }
    })
    request.on('end', () => {
      valid &&= path !== '/partial' && size === (request.method === 'POST' ? 2 : 0)
      if (fixture.alternate && requests.length === 2) install(fixture.alternate)
      if (path === '/retry') return response.writeHead(503, { 'Retry-After': '0' }).end()
      if (path.startsWith('/redirect')) {
        const prefix = path === '/redirect-port' ? redirect : ''
        return response.writeHead(302, { Location: prefix + '/forbidden' }).end()
      }
      if (path === apk) {
        response.setHeader('Content-Type', 'application/vnd.android.package-archive')
        return response.end('H1')
      }
      response.setHeader('Content-Type', 'application/json')
      response.end('{"code":0}')
    })
  })
  return {
    origin, policy,
    verify(expected, connections, failures = 0) {
      assert(valid, name + ' 合成请求头或正文长度不符')
      assert.equal(partial, name === 'writes' ? 2 : 0, name + ' 已接收首块次数不符')
      assert.deepEqual(requests, expected, name + ' HTTP 请求或连接复用不符')
      assert.equal(attempts, connections + failures, name + ' 连接尝试数不符')
      const hashes = Array(connections - resets).fill(policy.leafSha256)
      if (fixture.alternate) {
        const next = sha256(new X509Certificate(fixture.alternate.cert).raw)
        assert.notEqual(next, policy.leafSha256)
        hashes.fill(next, 2)
      }
      assert.deepEqual(leaves, hashes, name + ' TLS 握手或实际叶证书不符')
    },
  }
}

async function exerciseClients() {
  const trust = join(directory, 'test.properties')
  const load = file => readFileSync(join(import.meta.dirname, '../vectors', file), 'utf8').trim()
  const { apiOrigin, signerSha256, trustEpoch } = JSON.parse(load('meta.json'))
  saveNew(trust, 'apiOrigin=' + apiOrigin + '\nsignerSha256=' + signerSha256 +
    '\nmanifestKeys=' + load('keys.txt') + '\ntrustEpoch=' + trustEpoch + '\n')
  const command = ['-classpath', 'gradle/wrapper/gradle-wrapper.jar', 'org.gradle.wrapper.GradleWrapperMain',
    '--offline', '--no-daemon', '--no-build-cache', '--no-configuration-cache', '--max-workers=2',
    '-Pkotlin.compiler.execution.strategy=in-process',
    '-Dorg.gradle.jvmargs=-Xmx1900m -XX:MaxMetaspaceSize=640m -Dfile.encoding=UTF-8',
    '-PupdateTestTrust=' + trust, '-PhttpsInterop=' + directory, ':app:verifyIsolatedHttps']
  const child = spawn(join(process.env.JAVA_HOME, 'bin/java'), command,
    { cwd: android, windowsHide: true, stdio: 'inherit' })
  const [code] = await once(child, 'close')
  assert.equal(code, 0, 'JVM 隔离客户端验证失败')
}

try {
  const other = await listen('other')
  const main = await listen('main', other.origin)
  const twins = await listen('twins')
  const hostname = await listen('hostname')
  const writes = await listen('writes')
  assert.notEqual(hostname.policy.caSha256, twins.policy.caSha256)
  saveNew(join(directory, 'wrong-chain.json'), JSON.stringify({ ...main.policy, apiOrigin: other.origin }))
  await exerciseClients()

  const controls = [['POST', login, 1], ['GET', manifest, 2]]
  other.verify(controls, 2, 2)
  hostname.verify(controls, 4)
  twins.verify(controls, 6)
  // Per client: complete, expired before byte one, expired after byte one, buffered expiry and close.
  writes.verify([['POST', '/write', 1], ['POST', '/partial', 3],
    ['POST', '/write', 6], ['POST', '/partial', 8]], 10)
  const expected = [controls[0], controls[0], controls[1], ['GET', apk, 2]]
  let connection = 2
  for (const method of ['POST', 'GET']) {
    // Both redirects stop here. Expiry and close each leave only the warm-up on the wire.
    expected.push([method, '/redirect', ++connection], [method, '/redirect-port', connection],
      [method, '/warm', ++connection], [method, '/stream', ++connection],
      [method, '/warm', ++connection], [method, '/stream', ++connection],
      [method, '/retry', ++connection], [method, '/warm', ++connection], [method, '/retry', connection])
  }
  main.verify(expected, connection)
  console.log('H1 JVM 合成回环。业务与更新均复用 TLS，拒绝时零 HTTP，关闭后不能取流，4 次 503 调用各只发送一次。')
  console.log('H04 两客户端在途写入。完整对照各 2 字节，首块后过期各 1 字节，其他中止情形零字节。')
  console.log('H03 独立合成主机名测试。合法 IP 2 次 HTTP，换同根错误 IP 后 2 次主机名拒绝，零 HTTP。无交付资格。')
  console.log('H03a 独立合成双叶。第一叶 2 次 HTTP，第二叶 2 次 TLS 对照和 2 次叶摘要拒绝，零 HTTP。无交付资格。')
} finally {
  for (const server of servers) {
    server.close()
    server.closeAllConnections()
  }
  rmSync(directory, { recursive: true, force: true, maxRetries: 3 })
}
