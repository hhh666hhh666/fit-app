import { randomBytes, X509Certificate } from 'node:crypto'
import { readdirSync, rmSync } from 'node:fs'
import { isAbsolute, join } from 'node:path'
import { isDeepStrictEqual } from 'node:util'
import { repairRecipeDigest } from '../build/recipe.mjs'
import { verifyHttps } from '../https/policy.mjs'
import { makeFault, makePlan } from '../repair/plan.mjs'
import { repairRole } from '../repair/registration.mjs'
import { apkBytes, verifyApk, verifyUnsigned } from '../sign/apk.mjs'
import { checkDirectory, newPrivateDir, readFile, saveNew, tool } from '../sign/io.mjs'
import { checkFields, requireThat, seconds, sha256 } from '../sign/json.mjs'
import { initKey, loadKey, signAligned } from '../sign/keys.mjs'
import { httpsApp, parsePin, signManifest, verifyManifest } from '../sign/protocol.mjs'
import { buildAndroid } from './gradle.mjs'
import { extractAndroid } from './source.mjs'

const apiOrigin = 'https://127.0.0.1:19443'
const simulated = '0'.repeat(40)
const maxApk = 268435456
const id = () => randomBytes(16).toString('hex')
const password = () => Buffer.from(randomBytes(24).toString('hex'))

function identities(keys, apkPass, tools) {
  function signer(role, used = false) {
    const dir = join(keys, id()), pass = password()
    try {
      const pin = initKey(dir, pass, role, tools)
      return { pin, key: used ? loadKey(dir, pass, role) : undefined }
    } finally {
      pass.fill(0)
    }
  }
  const signerSha256 = initKey(join(keys, 'apk'), apkPass, 'apk', tools)
  const first = signer('manifest', true), fault = signer('reserve', true), next = signer('manifest', true)
  // The existing plan and recipe require unique public pins for all roles. No approval or receipt is issued here.
  const oldTrust = {
    applicationId: httpsApp, apiOrigin, signerSha256, trustEpoch: 1, manifestKeys: [first.pin, fault.pin],
    receiptKey: signer('receipt').pin, signingApprovalKey: signer('approval').pin, approvalKey: signer('approval').pin,
  }
  const newTrust = { ...oldTrust, trustEpoch: 2, manifestKeys: [next.pin, signer('reserve').pin] }
  return { first, fault, next, oldTrust, newTrust }
}

function verifyOriginal({ directory, trust, repair, body, manifestSha256 }, tools) {
  checkDirectory(directory)
  requireThat(isDeepStrictEqual(readdirSync(directory).sort(), ['app.apk', 'manifest.json']), '单机原件目录内容不符')
  const path = join(directory, 'app.apk')
  const raw = readFile(join(directory, 'manifest.json'))
  requireThat(sha256(raw) === manifestSha256 && isDeepStrictEqual(verifyManifest(raw, trust), body),
    '单机清单与本轮签发原件不符')
  verifyApk(path, body, trust, tools, repair)
  apkBytes(path, body.apkBytes, body.apkSha256)
  requireThat(sha256(readFile(join(directory, 'manifest.json'))) === manifestSha256, '验包期间清单已改变')
  const { apkSha256, sequence, versionCode } = body
  return { directory, trust: structuredClone(trust), apkBytes: body.apkBytes, apkSha256, manifestSha256, sequence, versionCode }
}

// The returned function closes over public records only. No private key, approval, arbitrary path or fallback role.
function originals(records, tools, sourceCommit) {
  function verify(stage) {
    requireThat(records.has(stage), '单机只允许核验 A、B、C 原件')
    return verifyOriginal(records.get(stage), tools)
  }
  return Object.freeze(Object.assign(verify, { sourceCommit }))
}

