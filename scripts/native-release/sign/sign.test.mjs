import test from 'node:test'
import assert from 'node:assert/strict'
import { randomBytes } from 'node:crypto'
import { spawnSync } from 'node:child_process'
import { existsSync, linkSync, mkdtempSync, mkdirSync, readdirSync, rmSync, truncateSync, writeFileSync } from 'node:fs'
import { join } from 'node:path'
import { tmpdir } from 'node:os'
import { parseJson, seconds, sha256, stringify } from './json.mjs'
import { readFile, tool } from './io.mjs'
import { challengeKey, initKey, loadKey, restoreKey } from './keys.mjs'
import { initLedger, readLedger, renewManifest, signBuild } from './offline.mjs'
import { verifyApk, verifyUnsigned } from './apk.mjs'
import {
  parsePin, signBuildApproval, signReceipt, verifyApproval, verifyBuildApproval, verifyManifest, verifyReceipt,
} from './protocol.mjs'

const password = () => randomBytes(32).toString('hex')
const id = () => randomBytes(16).toString('hex')
const vector = file => readFile(join(import.meta.dirname, '..', 'vectors', file))

function temp(t) {
  const dir = mkdtempSync(join(tmpdir(), 'native-keys-'))
  t.after(() => rmSync(dir, { recursive: true, force: true }))
  return dir
}

test('同一组服务端、客户端向量，拒绝所有负例', () => {
  const trust = { ...parseJson(vector('meta.json')), manifestKeys: vector('keys.txt').toString().trim().split(',') }
  const valid = vector('valid.json')
  assert.equal(verifyManifest(valid, trust, trust.now).sequence, 5n)
  for (const name of readdirSync(join(import.meta.dirname, '..', 'vectors')).filter(n => n.startsWith('invalid-'))) {
    assert.throws(() => verifyManifest(vector(name), trust, trust.now), name)
  }
  assert.throws(() => verifyManifest(Buffer.alloc(32769), trust, trust.now))
  const envelope = parseJson(valid)
  for (const changed of [
    valid.toString().replace('{', '{"ke\\u0079Id":"sample",'),
    stringify({ ...envelope, signature: envelope.signature + '=' }),
    stringify({ ...envelope, payload: envelope.payload + '==' }),
    stringify({ ...envelope, extra: 1 }),
  ]) assert.throws(() => verifyManifest(changed, trust, trust.now))
})

test('严格 JSON 保留 64 位序号，拒绝非法编码与精度丢失', () => {
  const value = { sequence: 9223372036854775807n, previousSequence: 1n, highestSequence: 0n, text: '"key":' }
  assert.deepEqual(parseJson(stringify(value)), value)
  for (const bad of [
    '{"a":[{"x":1,"\\u0078":2}]}', '1.0', '1e3', '-0', '"\\udaaa"', Buffer.from([34, 0xff, 34]),
  ]) assert.throws(() => parseJson(bad))
  assert.throws(() => stringify({ sequence: Number(value.sequence) }))
})

test('口令只经受限输入，缺失、错误和重复制钥均停止', t => {
  const dir = temp(t)
  const secret = password()
  const destination = join(dir, 'owner')
  const invoke = input => {
    const args = [join(import.meta.dirname, 'cli.mjs'), 'init', 'manifest', destination]
    const { status, stdout, stderr } = spawnSync(process.execPath, args, { input, encoding: 'utf8' })
    assert.ok(![secret, 'PRIVATE KEY'].some(v => (stdout + stderr).includes(v)))
    return status
  }
  assert.notEqual(invoke(''), 0)
  assert.equal(invoke(secret + '\r\n'), 0)
  assert.notEqual(invoke(password() + '\n'), 0)
  assert.throws(() => loadKey(destination, secret, 'approval'))
  assert.throws(() => loadKey(destination, password(), 'manifest'))
  const pin = parseJson(readFile(join(destination, 'public.json'))).pin
  assert.match(readFile(join(destination, 'signer.pem')).toString(), /^-{5}BEGIN ENCRYPTED PRIVATE KEY-{5}\r?\n/)
  assert.throws(() => restoreKey(join(dir, 'missing'), join(dir, 'new'), secret, 'manifest', pin))
  assert.throws(() => challengeKey(destination, secret, 'manifest', 'other'))
})

