import { randomBytes } from 'node:crypto'
import { checkBinding } from '../repair/registration.mjs'
import { readFile, saveNew } from './io.mjs'
import { parseJson, requireThat, seconds, sha256, stringify } from './json.mjs'
import { challengeKey, initKey, keyPin, loadKey, readPass, restoreKey } from './keys.mjs'
import { initLedger, readLedger, renewManifest, signBuild, verifyOrdinaryReceipt } from './offline.mjs'
import { checkAppMode, parsePin, signBuildApproval } from './protocol.mjs'

const config = path => parseJson(readFile(path))
const passwords = []
function unlock() {
  const bytes = readPass()
  passwords.push(bytes)
  return bytes
}

function keyCommand(cmd, args) {
  const [role, dir] = args
  const length = { init: 2, challenge: 3, restore: 4, backup: 5 }[cmd]
  requireThat(args.length === length + (role === 'apk' ? 1 : 0), '参数数量不符')
  const tools = role === 'apk' ? config(args.at(-1)) : undefined
  const pass = unlock()
  if (cmd === 'init') return { role, pin: initKey(dir, pass, role, tools) }
  const pin = args[length - 1]
  if (cmd === 'challenge') return challengeKey(dir, pass, role, pin, tools)
  return args.slice(2, length - 1).map(dest => restoreKey(dir, dest, pass, role, pin, tools))
}

function buildRequest({ trust, ledger }, mode, receipt, seq, role, path) {
  requireThat(/^[1-9]\d{0,18}$/.test(seq), '无效序号')
  const previous = readLedger(ledger, trust).records.at(-1)
  const sequence = BigInt(seq)
  requireThat(sequence <= 9223372036854775807n && sequence > (previous?.sequence ?? 0n), '序号不递增或越界')
  const { sourceCommit, applicationId, apiOrigin, versionName, versionCode, signerSha256,
    trustEpoch, taskId, approvalId } = verifyOrdinaryReceipt(receipt, trust)
  const issuedAt = seconds()
  const request = {
    schema: 1, keyId: parsePin(trust.signingApprovalKey).id, action: mode, environment: 'isolated',
    jobId: taskId, approvalId, receiptSha256: sha256(receipt), sourceCommit, applicationId, apiOrigin,
    channel: 'stable', versionName, versionCode, signerSha256, trustEpoch, sequence,
    manifestKeyId: parsePin(trust.manifestKeys[role === 'manifest' ? 0 : 1]).id, issuedAt, expiresAt: issuedAt + 600,
  }
  if (mode === 'renew') {
    requireThat(previous?.status === 'signed' && previous.receiptSha256 === request.receiptSha256, '须续期最近同一成品')
    request.previousManifestSha256 = previous.manifestSha256
    request.approvalId = randomBytes(16).toString('hex')
  }
  const raw = stringify(request)
  saveNew(path, raw)
  return { request, sha256: sha256(raw) }
}

function run(cmd, args) {
  if (['init', 'backup', 'restore', 'challenge'].includes(cmd)) return keyCommand(cmd, args)
  if (cmd === 'approve') {
    const [dir, path, digest, out] = args
    const raw = readFile(path)
    requireThat(args.length === 4 && sha256(raw) === digest, '未独立核实签包范围')
    const request = parseJson(raw)
    checkAppMode(request, false)
    requireThat(request.keyId === parsePin(keyPin(dir, 'approval')).id, '审批公钥不匹配')
    const signed = signBuildApproval(request, loadKey(dir, unlock(), 'approval'))
    saveNew(out, signed)
    return { sha256: sha256(signed) }
  }
  const [path, source, authorization, role, apk] = args
  const settings = config(path)
  checkBinding({}, settings, settings.trust)
  checkAppMode(settings.trust, false)
  const { trust, ledger, tools, apkDir, manifestDir, reserveDir } = settings
  if (args.length === 1 && cmd === 'init-ledger') {
    initLedger(ledger, trust)
    return { initialized: true }
  }
  if (args.length === 1 && cmd === 'inspect') {
    return readLedger(ledger, trust).records.map(({ sequence, status, versionCode, manifestSha256, expiresAt }) => {
      const days = Math.ceil((expiresAt - seconds()) / 86400)
      const reminder = !expiresAt ? '核对中断' : days <= 0 ? '已过期' : days <= 7 ? '7 天内到期' : days <= 30 ? '30 天内到期' : ''
      return { sequence, status, versionCode, manifestSha256, expiresAt, reminder }
    })
  }
  requireThat(['manifest', 'reserve'].includes(role), '清单钥用途无效')
  const receipt = readFile(source)
  if (args.length === 5 && ['request', 'renew-request'].includes(cmd)) {
    return buildRequest({ trust, ledger }, cmd === 'request' ? 'sign' : 'renew', receipt, authorization, role, apk)
  }
  requireThat(cmd === 'sign' && args.length === 5 || cmd === 'renew' && args.length === 4, '指令参数无效')
  const input = { ledger, trust, tools, role, receipt, approval: readFile(authorization),
    manifestDir: role === 'manifest' ? manifestDir : reserveDir, manifestPass: unlock() }
  const directory = cmd === 'sign' ? signBuild({ ...input, apk, apkDir, apkPass: unlock() }) : renewManifest(input)
  return { directory }
}

try {
  console.log(stringify(run(process.argv[2], process.argv.slice(3))))
} catch {
  console.error('隔离签名操作失败。核对输入、密钥用途、账本与工具版本，禁止重复使用已占用的任务、版本或序号。')
  process.exitCode = 1
} finally {
  for (const pass of passwords) pass.fill(0)
}
