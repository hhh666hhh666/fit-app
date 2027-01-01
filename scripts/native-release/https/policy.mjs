import { X509Certificate } from 'node:crypto'
import { isAbsolute, join } from 'node:path'
import { tool } from '../sign/io.mjs'
import { parseJson, requireThat, seconds, sha256, stringify } from '../sign/json.mjs'
import { parsePin } from '../sign/protocol.mjs'

const fields = ['schema', 'roundId', 'applicationId', 'apiOrigin', 'channel', 'caDer', 'leafDer',
  'caSha256', 'leafSha256', 'notBefore', 'notAfter']

function readCertificate(encoded, digest) {
  requireThat(typeof encoded === 'string' && encoded.length <= 5464, 'HTTPS 证书长度无效')
  const der = Buffer.from(encoded, 'base64')
  requireThat(der.length > 0 && der.length <= 4096 && der.toString('base64') === encoded
    && sha256(der) === digest, 'HTTPS 证书编码、长度或摘要不符')
  let cert
  try {
    cert = new X509Certificate(der)
  } catch {
    throw new Error('HTTPS 证书格式无效')
  }
  requireThat(cert.raw.equals(der), 'HTTPS 证书须为唯一 DER 原件')
  return cert
}

// Only cache immutable chain checks. An archival PKIX result must never satisfy a live server check.
const checked = new Set()
function checkChain(policy, javaHome, archiveAt) {
  requireThat(typeof javaHome === 'string' && isAbsolute(javaHome), 'HTTPS 验证需要受控 JDK 绝对目录')
  const archive = archiveAt !== undefined
  const id = JSON.stringify([archive, javaHome, policy.caSha256, policy.leafSha256])
  if (checked.has(id)) return
  try {
    const args = archive ? ['archive', String(archiveAt)] : []
    const result = tool({ javaHome }, 'java', ['--class-path', import.meta.dirname,
      join(import.meta.dirname, 'Certificates.java'), ...args], policy.caDer + '\n' + policy.leafDer)
    requireThat(result.trim() === 'OK', 'HTTPS 证书链无效')
  } catch {
    throw new Error('HTTPS 证书校验失败，请核实 JDK 和证书链')
  }
  if (checked.size >= 16) checked.delete(checked.values().next().value)
  checked.add(id)
}

function evaluateHttps(rawBytes, {
  roundId, apiOrigin, httpsSha256, manifestKeys = [], oldKeys = [], javaHome = process.env.JAVA_HOME,
}, at, inspectOnly) {
  requireThat(rawBytes instanceof Uint8Array && rawBytes.length > 0 && rawBytes.length <= 16 * 1024,
    'HTTPS 描述长度无效')
  const raw = Buffer.from(rawBytes)
  requireThat(sha256(raw) === httpsSha256, 'HTTPS 描述登记摘要不符')
  let policy
  try {
    policy = parseJson(raw)
  } catch {
    throw new Error('HTTPS 描述编码或字段无效')
  }
  requireThat(policy && Object.keys(policy).length === fields.length
    && Object.keys(policy).every((key, i) => key === fields[i])
    && Buffer.from(stringify(policy)).equals(raw), 'HTTPS 描述须按固定字段顺序和格式编码')
  const port = typeof apiOrigin === 'string' && /^https:\/\/127\.0\.0\.1:([1-9]\d{3,4})$/.exec(apiOrigin)
  requireThat(policy.schema === 1 && policy.applicationId === 'com.fitapp.nativeapp.updateTest'
    && policy.channel === 'stable' && typeof roundId === 'string' && /^[0-9a-f]{32}$/.test(roundId)
    && policy.roundId === roundId && policy.apiOrigin === apiOrigin
    && port && Number(port[1]) >= 1024 && Number(port[1]) <= 65535, 'HTTPS 轮次、应用、通道或源不符')
  const ca = readCertificate(policy.caDer, policy.caSha256)
  const leaf = readCertificate(policy.leafDer, policy.leafSha256)
  const { notBefore, notAfter } = policy
  const live = !inspectOnly && at === undefined
  const now = inspectOnly ? notBefore : live ? seconds() : at
  requireThat([notBefore, notAfter, now].every(Number.isSafeInteger) && notBefore > 0
    && ca.validFromDate.getTime() / 1000 <= now && now < ca.validToDate.getTime() / 1000
    && notBefore >= leaf.validFromDate.getTime() / 1000 && notAfter <= leaf.validToDate.getTime() / 1000
    && notBefore <= now && now < notAfter, 'HTTPS 授权期限无效')
  requireThat(Array.isArray(manifestKeys) && Array.isArray(oldKeys), 'HTTPS 签名公钥集合无效')
  for (const key of manifestKeys) {
    const { publicKey } = parsePin(key)
    requireThat(!ca.publicKey.equals(publicKey) && !leaf.publicKey.equals(publicKey), 'HTTPS 禁止复用签名公钥')
  }
  // The B repair plan contains only SHA-256 hashes of the retired SPKIs.
  if (oldKeys.length) {
    const spki = [ca, leaf].map(cert => sha256(cert.publicKey.export({ format: 'der', type: 'spki' })))
    for (const key of oldKeys) {
      requireThat(typeof key?.spkiSha256 === 'string' && /^[0-9a-f]{64}$/.test(key.spkiSha256)
        && !spki.includes(key.spkiSha256), 'HTTPS 退役公钥摘要无效或复用')
    }
  }
  checkChain(policy, javaHome, live ? undefined : now)
  if (live) {
    const end = seconds()
    requireThat(end >= now && end < notAfter, 'HTTPS 校验期间授权过期或时钟回退')
  }
  return policy
}

// Read-only archival inspection at the start of the grant. This cannot establish live authority.
export function inspectHttps(rawBytes, expected) {
  return evaluateHttps(rawBytes, expected, undefined, true)
}

// Only historical evidence checks may supply an explicit Unix second.
export function verifyHttps(rawBytes, expected, at) {
  return evaluateHttps(rawBytes, expected, at, false)
}
