import assert from 'node:assert/strict'
import { join } from 'node:path'
import { verifyApk } from '../sign/apk.mjs'
import { checkDirectory, probe, readFile, saveNew, tool } from '../sign/io.mjs'
import { parseJson, sha256, verifyManifest } from '../sign/protocol.mjs'

export const pkg = 'com.fitapp.nativeapp.updateTest'
export const debug = 'com.fitapp.nativeapp.debug'
const max = 268435456

function certificate(tools, path) {
  const lines = tool(tools, 'java', ['-Duser.language=en', '-jar', join(tools.buildTools, 'lib/apksigner.jar'),
    'verify', '--verbose', '--print-certs', '--min-sdk-version', '26', path]).split(/\r?\n/)
  const certs = lines.filter(line => /^Signer #\d+ certificate SHA-256 digest: /.test(line))
  assert(lines.includes('Number of signers: 1') && certs.length === 1)
  assert(lines.includes('Verified using v2 scheme (APK Signature Scheme v2): true'))
  return /^Signer #1 certificate SHA-256 digest: ([a-f0-9]{64})$/.exec(certs[0])?.[1] ?? assert.fail('证书无效')
}

// Never install from the supplied directory. Copy each regular file exclusively into
// our fresh private directory, verify there, then check the digest again before use.
export function samples({ dir, signer, smoke, debugSigner }, temp, tools) {
  checkDirectory(dir)
  assert.match(signer, /^[a-f0-9]{64}$/)
  function copy(input, name) {
    const path = join(temp, name)
    const bytes = readFile(input, max)
    saveNew(path, bytes)
    return { path, hash: sha256(bytes) }
  }
  const first = copy(join(dir, '2.apk'), '2.apk')
  const next = copy(join(dir, '3.apk'), '3.apk')
  const wrong = copy(join(dir, '3-other.apk'), '3-other.apk')
  assert.equal(certificate(tools, first.path), signer)
  const config = probe(tools, 'signed', first.path).split(/\r?\n/)[0]
  const { manifestKeys } = parseJson(Buffer.from(config, 'base64'))
  const trust = { applicationId: pkg, apiOrigin: 'https://updates.test.invalid', trustEpoch: 1,
    signerSha256: signer, manifestKeys }
  for (const [code, sample] of [[2, first], [3, next]]) {
    const payload = verifyManifest(readFile(join(dir, code + '.json')), trust)
    assert.equal(payload.versionCode, code)
    assert.equal(payload.versionName, '0.1.' + code)
    assert.equal(payload.sequence, BigInt(code))
    assert.equal(payload.apkSha256, sample.hash)
    verifyApk(sample.path, payload, trust, tools)
  }
  assert.notEqual(certificate(tools, wrong.path), signer)
  const manifest = path => tool(tools, 'aapt2', ['dump', 'xmltree', path, '--file', 'AndroidManifest.xml'])
  assert.equal(manifest(wrong.path), manifest(next.path), '异签样本的包名、版本或组件不符')
  assert.equal(probe(tools, 'signed', wrong.path), probe(tools, 'signed', next.path), '异签样本的内置来源或版本不符')
  const files = { first, wrong, next }
  if (smoke || debugSigner) {
    assert.match(debugSigner, /^[a-f0-9]{64}$/)
    assert.notEqual(debugSigner, signer)
    checkDirectory(smoke)
    files.debug = copy(join(smoke, 'debug/app-debug.apk'), 'debug.apk')
    files.test = copy(join(smoke, 'androidTest/debug/app-debug-androidTest.apk'), 'test.apk')
    for (const [sample, name] of [[files.debug, debug], [files.test, debug + '.test']]) {
      assert.equal(certificate(tools, sample.path), debugSigner)
      assert(tool(tools, 'aapt2', ['dump', 'badging', sample.path]).startsWith("package: name='" + name + "' "))
    }
    const xml = manifest(files.test.path)
    assert(/targetPackage(?:\(0x[\da-f]+\))?="com\.fitapp\.nativeapp\.debug"/.test(xml))
    assert(xml.includes('"androidx.test.runner.AndroidJUnitRunner"'))
  }
  return files
}

export function checkSample(sample) {
  assert.equal(sha256(readFile(sample.path, max)), sample.hash, '样本已变化')
}
