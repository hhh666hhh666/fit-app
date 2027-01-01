// H2 host fixtures only. The APKs contain BuildConfig but no runnable app.
// No build receipt, approval, publication, delivery or device access.
import { randomBytes, X509Certificate } from 'node:crypto'
import { lstatSync, mkdtempSync, readdirSync, readFileSync, rmSync } from 'node:fs'
import { join } from 'node:path'
import { createHttpsFixture } from '../https/fixture.mjs'
import { verifyHttps } from '../https/policy.mjs'
import { makeFault, makePlan } from '../repair/plan.mjs'
import { repairRole } from '../repair/registration.mjs'
import { verifyApk } from '../sign/apk.mjs'
import { checkDirectory, newPrivateDir, readFile, saveNew, tool } from '../sign/io.mjs'
import { requireThat, seconds, sha256, stringify } from '../sign/json.mjs'
import { initKey, loadKey, signAligned } from '../sign/keys.mjs'
import { signManifest, verifyManifest } from '../sign/protocol.mjs'
import { synthetic } from '../sign/synthetic.mjs'

const apiOrigin = 'https://127.0.0.1:18443'
const id = () => randomBytes(16).toString('hex')
const output = '/fixture/public'
const edge = '/fixture/edge'

function generate(tmp, tools, roundId, tls, apkPass) {
  // The plan validator needs distinct pins even for unused roles.
  function signer(role, active = false) {
    const dir = join(tmp, id())
    const pass = Buffer.from(randomBytes(24).toString('hex'))
    try {
      const pin = initKey(dir, pass, role, tools)
      return { pin, key: active ? loadKey(dir, pass, role) : undefined }
    } finally {
      pass.fill(0)
    }
  }
  const apkDir = join(tmp, 'apk')
  const signerSha256 = initKey(apkDir, apkPass, 'apk', tools)
  const first = signer('manifest', true), fault = signer('reserve', true), next = signer('manifest', true)
  const oldTrust = {
    applicationId: 'com.fitapp.nativeapp.updateTest', apiOrigin, signerSha256,
    receiptKey: signer('receipt').pin, signingApprovalKey: signer('approval').pin, approvalKey: signer('approval').pin,
    trustEpoch: 1, manifestKeys: [first.pin, fault.pin],
  }
  const newTrust = { ...oldTrust, trustEpoch: 2, manifestKeys: [next.pin, signer('reserve').pin] }
  const { httpsSha256 } = tls
  const round = { roundId, httpsSha256, oldTrust, newTrust }
  const { caDer, notBefore, notAfter, leafSha256 } = verifyHttps(tls.raw, { roundId, apiOrigin, httpsSha256,
    manifestKeys: [...oldTrust.manifestKeys, ...newTrust.manifestKeys,
      oldTrust.receiptKey, oldTrust.signingApprovalKey, oldTrust.approvalKey] })
  const versions = {}
  newPrivateDir(output)

  function build(index, plan) {
    const repair = repairRole({ ...round, planSha256: plan && sha256(plan) }, index)
    const trust = index === 0 ? oldTrust : newTrust
    const signer = index === 0 ? first : next
    const dir = mkdtempSync(join(tmp, 'build-'))
    const unsigned = synthetic(dir, tools, trust, repair, plan, tls.raw)
    const aligned = join(dir, 'aligned.apk')
    const signed = join(dir, 'signed.apk')
    tool(tools, 'zipalign', ['-p', '4', unsigned, aligned])
    signAligned(tools, aligned, signed, apkDir, apkPass, signerSha256)
    const bytes = readFile(signed, 268435456)
    const apkBytes = bytes.length, apkSha256 = sha256(bytes)
    const versionCode = 2 + index, sequence = 20 + index
    const raw = signManifest({
      schema: 1, keyId: signer.pin.split(':')[0], applicationId: trust.applicationId,
      apiOrigin, trustEpoch: trust.trustEpoch, channel: 'stable', signerSha256,
      sourceCommit: '0'.repeat(40), // Synthetic marker, never a source attestation.
      versionCode, versionName: '0.1.' + versionCode, minSdk: 26, notes: 'Updates.',
      sequence, apkBytes, apkSha256, issuedAt: seconds(), expiresAt: notAfter,
    }, signer.key)
    verifyApk(signed, verifyManifest(raw, trust), trust, tools, repair)
    const target = join(output, repair.role)
    newPrivateDir(target)
    saveNew(join(target, 'app.apk'), bytes)
    saveNew(join(target, 'manifest.json'), raw)
    versions[repair.role] = { sequence, apkBytes, apkSha256, manifestSha256: sha256(raw) }
    return raw
  }

  const rawA = build(0)
  const rawX = makeFault(rawA, oldTrust, fault.key)
  build(1, makePlan({ id: id(), oldTrust, newTrust, rawA, rawX }))
  build(2)
  saveNew(join(output, 'round.json'), stringify(round))
  saveNew(join(output, 'https.json'), tls.raw)
  saveNew(join(output, 'ca.pem'), new X509Certificate(Buffer.from(caDer, 'base64')).toString())
  newPrivateDir(edge)
  saveNew(join(edge, 'leaf.pem'), tls.cert)
  saveNew(join(edge, 'key.pem'), tls.key)
  return { roundId, httpsSha256, notBefore, notAfter, leafSha256, versions }
}

function run() {
  requireThat(process.platform === 'linux' && process.env.FIT_HOST_LAB === 'synthetic' && process.argv.length === 2
    && process.versions.node.startsWith('24.') && readdirSync('/sys/class/net').join() === 'lo',
  '仅供断网的 Linux 主机合成测试容器使用')
  process.umask(0o077)
  const info = lstatSync('/fixture')
  requireThat(info.isDirectory() && info.uid === process.geteuid() && (info.mode & 0o7777) === 0o700
    && readdirSync('/fixture').length === 0, '需要当前用户独占的空目录 /fixture')
  const tools = { javaHome: process.env.JAVA_HOME, buildTools: join(process.env.ANDROID_HOME, 'build-tools', '34.0.0') }
  requireThat(/^JAVA_VERSION="21[."]/m.test(readFileSync(join(tools.javaHome, 'release'), 'utf8')), '需要 JDK 21')
  checkDirectory('/tmp')
  const roundId = id()
  const apkPass = Buffer.from(randomBytes(24).toString('hex'))
  const tmp = mkdtempSync('/tmp/fit-host-')
  let tls
  try {
    tls = createHttpsFixture(tmp, { roundId, apiOrigin })
    return generate(tmp, tools, roundId, tls, apkPass)
  } finally {
    apkPass.fill(0)
    tls?.key.fill(0)
    rmSync(tmp, { recursive: true, force: true })
  }
}

console.log(stringify(run()))