function checkBackupPair(dir, source, role, secret, pin, tools) {
  const restore = (from, to, expected = pin) => restoreKey(from, to, secret, role, expected, tools)
  const keyFile = role === 'apk' ? 'android.p12' : 'signer.pem'
  const offline = join(dir, 'offline')
  const offsite = join(dir, 'offsite')
  restore(source, offline)
  restore(source, offsite)
  const first = restore(offline, join(dir, 'first'))
  assert.equal(first.pin, pin)

  const target = join(dir, 'second')
  assert.throws(() => restore(offsite, target, 'wrong'), /独立核对/)
  assert.ok(!existsSync(target))
  truncateSync(join(offline, keyFile), 0)
  assert.throws(() => restore(offline, target), /文件无效/)
  assert.ok(!existsSync(target))

  const second = restore(offsite, target)
  assert.equal(second.pin, pin)
  const files = ['public.json', keyFile].sort()
  const original = files.map(name => readFile(join(target, name)))
  const refuseOverwrite = attempt => {
    assert.throws(attempt, { code: 'EEXIST', path: target })
    assert.deepEqual(readdirSync(target).sort(), files)
    // Compare bytes without printing key material in assertion failures.
    files.forEach((name, i) => assert.ok(original[i].equals(readFile(join(target, name))), name + ' was modified'))
  }
  refuseOverwrite(() => restore(offsite, target))

  const other = join(dir, 'other-' + role)
  const otherSecret = password()
  const otherPin = initKey(other, otherSecret, role, tools)
  assert.notEqual(otherPin, pin)
  assert.equal(challengeKey(other, otherSecret, role, otherPin, tools).pin, otherPin)
  refuseOverwrite(() => restoreKey(other, target, otherSecret, role, otherPin, tools))
  assert.equal(challengeKey(target, secret, role, pin, tools).pin, pin)
  return [first, second]
}

test('恢复拒绝错误登记和损坏副本，另一份备份可单独恢复且不能覆盖已有目录', t => {
  for (const role of ['manifest', 'reserve', 'receipt', 'approval']) {
    const dir = temp(t)
    const owner = join(dir, 'owner')
    const secret = password()
    const pin = initKey(owner, secret, role)
    checkBackupPair(dir, owner, role, secret, pin)
  }
})

function fixture(dir, signerSha256) {
  const pass = password()
  const key = name => join(dir, name)
  const manifestDir = key('manifest')
  const trust = {
    ...parseJson(vector('meta.json')), signerSha256,
    manifestKeys: [initKey(manifestDir, pass, 'manifest'), initKey(key('reserve'), pass, 'reserve')],
    receiptKey: initKey(key('receipt'), pass, 'receipt'),
    signingApprovalKey: initKey(key('signingApproval'), pass, 'approval'),
    approvalKey: initKey(key('activationApproval'), pass, 'approval'),
  }
  const ledger = key('ledger')
  initLedger(ledger, trust)
  const issue = (raw, sequence = 1n) => {
    const { applicationId, apiOrigin, signerSha256, trustEpoch } = trust
    const common = {
      schema: 1, approvalId: id(), issuedAt: seconds(), sourceCommit: sha256('source').slice(0, 40),
      versionCode: 2, versionName: '0.1.2', applicationId, apiOrigin, signerSha256, trustEpoch,
    }
    const taskId = id()
    const receipt = signReceipt({
      ...common, taskId, keyId: parsePin(trust.receiptKey).id, minSdk: 26, notes: 'Updates.',
      sourceSha256: sha256('src'), environmentSha256: sha256('env'), recipeSha256: sha256('recipe'),
      dependenciesSha256: sha256('deps'), ciRun: '1', unsignedBytes: raw.length, unsignedSha256: sha256(raw),
    }, loadKey(key('receipt'), pass, 'receipt'))
    const request = {
      ...common, keyId: parsePin(trust.signingApprovalKey).id, jobId: taskId, action: 'sign',
      environment: 'isolated', manifestKeyId: parsePin(trust.manifestKeys[0]).id,
      channel: 'stable', receiptSha256: sha256(receipt), sequence, expiresAt: common.issuedAt + 600,
    }
    const signKey = loadKey(key('signingApproval'), pass, 'approval')
    return { request, receipt, approval: signBuildApproval(request, signKey), signKey }
  }
  return { manifestDir, manifestPass: pass, trust, ledger, issue }
}

