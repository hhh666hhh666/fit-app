import {
  createPrivateKey, createPublicKey, generateKeyPairSync, sign, verify, X509Certificate,
} from 'node:crypto'
import { chmodSync, fstatSync, lstatSync, readSync } from 'node:fs'
import { dirname, join } from 'node:path'
import { checkDirectory, checkFile, newPrivateDir, probe, readFile, saveNew, tool } from './io.mjs'
import { parseJson, requireThat, sha256, stringify } from './json.mjs'
import { parsePin } from './protocol.mjs'

const alias = 'fit-native-update-test'
const apkName = 'android.p12'
const ecName = 'signer.pem'
const file = role => role === 'apk' ? apkName : ecName

export function validatePass(pass) {
  requireThat((typeof pass === 'string' || Buffer.isBuffer(pass)) && pass.length >= 20 && pass.length <= 128
    && (typeof pass === 'string' ? /^[!-~]+$/.test(pass) : pass.every(c => c >= 33 && c <= 126)),
  '请通过受限输入提供 20–128 位可打印 ASCII 口令，不含空格')
}

export function readPass() {
  requireThat(!process.stdin.isTTY && !fstatSync(0).isFile(), '禁止在可见终端或文件中输入口令')
  const buf = Buffer.alloc(130)
  try {
    for (let i = 0; i < buf.length; i++) {
      requireThat(readSync(0, buf, i, 1) === 1, '口令行缺失')
      if (buf[i] === 10) {
        const pass = buf.subarray(0, buf[i - 1] === 13 ? i - 1 : i)
        validatePass(pass)
        return Buffer.from(pass)
      }
    }
    throw new Error('口令行过长')
  } finally {
    buf.fill(0)
  }
}

function pinFor(key, role) {
  requireThat(['manifest', 'reserve', 'approval', 'receipt'].includes(role), '未知签名用途')
  const der = createPublicKey(key).export({ type: 'spki', format: 'der' })
  return role + '-' + sha256(der).slice(0, 16) + ':' + der.toString('base64')
}

function metadata(dir, role) {
  checkDirectory(dir)
  const info = parseJson(readFile(join(dir, 'public.json')))
  requireThat(info.role === role && info.environment === 'isolated', '密钥用途不匹配')
  return info
}

export function keyPin(dir, role) {
  return metadata(dir, role).pin
}

export function loadKey(dir, passphrase, role) {
  validatePass(passphrase)
  const pin = keyPin(dir, role)
  const pem = readFile(join(dir, ecName))
  const label = /^-{5}BEGIN ([A-Z ]+)-{5}\r?\n/.exec(pem.toString('ascii'))?.[1]
  requireThat(label === 'ENCRYPTED PRIVATE KEY', '私钥未加密')
  const key = createPrivateKey({ key: pem, passphrase, format: 'pem' })
  requireThat(pinFor(key, role) === pin, '公钥不匹配')
  const challenge = Buffer.from('fit-native-restore-v1\0' + role)
  requireThat(verify('sha256', challenge, parsePin(pin).publicKey, sign('sha256', challenge, key)), '恢复挑战失败')
  return key
}

function certificate(dir, passphrase, tools) {
  validatePass(passphrase)
  const path = join(dir, apkName)
  checkFile(path, 32768)
  const [encoded, proof] = probe(tools, 'challenge', path, passphrase).split(/\r?\n/)
  const cert = new X509Certificate(Buffer.from(encoded, 'base64'))
  requireThat(cert.subject === 'CN=Fit Native Update Test'
    && cert.publicKey.asymmetricKeyType === 'rsa' && cert.publicKey.asymmetricKeyDetails.modulusLength === 3072
    && verify('sha256', Buffer.from('fit-native-restore-v1\0apk'), cert.publicKey, Buffer.from(proof, 'base64')),
  'APK 恢复挑战失败')
  return {
    pin: sha256(cert.raw), alias, validFrom: cert.validFromDate.toISOString(), validTo: cert.validToDate.toISOString(),
    warnFrom: new Date(cert.validToDate.getTime() - 365 * 86400000).toISOString(),
  }
}

