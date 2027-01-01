// One fixed, isolated incident. Never infer an exception from the numeric range alone.
import { isDeepStrictEqual } from 'node:util'
import { parseJson, requireThat, seconds, sha256, stringify } from '../sign/json.mjs'
import { checkTrust, parsePin, signManifest, verifyManifest } from '../sign/protocol.mjs'

const maxSequence = 9223372036854775807n
const hash = value => typeof value === 'string' && /^[a-f0-9]{64}$/.test(value)
const key = value => {
  const { id: keyId, b64: spki } = parsePin(value)
  return { keyId, spki }
}
function oldKey(pin) {
  const { keyId, spki } = key(pin)
  return { keyId, spkiSha256: sha256(Buffer.from(spki, 'base64')) }
}

export function checkTransition(oldTrust, newTrust, extraPins = []) {
  checkTrust(oldTrust)
  checkTrust(newTrust)
  requireThat(oldTrust.trustEpoch === 1 && newTrust.trustEpoch === 2 &&
    oldTrust.manifestKeys.length === 2 && newTrust.manifestKeys.length === 2 &&
    isDeepStrictEqual(newTrust, { ...oldTrust, manifestKeys: newTrust.manifestKeys, trustEpoch: 2 }),
  '换代必须保持包、源、证书及其他岗位不变')
  const keys = [...oldTrust.manifestKeys, ...newTrust.manifestKeys, oldTrust.approvalKey,
    oldTrust.signingApprovalKey, oldTrust.receiptKey, ...extraPins].map(key)
  requireThat(new Set(keys.map(k => k.spki)).size === keys.length &&
    new Set(keys.map(k => k.keyId)).size === keys.length, '旧公钥与岗位材料不得复用')
}

function baseManifest(raw, trust, now) {
  const a = verifyManifest(raw, trust, now)
  requireThat(a.keyId === key(trust.manifestKeys[0]).keyId && a.versionName === '0.1.2' &&
    a.versionCode === 2 && a.sequence === 20n && a.trustEpoch === 1, '原版必须为本轮 A')
  return a
}

// The test fault signer has no caller-supplied payload or sequence. Only A can be replayed as X.
export function makeFault(rawA, trust, testKey, now = seconds()) {
  const a = baseManifest(rawA, trust, now)
  const x = signManifest({ ...a, keyId: key(trust.manifestKeys[1]).keyId, sequence: maxSequence }, testKey, now)
  verifyManifest(x, trust, now)
  return x
}

function record(raw, manifest) {
  const { keyId, versionName, apkSha256, apkBytes, sourceCommit, notes, sequence, versionCode } = manifest
  const payloadSha256 = sha256(Buffer.from(parseJson(raw).payload, 'base64url'))
  return { sequence, versionCode, payload: {
    keyId, payloadSha256, versionName, apkSha256, apkBytes, sourceCommit, notesSha256: sha256(notes),
  } }
}

function encode(id, trust, oldKeys, normal, anomaly) {
  return Buffer.from(stringify({
    schema: 1, id, scope: trust.apiOrigin + '/' + trust.applicationId + '/stable',
    signerSha256: trust.signerSha256, oldEpoch: 1, newEpoch: 2, repairVersion: 3,
    oldKeys, newKeys: trust.manifestKeys.map(key), normal, anomaly, sequenceFloor: 21, versionFloor: 3,
  }))
}

export function makePlan({ id, oldTrust, newTrust, rawA, rawX, now = seconds() }) {
  checkTransition(oldTrust, newTrust)
  const a = baseManifest(rawA, oldTrust, now)
  const x = verifyManifest(rawX, oldTrust, now)
  requireThat(isDeepStrictEqual(x, { ...a, keyId: key(oldTrust.manifestKeys[1]).keyId, sequence: maxSequence }),
    '故障清单只能更换指定退役钥和序号')
  const raw = encode(id, newTrust, oldTrust.manifestKeys.map(oldKey), record(rawA, a), record(rawX, x))
  validatePlan(raw, newTrust, sha256(raw))
  return raw
}

// Parse, rebuild a closed schema, then compare bytes. The expected hash comes from independent registration.
export function validatePlan(raw, trust, expectedSha256) {
  checkTrust(trust)
  requireThat(trust.trustEpoch === 2 && trust.manifestKeys.length === 2 && Buffer.isBuffer(raw) &&
    raw.length <= 16384 && hash(expectedSha256) && sha256(raw) === expectedSha256, '修复计划摘要或长度不符')
  const plan = parseJson(raw)
  const { id, oldKeys, normal, anomaly } = plan
  requireThat(typeof id === 'string' && /^[0-9a-f]{32}$/.test(id) && Array.isArray(oldKeys) &&
    oldKeys.length === 2, '修复计划编号或旧钥无效')
  const retired = oldKeys.map(({ keyId, spkiSha256 }) => {
    requireThat(typeof keyId === 'string' && /^[a-zA-Z0-9_-]{1,32}$/.test(keyId) && hash(spkiSha256), '退役材料错误')
    return { keyId, spkiSha256 }
  })
  const all = [...retired, ...trust.manifestKeys.map(oldKey)]
  requireThat(new Set(all.map(k => k.keyId)).size === 4 && new Set(all.map(k => k.spkiSha256)).size === 4,
    '新旧公钥重复')
  const { apkSha256, apkBytes, sourceCommit, notesSha256 } = normal.payload
  requireThat(hash(apkSha256) && hash(notesSha256) && Number.isInteger(apkBytes) && apkBytes >= 1 &&
    apkBytes <= 268435456 && typeof sourceCommit === 'string' && /^[a-f0-9]{40}$/.test(sourceCommit) &&
    hash(normal.payload.payloadSha256) && hash(anomaly.payload.payloadSha256) &&
    normal.payload.payloadSha256 !== anomaly.payload.payloadSha256, '迁移记录摘要错误')
  function expected(sequence, keyId, payloadSha256) {
    return { sequence, versionCode: 2, payload: {
      keyId, payloadSha256, versionName: '0.1.2', apkSha256, apkBytes, sourceCommit, notesSha256,
    } }
  }
  const bytes = encode(id, trust, retired, expected(20n, retired[0].keyId, normal.payload.payloadSha256),
    expected(maxSequence, retired[1].keyId, anomaly.payload.payloadSha256))
  requireThat(raw.equals(bytes), '修复计划与目标、记录或固定格式不匹配')
  return plan
}
