import {
  chmodSync, closeSync, constants, existsSync, fchmodSync, fstatSync, fsyncSync, lstatSync, mkdirSync,
  mkdtempSync, openSync, readSync, readdirSync, renameSync, rmdirSync, statfsSync, unlinkSync, writeFileSync,
} from 'node:fs'
import { createHash, randomBytes } from 'node:crypto'
import { dirname, isAbsolute, join, resolve } from 'node:path'
import { DatabaseSync } from 'node:sqlite'
import { httpsBinding } from '../repair/registration.mjs'
import { newPrivateDir, syncDir } from '../sign/io.mjs'
import { parseJson, requireThat, sha256, stringify } from '../sign/json.mjs'

export { syncDir }

const MAX_STATE = 8 * 1024 * 1024
const MAX_APK = 256 * 1024 * 1024
const publication = ['app.apk', 'manifest.json']
const bundle = [...publication, 'candidate.json', 'receipt.json']
export const id = () => randomBytes(16).toString('hex')
export const digest = value => sha256(stringify(value))

// All paths belong to the validator. Handoff directories must be frozen before import.
export function directory(path) {
  requireThat(isAbsolute(path), '需要绝对路径')
  for (let dir = resolve(path); ; dir = dirname(dir)) {
    const stat = lstatSync(dir)
    requireThat(stat.isDirectory() && !stat.isSymbolicLink(), '拒绝目录链接')
    if (dir === dirname(dir)) return
  }
}

function regularFile(path, limit, visit) {
  directory(dirname(path))
  const before = lstatSync(path)
  requireThat(before.isFile() && before.nlink === 1 && before.size > 0 && before.size <= limit, '文件类型或长度错误')
  const fd = openSync(path, constants.O_RDONLY | (constants.O_NOFOLLOW ?? 0) | (constants.O_NONBLOCK ?? 0))
  try {
    const stat = fstatSync(fd)
    requireThat(stat.isFile() && stat.dev === before.dev && stat.ino === before.ino &&
      stat.nlink === 1 && stat.size === before.size, '文件已被替换')
    const chunk = Buffer.alloc(Math.min(limit, 128 * 1024))
    let total = 0
    while (true) {
      const n = readSync(fd, chunk)
      if (!n) break
      total += n
      requireThat(total <= before.size, '文件增长')
      visit(chunk.subarray(0, n))
    }
    requireThat(total === before.size && fstatSync(fd).mtimeMs === stat.mtimeMs, '文件读取不完整')
    return total
  } finally {
    closeSync(fd)
  }
}

export function read(path, limit = 32 * 1024) {
  const parts = []
  regularFile(path, limit, part => parts.push(Buffer.from(part)))
  return Buffer.concat(parts)
}

export function apkDigest(path) {
  const hash = createHash('sha256')
  const apkBytes = regularFile(path, MAX_APK, chunk => hash.update(chunk))
  return { apkSha256: hash.digest('hex'), apkBytes }
}

function writeNew(path, mode, write) {
  const fd = openSync(path, 'wx', mode)
  try {
    write(fd)
    if (process.platform !== 'win32') fchmodSync(fd, mode)
    fsyncSync(fd)
  } finally {
    closeSync(fd)
  }
}

export function copyBundle(source, target, publish = false) {
  directory(source)
  const files = publish ? publication : bundle
  if (!publish) requireThat(readdirSync(source).length === files.length, '应当只交接四个文件')
  const { bavail, bsize } = statfsSync(target)
  requireThat(bavail * bsize >= lstatSync(join(source, 'app.apk')).size + MAX_STATE, '没有足够的可用空间')
  for (const file of files) {
    writeNew(join(target, file), publish ? 0o440 : 0o400, fd => {
      regularFile(join(source, file), file === 'app.apk' ? MAX_APK : 32768, chunk => writeFileSync(fd, chunk))
    })
  }
  syncDir(target)
}

export function dropHandoff(temp) {
  directory(temp)
  for (const name of bundle) {
    const file = join(temp, name)
    if (existsSync(file)) unlinkSync(file)
  }
  rmdirSync(temp)
}

const vaults = new Map([[false, 'private'], [true, 'private-repair'], ['https', 'private-repair-https']])

export function paths(root, repair = false) {
  requireThat(vaults.has(repair), '通道模式无效')
  const api = join(root, 'public')
  const releases = join(api, 'releases')
  // Each generation of tools must find its own vault before taking the writer lock.
  const vault = join(root, vaults.get(repair))
  const state = join(api, 'state.json')
  return { root, api, vault, releases, state }
}

export const repairPaths = (root, reg) => paths(root, httpsBinding(reg).httpsSha256 ? 'https' : true)

export function checkVault({ root, vault }) {
  for (const name of vaults.values()) {
    const path = join(root, name)
    requireThat(path === vault || !existsSync(path), '禁止混用通道目录')
  }
}

export function initialize({ root, api, releases, vault }) {
  directory(dirname(root))
  newPrivateDir(root)
  mkdirSync(vault, { mode: 0o700 })
  mkdirSync(api, { mode: 0o710 })
  mkdirSync(releases, { mode: 0o710 })
  if (process.platform !== 'win32') {
    chmodSync(api, 0o710)
    chmodSync(releases, 0o710)
  }
  for (const dir of [releases, api, root, dirname(root)]) syncDir(dir)
}