export function initKey(dir, passphrase, role, tools) {
  validatePass(passphrase)
  requireThat(['manifest', 'reserve', 'approval', 'receipt', 'apk'].includes(role), '未知签名用途')
  newPrivateDir(dir)
  const info = { role, environment: 'isolated' }
  if (role === 'apk') {
    const input = Buffer.concat([Buffer.from(passphrase), Buffer.from('\n'), Buffer.from(passphrase), Buffer.from('\n\n')])
    try {
      tool(tools, 'keytool', ['-genkeypair', '-alias', alias, '-storetype', 'PKCS12', '-keyalg', 'RSA',
        '-keysize', '3072', '-validity', '14610', '-dname', 'CN=Fit Native Update Test',
        '-keystore', join(dir, apkName)], input)
    } finally {
      input.fill(0)
    }
    if (process.platform !== 'win32') chmodSync(join(dir, apkName), 0o600)
    Object.assign(info, certificate(dir, passphrase, tools))
  } else {
    const { privateKey } = generateKeyPairSync('ec', { namedCurve: 'prime256v1' })
    info.pin = pinFor(privateKey, role)
    saveNew(join(dir, ecName), privateKey.export({ type: 'pkcs8', format: 'pem', cipher: 'aes-256-cbc', passphrase }))
  }
  saveNew(join(dir, 'public.json'), stringify(info))
  return info.pin
}

export function challengeKey(dir, passphrase, role, pin, tools) {
  const info = metadata(dir, role)
  requireThat(info.pin === pin, '与独立核对的公钥或证书不一致')
  if (role === 'apk') {
    const current = certificate(dir, passphrase, tools)
    requireThat(Object.entries(current).every(([name, value]) => info[name] === value), 'APK 证书信息不匹配')
  } else {
    loadKey(dir, passphrase, role)
  }
  return { ...info, verifiedAt: new Date().toISOString() }
}

// Each invocation handles one role, so operators never need other roles' private keys.
export function restoreKey(source, destination, passphrase, role, pin, tools) {
  challengeKey(source, passphrase, role, pin, tools)
  newPrivateDir(destination)
  for (const name of ['public.json', file(role)]) saveNew(join(destination, name), readFile(join(source, name)))
  return challengeKey(destination, passphrase, role, pin, tools)
}

export function signAligned(tools, aligned, destination, dir, passphrase, pin) {
  // Also used by the isolated drill to produce a deliberate wrong-certificate fixture.
  checkDirectory(dirname(destination))
  requireThat(!lstatSync(destination, { throwIfNoEntry: false }), '禁止覆盖 APK')
  checkFile(aligned, 268435456)
  const metadata = tool(tools, 'aapt2', ['dump', 'badging', aligned])
  requireThat(/^package: name='com\.fitapp\.nativeapp\.updateTest' /.test(metadata)
    && !/^application-debuggable/m.test(metadata) && !/^package: .* split=/m.test(metadata), '只允许签署隔离演练包')
  challengeKey(dir, passphrase, 'apk', pin, tools)
  const input = Buffer.concat([Buffer.from(passphrase), Buffer.from('\n')])
  try {
    tool(tools, 'java', ['-jar', join(tools.buildTools, 'lib/apksigner.jar'), 'sign',
      '--ks', join(dir, apkName), '--ks-type', 'PKCS12', '--ks-key-alias', alias, '--ks-pass', 'stdin',
      '--v1-signing-enabled', 'false', '--v2-signing-enabled', 'true',
      '--v3-signing-enabled', 'false', '--v4-signing-enabled', 'false', '--min-sdk-version', '26',
      '--out', destination, aligned], input)
  } finally {
    input.fill(0)
  }
}