function generate(root, job, keys, apkPass, tools, tls, roundId) {
  const source = extractAndroid(job)
  const { first, fault, next, oldTrust, newTrust } = identities(keys, apkPass, tools)
  const { raw, httpsSha256 } = tls
  const policy = verifyHttps(raw, { roundId, apiOrigin, httpsSha256, javaHome: tools.javaHome,
    manifestKeys: [...oldTrust.manifestKeys, ...newTrust.manifestKeys,
      oldTrust.receiptKey, oldTrust.signingApprovalKey, oldTrust.approvalKey] })
  requireThat(![policy.caSha256, policy.leafSha256].includes(oldTrust.signerSha256), '单机 HTTPS 证书与本轮用途不符')
  saveNew(join(job, 'https.json'), raw)
  const records = new Map()
  function build(index, plan) {
    const repair = repairRole({ roundId, httpsSha256, planSha256: plan && sha256(plan) }, index)
    const trust = index === 0 ? oldTrust : newTrust
    const signer = index === 0 ? first : next
    const versionCode = 2 + index, sequence = BigInt(20 + index)
    const target = {
      applicationId: httpsApp, apiOrigin, signerSha256: trust.signerSha256, trustEpoch: trust.trustEpoch,
      sourceCommit: simulated, versionCode, versionName: '0.1.' + versionCode, minSdk: 26,
      notes: '验证隔离环境的应用内升级。',
    }
    // Local expectations only. Null CI and approval fields cannot form a valid source receipt.
    const recipe = {
      schema: 1, ...target, keyId: parsePin(trust.receiptKey).id, taskId: roundId, ciRun: null, approvalId: null,
      sourceSha256: source.sourceSha256, dependenciesSha256: source.dependenciesSha256,
      environmentSha256: sha256('single-' + process.platform + '-' + process.version),
    }
    recipe.recipeSha256 = repairRecipeDigest(recipe, trust, repair)
    if (plan) saveNew(join(job, 'plan.json'), plan)
    const bytes = buildAndroid(job, tools, source, trust, repair, versionCode)
    const input = join(job, repair.role + '-unsigned.apk')
    saveNew(input, bytes)
    const expected = { ...recipe, unsignedBytes: bytes.length, unsignedSha256: sha256(bytes) }
    verifyUnsigned(input, expected, trust, tools, repair)
    const aligned = join(job, repair.role + '-aligned.apk')
    tool(tools, 'zipalign', ['-p', '4', input, aligned])
    const ready = readFile(aligned, maxApk)
    const alignedHash = sha256(ready)
    if (alignedHash !== expected.unsignedSha256) {
      verifyUnsigned(aligned, { ...recipe, unsignedBytes: ready.length, unsignedSha256: alignedHash }, trust, tools, repair)
    }
    const directory = join(root, repair.role)
    newPrivateDir(directory)
    const path = join(directory, 'app.apk')
    signAligned(tools, aligned, path, join(keys, 'apk'), apkPass, trust.signerSha256, httpsApp)
    apkBytes(aligned, ready.length, alignedHash)
    const signed = readFile(path, maxApk)
    const body = {
      schema: 1, ...target, keyId: parsePin(signer.pin).id, channel: 'stable', sequence,
      apkBytes: signed.length, apkSha256: sha256(signed), issuedAt: seconds(), expiresAt: policy.notAfter,
    }
    const manifest = signManifest(body, signer.key)
    saveNew(join(directory, 'manifest.json'), manifest)
    const record = { directory, trust, repair, body, manifestSha256: sha256(manifest) }
    verifyOriginal(record, tools)
    records.set(repair.role, record)
    return manifest
  }

  const rawA = build(0)
  const rawX = makeFault(rawA, oldTrust, fault.key)
  build(1, makePlan({ id: id(), oldTrust, newTrust, rawA, rawX }))
  build(2)
  return originals(records, tools, source.sourceCommit)
}

export async function buildRound(options) {
  checkFields(options, {
    root: isAbsolute, tls: v => !!v, tools: v => !!v,
    roundId: v => typeof v === 'string' && /^[a-f0-9]{32}$/.test(v),
  })
  const { root, tls, roundId, tools } = options
  checkFields(tools, { javaHome: isAbsolute, buildTools: isAbsolute })
  checkFields(tls, { raw: Buffer.isBuffer, cert: Buffer.isBuffer, httpsSha256: v => v === sha256(tls.raw) })
  checkDirectory(root)
  requireThat(!readdirSync(root).length, '单机原件需要空目录')
  const policy = verifyHttps(tls.raw, { roundId, apiOrigin, httpsSha256: tls.httpsSha256, javaHome: tools.javaHome })
  const leaf = new X509Certificate(Buffer.from(policy.leafDer, 'base64'))
  requireThat(tls.cert.equals(Buffer.from(leaf.toString())) || tls.cert.equals(leaf.raw),
    '仅接受描述对应的单张公开叶证书')
  const job = join(root, 'build'), keys = join(root, 'keys')
  newPrivateDir(job)
  try {
    newPrivateDir(keys)
    const apkPass = password()
    try {
      return generate(root, job, keys, apkPass, { ...tools }, tls, roundId)
    } finally {
      apkPass.fill(0)
      rmSync(keys, { recursive: true, maxRetries: 3 })
    }
  } finally {
    rmSync(job, { recursive: true, maxRetries: 3 })
  }
}
