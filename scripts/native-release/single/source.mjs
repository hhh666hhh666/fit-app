import { spawnSync } from 'node:child_process'
import { lstatSync, mkdirSync, readdirSync } from 'node:fs'
import { dirname, join, resolve } from 'node:path'
import { treeDigest } from '../build/collector.mjs'
import { checkDirectory, readFile, saveNew } from '../sign/io.mjs'
import { requireThat, sha256, stringify } from '../sign/json.mjs'

const repo = resolve(import.meta.dirname, '../../..')
const verifier = 'scripts/native-release/https/Certificates.java'
const vectors = 'scripts/native-release/vectors'
const files = ['app/build.gradle.kts', 'build.gradle.kts', 'settings.gradle.kts', 'gradle.properties', 'CHANGELOG.md']
const android = [verifier, vectors, ...[...files, 'gradle', 'app/src'].map(path => 'android-native/' + path)]

function git(args, input) {
  const result = spawnSync('git', ['--no-lazy-fetch', '--no-replace-objects', ...args], {
    env: { PATH: process.env.PATH, SystemRoot: process.env.SystemRoot, GIT_TERMINAL_PROMPT: '0' },
    cwd: repo, windowsHide: true, input, maxBuffer: 32 * 1024 * 1024, timeout: 60_000,
  })
  requireThat(result.status === 0, '无法核对本地源码')
  return result.stdout
}

function cleanHead(scope) {
  const head = git(['rev-parse', '--verify', 'HEAD']).toString().trim()
  requireThat(/^[a-f0-9]{40}$/.test(head) &&
    !git(['status', '--porcelain', '--untracked-files=all', '--', ...scope]).length,
  '需要干净的构建源码')
  return head
}

// Read the commit itself. Never carry local.properties, ignored sources, prior APKs or project caches into this run.
function extract(job, paths, scope) {
  checkDirectory(job)
  requireThat(!readdirSync(job).length, '单机构建目录须为空')
  const sourceCommit = cleanHead(scope)
  const entries = git(['ls-tree', '-rz', sourceCommit, '--', ...paths]).toString().split('\0').slice(0, -1)
    .map(line => {
      const match = /^100(?:644|755) blob ([a-f0-9]{40})\t([a-zA-Z0-9_.\/-]+)$/.exec(line)
      requireThat(match && !match[2].split('/').some(part => !part || part === '.' || part === '..'),
        '构建输入须为普通源码文件')
      return { id: match[1], path: join(job, match[2]) }
    })
  const bytes = git(['cat-file', '--batch'], entries.map(e => e.id + '\n').join(''))
  let offset = 0
  for (const { id, path } of entries) {
    const end = bytes.indexOf(10, offset)
    const header = bytes.toString('ascii', offset, end).split(' ')
    const size = Number(header[2])
    offset = end + 1
    requireThat(end >= 0 && header[0] === id && header[1] === 'blob' && Number.isSafeInteger(size) &&
      size >= 0 && bytes[offset + size] === 10, '源码对象不完整')
    mkdirSync(dirname(path), { recursive: true, mode: 0o700 })
    saveNew(path, bytes.subarray(offset, offset + size))
    offset += size + 1
  }
  requireThat(offset === bytes.length, '源码对象数量不符')
  const snapshot = () => sha256(stringify(paths.map(name => {
    const path = join(job, name)
    return [name, lstatSync(path).isDirectory() ? treeDigest(path) : sha256(readFile(path, 1024 * 1024))]
  })))
  const sourceSha256 = snapshot()
  function check() {
    requireThat(snapshot() === sourceSha256 && cleanHead(scope) === sourceCommit, '构建期间源码或检出提交已改变')
  }
  return { sourceCommit, sourceSha256, check }
}

export function extractAndroid(job) {
  const source = extract(job, android, ['android-native', verifier, vectors])
  return { ...source, dependenciesSha256: treeDigest(join(job, 'android-native/gradle')) }
}

export function extractBackend(job) {
  return extract(job, ['backend/pom.xml', 'backend/src/main', 'backend/src/test/resources/fit-service.sql'], ['backend'])
}
