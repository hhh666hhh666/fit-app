import { readdirSync } from 'node:fs'
import { basename, join } from 'node:path'
import { isDeepStrictEqual } from 'node:util'
import { checkDirectory, readFile } from '../sign/io.mjs'
import { parseJson, requireThat, sha256 } from '../sign/json.mjs'
import { apkDigest, loadCurrent, repairPaths } from '../control/storage.mjs'
import { repairLedgerPath } from '../sign/repair-ledger.mjs'
import { checkBinding } from './registration.mjs'

// Both local verifiers authenticate their own originals. While holding the external
// write fence also compare the other side's bytes against the independently anchored
// record. A valid local snapshot alone must never authorize a new delivery.
function original(dir, fields, record) {
  checkDirectory(dir)
  const files = ['app.apk', 'candidate.json', 'manifest.json', 'receipt.json']
  requireThat(isDeepStrictEqual(readdirSync(dir).sort(), files), '对端原件不齐')
  const apk = apkDigest(join(dir, 'app.apk'))
  requireThat(apk.apkBytes === fields.apkBytes && apk.apkSha256 === fields.apkSha256 &&
    sha256(readFile(join(dir, 'manifest.json'))) === fields.manifestSha256 &&
    sha256(readFile(join(dir, 'candidate.json'))) === record.candidateSha256 &&
    sha256(readFile(join(dir, 'receipt.json'))) === record.receiptSha256, '对端归档与外部登记不符')
}

export function checkSigningOriginals(ledger, expected, reg = {}) {
  requireThat(expected, '缺少签名端登记')
  const path = repairLedgerPath(ledger, reg)
  const bytes = readFile(path, 16 * 1024 * 1024)
  requireThat(sha256(bytes) === expected, '对端账本改变')
  const state = parseJson(bytes)
  const { schema, records } = state
  checkBinding(reg, state)
  requireThat(schema === (reg.httpsSha256 ? 3 : 2) && Array.isArray(records) && records.length <= 3, '签名端账本异常')
  const entries = [basename(path)]
  for (const [i, record] of records.entries()) {
    checkBinding(reg, record)
    requireThat(record.sequence === BigInt(20 + i) && record.status === 'signed', '对端有未确认预留')
    entries.push(String(record.sequence))
    original(join(ledger, String(record.sequence)), record, record)
  }
  requireThat(isDeepStrictEqual(readdirSync(ledger).sort(), entries.sort()), '对端存在未核实的锁或占号')
}

export function checkControlOriginals(root, expected, index, verifyAudience, reg = {}) {
  const target = repairPaths(root, reg)
  const state = loadCurrent(target, expected)
  checkBinding(reg, state.repair)
  requireThat(state.repair.schema === (reg.httpsSha256 ? 2 : undefined), '控制端私有模式不符')
  const active = state.current
  const phase = index === 0 ? 'initial' : 'complete'
  requireThat(!state.paused && !state.pending && !state.repair.invalidated && state.repair.phase === phase &&
    Array.isArray(state.versions) && state.versions.length === index && state.audience.length > 0 &&
    (index === 2 ? active?.sequence === 21n : active === null) &&
    readFile(join(target.api, 'migration.ready'), 32).equals(Buffer.from(state.authEpoch)), '签包时通道未就绪')
  verifyAudience(target.api, state.audience, state.authEpoch)
  for (const [i, record] of state.versions.entries()) {
    checkBinding(reg, record)
    requireThat(record.fields.sequence === BigInt(20 + i), '控制端历史顺序不符')
    original(join(target.vault, 'candidate-' + record.fields.sequence), record.fields, record)
  }
  if (active) {
    const dir = join(target.releases, String(active.sequence))
    const b = state.versions.at(-1).fields
    requireThat(b.apkSha256 === active.apkSha256 && b.manifestSha256 === active.manifestSha256 &&
      apkDigest(join(dir, 'app.apk')).apkSha256 === active.apkSha256 &&
      sha256(readFile(join(dir, 'manifest.json'))) === active.manifestSha256, '现行原件损坏')
  }
}
