import {
  closeSync, constants, existsSync, fstatSync, fsyncSync, lstatSync, mkdirSync, openSync,
  readSync, realpathSync, writeFileSync,
} from 'node:fs'
import { dirname, isAbsolute, join, relative, resolve } from 'node:path'
import { spawnSync } from 'node:child_process'
import { requireThat } from './json.mjs'

export function checkDirectory(dir) {
  requireThat(isAbsolute(dir) && lstatSync(dir).isDirectory() && !relative(realpathSync(dir), resolve(dir)),
    '目录须为无链接的绝对路径')
}

export function newPrivateDir(dir) {
  checkDirectory(dirname(dir))
  for (let here = resolve(dir); dirname(here) !== here; here = dirname(here)) {
    requireThat(!existsSync(join(here, '.git')), '密钥和账本须存放在仓库外')
  }
  mkdirSync(dir, { mode: 0o700 })
}

export function checkFile(path, max) {
  checkDirectory(dirname(resolve(path)))
  const info = lstatSync(path)
  requireThat(info.isFile() && info.nlink === 1 && info.size > 0 && info.size <= max, '文件无效、链接或超限')
  return info
}

export function readFile(path, max = 32768) {
  const info = checkFile(path, max)
  const fd = openSync(path, constants.O_RDONLY | (constants.O_NOFOLLOW ?? 0) | (constants.O_NONBLOCK ?? 0))
  try {
    const file = fstatSync(fd)
    requireThat(file.isFile() && file.nlink === 1 && file.dev === info.dev && file.ino === info.ino
      && file.size === info.size, '文件已变更')
    const bytes = Buffer.allocUnsafe(file.size)
    for (let offset = 0; offset < bytes.length;) {
      const n = readSync(fd, bytes, offset, bytes.length - offset)
      requireThat(n > 0, '读取长度不符')
      offset += n
    }
    const after = fstatSync(fd)
    requireThat(after.size === file.size && after.mtimeMs === file.mtimeMs && after.nlink === 1, '读取时文件已变更')
    return bytes
  } finally {
    closeSync(fd)
  }
}

export function syncDir(dir) {
  // Node cannot open directory handles for fsync on Windows.
  if (process.platform === 'win32') return
  const fd = openSync(dir, 'r')
  try { fsyncSync(fd) } finally { closeSync(fd) }
}

export function saveNew(path, bytes) {
  checkDirectory(dirname(resolve(path)))
  const fd = openSync(path, 'wx', 0o600)
  try {
    writeFileSync(fd, bytes)
    fsyncSync(fd)
  } finally {
    closeSync(fd)
  }
  syncDir(dirname(path))
}

// Never use a shell, PATH, candidate classes or inherited Java startup options.
export function tool(tools, name, args, input) {
  const jdk = name === 'java' || name === 'keytool'
  const root = jdk ? tools.javaHome : tools.buildTools
  requireThat(isAbsolute(root), '工具目录须为绝对路径')
  const path = join(root, jdk ? 'bin' : '', name + (process.platform === 'win32' ? '.exe' : ''))
  const { status, stdout } = spawnSync(path, args, {
    input, encoding: 'utf8', windowsHide: true, timeout: 120000, maxBuffer: 1024 * 1024,
    cwd: root, env: { SystemRoot: process.env.SystemRoot, LANG: 'C.UTF-8' },
  })
  requireThat(status === 0, name + ' 执行失败')
  return stdout
}

export function probe(tools, action, path, input) {
  return tool(tools, 'java', ['--class-path', import.meta.dirname, join(import.meta.dirname, 'Probe.java'),
    action, resolve(path)], input).trim()
}
