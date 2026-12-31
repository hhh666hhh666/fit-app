import { mkdirSync, mkdtempSync, writeFileSync, linkSync, rmSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import test from 'node:test'
import assert from 'node:assert/strict'
import { collect, singleArtifact, treeDigest } from './collector.mjs'

test('冻结交接拒绝错误文件、多包、硬链接、旧输出与源码变化', t => {
  const dir = mkdtempSync(join(tmpdir(), 'fit-source-'))
  t.after(() => rmSync(dir, { recursive: true, force: true }))
  const name = 'one.apk'
  const file = join(dir, name)
  assert.throws(() => singleArtifact(dir, name))
  assert.throws(() => collect({ directory: dir, target: dir, approved: {}, before: 'x', after: 'y' }), /源码/)
  writeFileSync(file, 'one')
  const sum = treeDigest(dir)
  assert.equal(singleArtifact(dir, name).toString(), 'one')
  assert.throws(() => collect({ target: dir }), /已有/)
  writeFileSync(file, 'two')
  assert.notEqual(treeDigest(dir), sum)
  const profile = join(dir, 'baselineProfiles/0')
  mkdirSync(profile, { recursive: true })
  writeFileSync(join(profile, 'one.dm'), 'profile')
  assert.equal(singleArtifact(dir, name).toString(), 'two')
  writeFileSync(join(profile, 'other.apk'), 'other')
  assert.throws(() => singleArtifact(dir, name))
  rmSync(join(profile, 'other.apk'))
  linkSync(file, join(dir, 'output-metadata.json'))
  assert.throws(() => singleArtifact(dir, name))
  assert.throws(() => treeDigest(dir))
  writeFileSync(join(dir, 'another.apk'), 'two')
  assert.throws(() => singleArtifact(dir, name))
})