test('来源、签包、放行钥与用途隔离，拒绝重跑、生产源、损坏账本和并发写入', t => {
  const dir = temp(t)
  const f = fixture(dir, sha256('cert'))
  const { issue, trust, ledger } = f
  const apk = join(dir, 'unsigned.apk')
  const unsigned = Buffer.from('test')
  writeFileSync(apk, 'modified')
  const { request, receipt, approval, signKey } = issue(unsigned, 9223372036854775807n)
  const data = { ...f, apk, receipt, approval }
  assert.deepEqual(verifyBuildApproval(approval, trust, 'sign'), request)
  assert.throws(() => verifyBuildApproval(approval, trust, 'sign', request.expiresAt))
  assert.throws(() => verifyBuildApproval(approval, { ...trust, signingApprovalKey: trust.approvalKey }, 'sign'))
  assert.throws(() => verifyApproval(approval, trust, 'activate'))
  for (const change of [
    { applicationId: 'com.fitapp.nativeapp' }, { apiOrigin: 'https://fit.11-2.cn' }, { action: 'activate' },
    { expiresAt: request.expiresAt + 1 }, { extra: true }, { sequence: 9223372036854775808n },
  ]) assert.throws(() => signBuildApproval({ ...request, ...change }, signKey))
  assert.throws(() => signBuild({ ...data, receipt: issue(unsigned).receipt }), /授权与来源/)
  assert.throws(() => signBuild(data), /长度或摘要/)
  linkSync(apk, join(dir, 'alias.apk'))
  assert.throws(() => signBuild(data), /链接/)
  assert.equal(readLedger(ledger, trust).records.length, 0)
  assert.throws(() => initLedger(ledger, trust))
  mkdirSync(join(ledger, '.signing'))
  assert.throws(() => signBuild(data), { code: 'EEXIST' })
  writeFileSync(join(ledger, 'ledger.json'), '{}')
  assert.throws(() => readLedger(ledger, trust))
})

// A synthetic, non-runnable APK. Never pass untrusted source or a candidate to javac.
function synthetic(dir, tools, trust) {
  const { javaHome, buildTools } = tools
  const { applicationId: app, apiOrigin, signerSha256, trustEpoch, manifestKeys } = trust
  const apk = join(dir, 'unsigned.apk')
  const assets = join(dir, 'assets')
  mkdirSync(assets)
  writeFileSync(join(assets, 'native-update.json'), stringify({
    applicationId: app, apiOrigin, signerSha256, trustEpoch, manifestKeys, enabled: true,
  }))
  writeFileSync(join(assets, 'CHANGELOG.md'), '## 0.1.2\n\nUpdates.\n')
  const xml = [
    '<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="' + app + '"',
    'android:versionCode="2" android:versionName="0.1.2">',
    '<uses-sdk android:minSdkVersion="26" android:targetSdkVersion="34"/>',
    ...['INTERNET', 'VIBRATE', 'ACCESS_NETWORK_STATE', 'REQUEST_INSTALL_PACKAGES'].map(p =>
      '<uses-permission android:name="android.permission.' + p + '"/>'),
    '<permission android:name="' + app + '.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION" android:protectionLevel="signature"/>',
    '<uses-permission android:name="' + app + '.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION"/>',
    '<application android:name="com.fitapp.nativeapp.FitApplication" android:allowBackup="false" android:usesCleartextTraffic="false">',
    '<activity android:name="com.fitapp.nativeapp.MainActivity" android:exported="true"/>',
    '<service android:name="androidx.room.MultiInstanceInvalidationService" android:exported="false"/>',
    '<receiver android:name="com.fitapp.nativeapp.update.InstallReceiver" android:exported="false"/>',
    '<receiver android:name="androidx.profileinstaller.ProfileInstallReceiver" android:exported="true" android:permission="android.permission.DUMP"/>',
    '<provider android:name="androidx.core.content.FileProvider" android:exported="false" android:grantUriPermissions="true" android:authorities="' + app + '.pictures"/>',
    '<provider android:name="androidx.startup.InitializationProvider" android:exported="false" android:authorities="' + app + '.androidx-startup"/>',
    '</application></manifest>',
  ].join('\n')
  const manifest = join(dir, 'AndroidManifest.xml')
  writeFileSync(manifest, xml)
  tool(tools, 'aapt2', ['link', '-o', apk, '--manifest', manifest, '-A', assets,
    '-I', join(buildTools, '../../platforms/android-34/android.jar')])
  const src = join(dir, 'BuildConfig.java')
  writeFileSync(src, [
    'package com.fitapp.nativeapp; public final class BuildConfig {',
    'public static final boolean DEBUG=false,NATIVE_UPDATES_ENABLED=true;',
    'public static final int VERSION_CODE=2,UPDATE_TRUST_EPOCH=1;',
    'public static final String APPLICATION_ID="' + app + '",BUILD_TYPE="updateTest",VERSION_NAME="0.1.2",',
    'API="' + apiOrigin + '/api",UPDATE_SIGNER_SHA256="' + signerSha256 + '",',
    'UPDATE_KEYS="' + manifestKeys.join(',') + '";}',
  ].join('\n'))
  const jdk = (name, args) => {
    const result = spawnSync(join(javaHome, 'bin', name), args, { cwd: dir, windowsHide: true })
    assert.equal(result.status, 0, name)
  }
  jdk('javac', ['-proc:none', '--release', '17', src])
  tool(tools, 'java', ['-cp', join(buildTools, 'lib/d8.jar'), 'com.android.tools.r8.D8',
    '--min-api', '26', '--output', dir, join(dir, 'BuildConfig.class')])
  jdk('jar', ['--update', '--file', apk, '--no-manifest', '-C', dir, 'classes.dex'])
  return apk
}