export function exclusive({ root, vault, api, releases }, fn) {
  checkVault({ root, vault })
  for (const dir of [vault, api, releases]) directory(dir)
  requireThat([api, releases].every(dir => lstatSync(dir).dev === lstatSync(vault).dev), '暂存和交付必须在同一文件系统')
  // No state in SQLite. The OS releases this advisory writer lock even after SIGKILL.
  const lock = new DatabaseSync(join(vault, 'lock.sqlite'))
  try {
    lock.exec('BEGIN IMMEDIATE')
    return fn()
  } finally {
    lock.close()
  }
}

export function load(path) {
  const { checksum, ...data } = parseJson(read(path, MAX_STATE))
  requireThat(digest(data) === checksum, '通道状态损坏')
  return data
}

export function loadCurrent(paths, expected) {
  checkVault(paths)
  const { snapshotSha256, ...view } = load(paths.state)
  requireThat(typeof snapshotSha256 === 'string' && /^[a-f0-9]{64}$/.test(snapshotSha256), '缺失账本摘要')
  requireThat(expected === undefined || snapshotSha256 === expected, '通道前态与登记不符')
  const bytes = read(join(paths.vault, 'snapshot-' + snapshotSha256), MAX_STATE)
  requireThat(sha256(bytes) === snapshotSha256, '账本摘要不符')
  const { viewSha256, ...privateState } = parseJson(bytes)
  requireThat(viewSha256 === digest(view) && view.pending === (privateState.pending ? true : null) &&
    !Object.keys(privateState).some(k => k !== 'pending' && Object.hasOwn(view, k)), '通道与账本不一致')
  return { ...view, ...privateState }
}

// The sole committed pointer is public/state.json. Its digest binds a pre-synced
// immutable private snapshot. Readers never receive old pointers or challenge details.
export function commit(paths, data, fault) {
  checkVault(paths)
  const { schema, paused, current, authEpoch, audience, generation, pending, ...details } = data
  const view = { schema, paused, current, authEpoch, audience, generation, pending: pending ? true : null }
  const snapshot = Buffer.from(stringify({ ...details, pending, viewSha256: digest(view) }))
  const snapshotSha256 = sha256(snapshot)
  const publicState = { ...view, snapshotSha256 }
  const raw = Buffer.from(stringify({ ...publicState, checksum: digest(publicState) }))
  requireThat(raw.length <= MAX_STATE && snapshot.length <= MAX_STATE - (paused ? 0 : 65536), '通道状态过大')
  const dest = join(paths.vault, 'snapshot-' + snapshotSha256)
  if (existsSync(dest)) {
    requireThat(read(dest, MAX_STATE).equals(snapshot), '账本快照冲突')
  } else {
    const file = join(paths.vault, 'commit-' + id())
    writeNew(file, 0o600, fd => writeFileSync(fd, snapshot))
    renameSync(file, dest)
  }
  syncDir(paths.vault)
  const temp = join(paths.vault, 'commit-' + id())
  writeNew(temp, 0o640, fd => writeFileSync(fd, raw))
  fault('before-commit', snapshotSha256)
  renameSync(temp, paths.state)
  fault('after-commit', snapshotSha256)
  syncDir(paths.api)
  syncDir(paths.vault)
  return snapshotSha256
}

export function saveScope({ vault }, audienceId, grants) {
  writeNew(join(vault, audienceId), 0o600, fd => writeFileSync(fd, stringify(grants)))
  syncDir(vault)
}

// Move obsolete or uncommitted releases out of the mount. Open file descriptions
// continue to refer to their bytes until the corresponding streams finish.
function retire({ releases, vault }, current) {
  for (const name of readdirSync(releases)) {
    if (name === current?.sequence.toString()) continue
    requireThat(/^[1-9]\d{0,18}$/.test(name), '交付目录存在未知文件')
    renameSync(join(releases, name), join(vault, 'retired-' + id()))
    syncDir(releases)
    syncDir(vault)
  }
}

export function quarantine(paths) {
  // Do not let the reader serve a valid-looking pointer whose private ledger was lost.
  if (existsSync(paths.state)) {
    renameSync(paths.state, join(paths.vault, 'quarantine-' + id()))
    syncDir(paths.api)
    syncDir(paths.vault)
  }
  retire(paths, null)
}

export function reconcile(paths, data) {
  const { vault, state, api } = paths
  const live = 'snapshot-' + load(state).snapshotSha256
  // A previous writer may have died immediately after the pointer rename.
  syncDir(api)
  retire(paths, data.paused ? null : data.current)
  for (const name of readdirSync(vault)) {
    if (/^snapshot-[a-f0-9]{64}$/.test(name) && name !== live) {
      unlinkSync(join(vault, name))
    } else if (/^(?:commit-)?[a-f0-9]{32}$/.test(name) && name !== data.pending?.audienceId) {
      unlinkSync(join(vault, name))
    } else if (/^(?:handoff|release)-[A-Za-z0-9]{6}$/.test(name)) {
      dropHandoff(join(vault, name))
    }
  }
  syncDir(vault)
}

export function publish({ vault, releases }, sequence) {
  const dest = join(releases, String(sequence))
  requireThat(!existsSync(dest), '拒绝覆盖已发布文件')
  const ready = mkdtempSync(join(vault, 'release-'))
  copyBundle(join(vault, 'candidate-' + sequence), ready, true)
  if (process.platform !== 'win32') chmodSync(ready, 0o710)
  syncDir(ready)
  renameSync(ready, dest)
  syncDir(releases)
  syncDir(vault)
}
