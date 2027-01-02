import { createPrivateKey, randomBytes, X509Certificate } from 'node:crypto'
import { readdirSync, rmSync } from 'node:fs'
import { join } from 'node:path'
import { newPrivateDir, tool } from '../sign/io.mjs'
import { requireThat, sha256, stringify } from '../sign/json.mjs'
import { httpsApp } from '../sign/protocol.mjs'
import { verifyHttps } from './policy.mjs'

// Isolated tests only. The temporary CA never leaves its dedicated directory.
function generate(dir, { roundId, apiOrigin, alternate = false, javaHome = process.env.JAVA_HOME }, scenario) {
  requireThat(typeof alternate === 'boolean' && !(scenario && alternate), 'alternate 仅限 H03a')
  const wrongHostPair = scenario === 'wrongHostPair'
  const defect = wrongHostPair ? undefined : scenario
  requireThat(readdirSync(dir).length === 0, 'HTTPS 测试目录须为空')
  const temp = join(dir, 'h1')
  newPrivateDir(temp)
  const password = Buffer.from(randomBytes(32).toString('hex') + '\n')
  const confirm = Buffer.concat([password, password, Buffer.from('\n')])
  const tools = { javaHome }
  function keytool(file, alias, command, ...args) {
    return tool(tools, 'keytool', ['-J-Duser.timezone=UTC', command, '-alias', alias, '-storetype', 'PKCS12',
      '-keystore', file, ...args], command === '-genkeypair' ? confirm : password)
  }
  try {
    const root = join(temp, 'ca.p12')
    const ec = ['-keyalg', 'EC', '-groupname', 'secp256r1', '-sigalg', 'SHA256withECDSA']
    const days = defect === 'leafOutlivesRoot' ? '5' : '7'
    const past = defect === 'expired' ? ['-startdate', '-10d'] : []
    keytool(root, 'ca', '-genkeypair', ...ec, ...past, '-validity', days, '-dname', 'CN=fit-h1-root',
      '-ext', 'BC:critical=ca:true,pathlen:0', '-ext', 'KU:critical=keyCertSign')
    const ca = new X509Certificate(keytool(root, 'ca', '-exportcert', '-rfc'))
    const files = [join(temp, 'server.p12')]
    if (alternate || wrongHostPair) files.push(join(temp, 'alternate.p12'))
    // Give both hostname controls exactly the same interval as measured by keytool in UTC.
    const start = wrongHostPair || defect === 'expired'
      ? ['-startdate', ca.validFromDate.toISOString().slice(0, 19).replaceAll('-', '/').replace('T', ' ')]
      : []
    const eku = 'EKU=serverAuth' + (defect === 'extraUsage' ? ',clientAuth' : '')
    const leaves = files.map((file, i) => {
      const wrongHost = defect === 'wrongHost' || (wrongHostPair && i === 1)
      const san = 'SAN=ip:' + (wrongHost ? '127.0.0.2' : '127.0.0.1') + (defect === 'extraName' ? ',dns:localhost' : '')
      keytool(file, 'leaf', '-genkeypair', ...ec, '-validity', '6', '-dname', 'CN=127.0.0.1')
      keytool(file, 'leaf', '-certreq', '-file', file + '.csr')
      return new X509Certificate(keytool(root, 'ca', '-gencert', '-rfc', '-infile', file + '.csr',
        ...start, '-validity', '6', '-sigalg', 'SHA256withECDSA', '-ext', 'BC:critical=ca:false',
        '-ext', 'KU:critical=digitalSignature', '-ext', eku, '-ext', san))
    })
    const rawFor = leaf => Buffer.from(stringify({
      schema: 1, roundId, applicationId: httpsApp, apiOrigin, channel: 'stable',
      caDer: ca.raw.toString('base64'), leafDer: leaf.raw.toString('base64'),
      caSha256: sha256(ca.raw), leafSha256: sha256(leaf.raw),
      notBefore: leaf.validFromDate.getTime() / 1000, notAfter: leaf.validToDate.getTime() / 1000,
    }))
    const raw = rawFor(leaves[0])
    if (defect && defect !== 'wrongHost') return raw
    if (!defect) {
      for (const leaf of wrongHostPair ? [leaves[0]] : leaves) {
        const bytes = rawFor(leaf)
        verifyHttps(bytes, { roundId, apiOrigin, httpsSha256: sha256(bytes), javaHome })
      }
    }
    const keys = tool(tools, 'java', ['--class-path', import.meta.dirname, join(import.meta.dirname, 'FixtureKey.java'),
      ...files], password).trim().split(/\r?\n/)
    const servers = leaves.map((leaf, i) => {
      const key = createPrivateKey({ key: Buffer.from(keys[i], 'base64'), format: 'der', type: 'pkcs8' })
      requireThat(leaf.checkPrivateKey(key), '合成服务证书与密钥不匹配')
      return { cert: Buffer.from(leaf.toString()), key: Buffer.from(key.export({ type: 'pkcs8', format: 'pem' })) }
    })
    if (wrongHostPair) servers[1].raw = rawFor(leaves[1])
    return { raw, httpsSha256: sha256(raw), ...servers[0], ...(servers[1] ? { alternate: servers[1] } : {}) }
  } finally {
    password.fill(0)
    confirm.fill(0)
    rmSync(temp, { recursive: true, force: true })
  }
}

// RFC 0010 never accepts an endpoint override, a negative vector or a second leaf.
export const createSingleLeaf = (dir, roundId, javaHome) =>
  generate(dir, { roundId, javaHome, apiOrigin: 'https://127.0.0.1:19443' })

export const createHttpsFixture = (dir, options) => generate(dir, options)

// H03 requires a separate, deliberately invalid server. Never sign it with the H03a root.
export const createWrongHostFixture = (dir, options) => generate(dir, options, 'wrongHost')

// Isolated H1 hostname handshake control only. Never use this pair for delivery or the H03a pin test.
export const createWrongHostPair = (dir, options) => generate(dir, options, 'wrongHostPair')

// Signed negative vectors are public only. Each invocation uses exactly one fresh CA and one leaf.
export function createRejectedDescription(dir, options, defect) {
  requireThat(['extraName', 'extraUsage', 'leafOutlivesRoot', 'expired'].includes(defect), '未知 HTTPS 负例')
  return generate(dir, options, defect)
}