const javaHome = process.env.NATIVE_TEST_JAVA_HOME
const buildTools = process.env.NATIVE_TEST_BUILD_TOOLS
test('PKCS#12 双备份恢复、真实 v2 签验、签后拒绝重签及备用钥续期', { skip: !javaHome && !buildTools }, t => {
  const dir = temp(t)
  const tools = { javaHome, buildTools }
  const apkDir = join(dir, 'apk')
  const apkPass = password()
  const pin = initKey(apkDir, apkPass, 'apk', tools)
  assert.throws(() => initKey(apkDir, apkPass, 'apk', tools))
  for (const restored of checkBackupPair(dir, apkDir, 'apk', apkPass, pin, tools)) {
    assert.ok(new Date(restored.validTo) > new Date(restored.warnFrom))
  }
  assert.throws(() => challengeKey(apkDir, password(), 'apk', pin, tools))
  assert.throws(() => challengeKey(apkDir, apkPass, 'apk', sha256('wrong'), tools))
  const f = fixture(dir, pin)
  const apk = synthetic(dir, tools, f.trust)
  const { receipt, request, approval, signKey } = f.issue(readFile(apk, 1024 * 1024))
  const input = { ...f, apkDir, apkPass, tools, apk, receipt, approval }
  const source = verifyReceipt(receipt, f.trust)
  assert.throws(() => verifyUnsigned(apk, { ...source, notes: 'other' }, f.trust, tools), /用户说明/)
  const config = join(dir, 'config.json')
  const receiptFile = join(dir, 'receipt.json')
  const requestFile = join(dir, 'request.json')
  const approvalFile = join(dir, 'approval.json')
  const { ledger, trust, manifestDir } = f
  writeFileSync(config, stringify({ ledger, trust, tools, apkDir, manifestDir }))
  writeFileSync(receiptFile, receipt)
  function invoke(args, ...passwords) {
    const result = spawnSync(process.execPath, [join(import.meta.dirname, 'cli.mjs'), ...args],
      { input: passwords.join('\n') + '\n', encoding: 'utf8', windowsHide: true })
    assert.ok(passwords.every(p => !(result.stdout + result.stderr).includes(p)))
    assert.equal(result.status, 0, result.stderr)
    return parseJson(result.stdout)
  }
  const draft = invoke(['request', config, receiptFile, '1', 'manifest', requestFile])
  invoke(['approve', join(dir, 'signingApproval'), requestFile, draft.sha256, approvalFile], f.manifestPass)
  const { directory: output } = invoke(['sign', config, receiptFile, approvalFile, 'manifest', apk], f.manifestPass, apkPass)
  const signed = join(output, 'app.apk')
  const raw = readFile(join(output, 'manifest.json'))
  const original = verifyManifest(raw, f.trust)
  assert.throws(() => signBuild(input), /已占用/)
  assert.throws(() => verifyUnsigned(signed, {
    ...source, unsignedSha256: original.apkSha256, unsignedBytes: original.apkBytes,
  }, f.trust, tools), /已签名/)
  assert.throws(() => verifyApk(signed, original, { ...f.trust, signerSha256: sha256('wrong') }, tools), /证书/)
  const renewal = signBuildApproval({
    ...request, action: 'renew', approvalId: id(), sequence: 2n, previousManifestSha256: sha256(raw),
    manifestKeyId: parsePin(f.trust.manifestKeys[1]).id,
  }, signKey)
  const second = renewManifest({ ...f, receipt, tools, approval: renewal, role: 'reserve', manifestDir: join(dir, 'reserve') })
  const next = verifyManifest(readFile(join(second, 'manifest.json')), f.trust)
  assert.equal(next.sequence, 2n)
  assert.equal(next.apkSha256, original.apkSha256)
  assert.notEqual(original.keyId, next.keyId)
  assert.equal(readLedger(f.ledger, f.trust).records.length, 2)
})
