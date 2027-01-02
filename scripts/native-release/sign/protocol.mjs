import { createPublicKey, sign, verify } from 'node:crypto'
import { checkFields, parseJson, requireThat, seconds, stringify } from './json.mjs'

export { parseJson, sha256, stringify } from './json.mjs'

const maxEnvelope = 32 * 1024
const exact = expected => actual => actual === expected
const matches = pattern => s => typeof s === 'string' && pattern.test(s)
const integer = (min = 1, max = Number.MAX_SAFE_INTEGER) => n => Number.isSafeInteger(n) && n >= min && n <= max
const nullable = test => v => v === null || test(v)
const int64 = min => n => typeof n === 'bigint' && n >= min && n <= 9223372036854775807n
const keyId = matches(/^[a-zA-Z0-9_-]{1,32}$/)
const id = matches(/^[0-9a-f]{32}$/)
const hash = matches(/^[0-9a-f]{64}$/)
const bytes = integer(1, 268435456)
const sourceCommit = matches(/^[0-9a-f]{40}$/)
const versionCode = integer(1, 2100000000)
const versionName = matches(/^(?:0|[1-9]\d*)\.(?:0|[1-9]\d*)\.(?:0|[1-9]\d*)$/)
const sequence = int64(1n)
const trustEpoch = integer(1, 2147483647)
const notes = s => typeof s === 'string' && !!s.trim() && [...s].length <= 2000
  && !/[\x00-\x08\x0b\x0c\x0e-\x1f\x7f-\x9f<>]|[a-z][a-z0-9+.-]*:\/\/|\b(?:mailto|javascript|data|intent|tel):|\[[^\]]*\]\(/i.test(s)

export function isolatedOrigin(origin) {
  if (origin === 'https://updates.test.invalid') return true
  const port = typeof origin === 'string' && /^https:\/\/(?:127\.0\.0\.1|10\.0\.2\.2):([1-9]\d{3,4})$/.exec(origin)
  return !!port && integer(1024, 65535)(Number(port[1]))
}

const header = { schema: exact(1), keyId }
export const ordinaryApp = 'com.fitapp.nativeapp.updateTest'
export const httpsApp = 'com.fitapp.nativeapp.repair9.updateTest'
const app = { applicationId: id => id === ordinaryApp || id === httpsApp, apiOrigin: isolatedOrigin }

// Only the caller with an independent recipe or registration can select a mode.
// A loopback origin alone is also valid in the original rehearsal.
export function checkAppMode({ applicationId, apiOrigin }, https) {
  requireThat(typeof https === 'boolean' && applicationId === (https ? httpsApp : ordinaryApp),
    '演练模式与应用标识不符')
  requireThat(isolatedOrigin(apiOrigin) && (!https || apiOrigin.startsWith('https://127.0.0.1:')),
    '演练应用与隔离源不符')
}

const target = { ...app, channel: exact('stable') }
const build = { sourceCommit, signerSha256: hash, versionName, versionCode, trustEpoch }
const apk = { ...build, sequence, apkBytes: bytes, apkSha256: hash }
const issued = { issuedAt: integer(), expiresAt: integer() }
const manifest = {
  ...header, ...target, ...apk, minSdk: exact(26), notes, ...issued,
}
const receipt = {
  ...header, ...app, ...build, minSdk: exact(26), notes, taskId: id, approvalId: id,
  sourceSha256: hash, recipeSha256: hash, environmentSha256: hash, dependenciesSha256: hash,
  ciRun: matches(/^[1-9]\d*$/), unsignedBytes: bytes, unsignedSha256: hash, issuedAt: integer(),
}
const candidate = { ...header, jobId: id, manifestSha256: hash, receiptSha256: hash }
const signing = {
  ...header, ...target, ...build, ...issued, action: v => v === 'sign' || v === 'renew',
  environment: exact('isolated'), approvalId: id, jobId: id, receiptSha256: hash,
  sequence, manifestKeyId: keyId,
}
const approval = {
  ...header, ...target, ...issued, environment: exact('isolated'), instanceId: id, authEpoch: id,
  audienceId: id, audienceSha256: hash, previousSequence: nullable(sequence),
  previousManifestSha256: nullable(hash), generation: integer(), challenge: id, approvalId: id,
  highestSequence: int64(0n), highestVersionCode: integer(0, 2100000000), disabledSha256: hash,
}

export function parsePin(pin) {
  requireThat(typeof pin === 'string', '缺少固定公钥')
  const [id, b64, ...extra] = pin.split(':')
  requireThat(!extra.length && keyId(id) && b64?.length === 124, '公钥格式无效')
  const der = Buffer.from(b64, 'base64')
  const publicKey = createPublicKey({ key: der, format: 'der', type: 'spki' })
  requireThat(publicKey.asymmetricKeyType === 'ec' && publicKey.asymmetricKeyDetails.namedCurve === 'prime256v1'
    && publicKey.export({ type: 'spki', format: 'der' }).toString('base64') === b64, '公钥须为 P-256 SPKI')
  return { id, publicKey, b64 }
}

export function checkTrust(trust) {
  requireThat(Array.isArray(trust.manifestKeys) && trust.manifestKeys.length >= 1, '缺少清单公钥')
  const pins = [...trust.manifestKeys, trust.approvalKey, trust.receiptKey, trust.signingApprovalKey]
    .filter(pin => pin !== undefined).map(parsePin)
  requireThat(new Set(pins.map(p => p.id)).size === pins.length
    && new Set(pins.map(p => p.b64)).size === pins.length, '不同用途禁止复用公钥或编号')
  checkFields({ applicationId: trust.applicationId, apiOrigin: trust.apiOrigin,
    trustEpoch: trust.trustEpoch, signerSha256: trust.signerSha256 }, { ...app, trustEpoch, signerSha256: hash })
  if (trust.applicationId === httpsApp) checkAppMode(trust, true)
}

function live(p, now, length) {
  requireThat(integer()(now) && p.issuedAt <= now + (length === 600 ? 0 : 300)
    && p.expiresAt > now && p.expiresAt > p.issuedAt && p.expiresAt - p.issuedAt <= length, '签发时间或期限无效')
}

function check(p, kind, now) {
  if (kind === 'source') {
    checkFields(p, receipt)
    requireThat(integer()(now) && p.issuedAt <= now + 300, '来源签发时间无效')
  } else if (kind === 'candidate') {
    checkFields(p, candidate)
  } else if (kind === 'update') {
    checkFields(p, manifest)
    live(p, now, 180 * 86400)
  } else {
    if (kind === 'sign' || kind === 'renew') {
      checkFields(p, kind === 'sign' ? signing : { ...signing, previousManifestSha256: hash })
    } else {
      const fields = ['activate', 'reject'].includes(kind)
        ? { ...approval, ...apk, jobId: id, manifestSha256: hash } : approval
      checkFields(p, { ...fields, action: exact(kind) })
      requireThat((p.previousSequence === null) === (p.previousManifestSha256 === null)
        && (p.previousSequence === null || p.previousSequence <= p.highestSequence), '前任不匹配')
    }
    requireThat(kind === p.action, '批准用途不匹配')
    live(p, now, 600)
  }
  if (p.applicationId === httpsApp) checkAppMode(p, true)
}

function base64url(value) {
  const bytes = Buffer.from(value, 'base64url')
  requireThat(bytes.toString('base64url') === value, 'Base64URL 编码无效')
  return bytes
}

const input = (kind, payload) => Buffer.concat([Buffer.from('fit-native-' + kind + '-v1\0', 'ascii'), payload])

function seal(kind, body, privateKey, now = seconds()) {
  const payload = Buffer.from(stringify(body))
  requireThat(payload.length <= maxEnvelope, '载荷过大')
  check(parseJson(payload), kind, now)
  requireThat(privateKey.type === 'private' && privateKey.asymmetricKeyType === 'ec'
    && privateKey.asymmetricKeyDetails.namedCurve === 'prime256v1', '签名钥须为 P-256')
  const signature = sign('sha256', input(kind, payload), privateKey)
  const raw = stringify({ keyId: body.keyId, payload: payload.toString('base64url'), signature: signature.toString('base64url') })
  requireThat(Buffer.byteLength(raw) <= maxEnvelope, '信封过大')
  return raw
}

function open(kind, raw, trust, pins, now = seconds()) {
  requireThat(Buffer.byteLength(raw) <= maxEnvelope, '信封过大')
  checkTrust(trust)
  const envelope = parseJson(raw)
  const encoded = matches(/^[a-zA-Z0-9_-]+$/)
  checkFields(envelope, { keyId, payload: encoded, signature: encoded })
  const pin = pins.map(parsePin).find(p => p.id === envelope.keyId)
  requireThat(pin, '未知公钥')
  const payload = base64url(envelope.payload)
  const signature = base64url(envelope.signature)
  requireThat(signature.length <= 72 && verify('sha256', input(kind, payload), pin.publicKey, signature), '签名无效')
  const p = parseJson(payload)
  check(p, kind, now)
  requireThat(p.keyId === envelope.keyId, '公钥编号不匹配')
  for (const field of ['applicationId', 'apiOrigin', 'trustEpoch', 'signerSha256']) {
    if (Object.hasOwn(p, field)) requireThat(p[field] === trust[field], '目标不匹配 ' + field)
  }
  return p
}

function releaseAction(action) {
  requireThat(['activate', 'reject', 'withdraw', 'resume', 'resume-empty', 'audience'].includes(action), '未知放行动作')
  return action
}

function buildAction(action) {
  requireThat(['sign', 'renew'].includes(action), '未知签包动作')
  return action
}

export const signApproval = (body, key, now) => seal(releaseAction(body.action), body, key, now)
export const verifyApproval = (raw, trust, action, now) => open(releaseAction(action), raw, trust, [trust.approvalKey], now)
export const signBuildApproval = (body, key, now) => seal(buildAction(body.action), body, key, now)
export const verifyBuildApproval = (raw, trust, action, now) => open(buildAction(action), raw, trust, [trust.signingApprovalKey], now)
export const signManifest = (body, key, now) => seal('update', body, key, now)
export const verifyManifest = (raw, trust, now) => open('update', raw, trust, trust.manifestKeys, now)
export const signCandidate = (body, key) => seal('candidate', body, key)
export const verifyCandidate = (raw, trust) => open('candidate', raw, trust, trust.manifestKeys)
export const signReceipt = (body, key, now) => seal('source', body, key, now)
export const verifyReceipt = (raw, trust, now) => open('source', raw, trust, [trust.receiptKey], now)
