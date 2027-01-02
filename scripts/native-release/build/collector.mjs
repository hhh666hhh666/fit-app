// Trusted-side helpers. No Gradle, shell command or candidate code runs in the collector.
import { createHash } from 'node:crypto'
import { lstatSync, readdirSync, readFileSync } from 'node:fs'
import { join } from 'node:path'
import { checkDirectory, checkFile, readFile, saveNew } from '../sign/io.mjs'
import { requireThat, seconds, sha256, stringify } from '../sign/json.mjs'
import { checkAppMode, signReceipt, verifyReceipt } from '../sign/protocol.mjs'
import { verifyLocalDrill, verifyUnsigned } from '../sign/apk.mjs'
import { checkOrdinaryRecipe, checkRepairTarget } from './recipe.mjs'

const digest = /^[0-9a-f]{64}$/

// Include names, modes and file content, independent of directory enumeration order.
export function treeDigest(root) {
  checkDirectory(root)
  const hash = createHash('sha256')
  function visit(dir, suffix) {
    for (const name of readdirSync(dir).sort()) {
      requireThat(!/[\x00-\x1f\\]/.test(name), '快照含非法路径')
      const path = join(dir, name)
      const stat = lstatSync(path)
      const file = stat.isFile() && stat.nlink === 1
      requireThat(file || stat.isDirectory(), '拒绝链接、设备及共享文件')
      hash.update(JSON.stringify([suffix + name, stat.mode, file ? sha256(readFileSync(path)) : null]) + '\n')
      if (!file) visit(path, suffix + name + '/')
    }
  }
  visit(root, '')
  return hash.digest('hex')
}

export function singleArtifact(directory, name) {
  checkDirectory(directory)
  const items = readdirSync(directory)
  // AGP may also export baseline profiles next to an otherwise single APK.
  if (items.includes('baselineProfiles')) {
    const profiles = join(directory, 'baselineProfiles')
    checkDirectory(profiles)
    for (const index of readdirSync(profiles)) {
      requireThat(/^[0-9]+$/.test(index), '非预期的配置文件目录')
      const subdir = join(profiles, index)
      checkDirectory(subdir)
      const members = readdirSync(subdir)
      requireThat(members.length === 1 && members[0] === name.replace(/\.apk$/, '.dm'), '非预期的配置文件')
      checkFile(join(subdir, members[0]), 16 * 1024 * 1024)
    }
  }
  if (items.includes('output-metadata.json')) checkFile(join(directory, 'output-metadata.json'), 1024 * 1024)
  requireThat(items.includes(name) && items.every(item =>
    item === name || item === 'output-metadata.json' || item === 'baselineProfiles'),
    '必须只交接一个指定的未签名 APK')
  return readFile(join(directory, name), 268435456)
}

export function collect({ directory, target, approved, before, after, privateKey, trust, tools, repair }) {
  checkDirectory(target)
  requireThat(readdirSync(target).length === 0, '交接目录已有文件')
  requireThat(before === after && before === approved.sourceSha256 && digest.test(before), '源码快照已改变')
  const local = repair === undefined && checkOrdinaryRecipe(approved) === 'local'
    && trust === undefined && tools === undefined
  requireThat(local || (trust && tools), '受控任务需要独立信任配置与完整验包工具')
  if (repair !== undefined) checkRepairTarget(approved, trust, repair)
  else if (!local) checkAppMode(trust, false)
  const apk = singleArtifact(directory, 'app-updateTest-unsigned.apk')
  const payload = {
    ...approved, unsignedBytes: apk.length, unsignedSha256: sha256(apk), issuedAt: seconds(),
  }
  const output = join(target, 'app-updateTest-unsigned.apk')
  saveNew(output, apk)
  if (local) verifyLocalDrill(output, payload)
  else verifyUnsigned(output, payload, trust, tools, repair)
  requireThat(sha256(readFile(output, 268435456)) === payload.unsignedSha256, '移交摘要不符')
  const receipt = signReceipt(payload, privateKey)
  if (trust !== undefined) verifyReceipt(receipt, trust)
  saveNew(join(target, 'receipt.json'), receipt)
  saveNew(join(target, 'evidence.json'), stringify(payload))
  return { apk: output, receipt }
}
