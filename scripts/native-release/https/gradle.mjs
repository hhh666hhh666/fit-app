// H01 tests the actual Gradle configuration phase. Never install or sign these inputs.
import assert from 'node:assert/strict'
import { spawnSync } from 'node:child_process'
import { mkdtempSync, readFileSync, rmSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join, resolve } from 'node:path'
import { id } from '../control/storage.mjs'
import { saveNew } from '../sign/io.mjs'
import { sha256 } from '../sign/json.mjs'
import { httpsApp, ordinaryApp } from '../sign/protocol.mjs'
import { createHttpsFixture } from './fixture.mjs'

const android = resolve(import.meta.dirname, '../../../android-native')
const vector = name => readFileSync(join(import.meta.dirname, '../vectors', name), 'utf8').trim()
const apiOrigin = 'https://127.0.0.1:18443'
const roundId = id()

function run(label, args, expected) {
  const result = spawnSync(join(process.env.JAVA_HOME, 'bin/java'), [
    '-classpath', 'gradle/wrapper/gradle-wrapper.jar', 'org.gradle.wrapper.GradleWrapperMain',
    '--offline', '--no-daemon', '--no-build-cache', '--no-configuration-cache', '--max-workers=2',
    '--console=plain', '--dry-run', '-Dorg.gradle.jvmargs=-Xmx1024m -Dfile.encoding=UTF-8', ...args,
  ], { cwd: android, windowsHide: true, encoding: 'utf8', timeout: 180000 })
  assert(!result.error && !result.signal, label + ' 构建工具不可用')
  const output = result.stdout + result.stderr
  assert(expected ? result.status === 1 && output.includes(expected) :
    result.status === 0 && output.includes(':app:assembleUpdateTest SKIPPED'), label + ' 未命中预期构建检查')
  console.log('H01 Gradle OK', label)
}

const work = mkdtempSync(join(tmpdir(), 'fit-https-inputs-'))
try {
  const fixture = createHttpsFixture(work, { roundId, apiOrigin })
  fixture.key.fill(0)
  const path = join(work, 'isolated-https.json')
  saveNew(path, fixture.raw)
  const { signerSha256 } = JSON.parse(vector('meta.json'))
  const properties = 'apiOrigin=' + apiOrigin + '\nsignerSha256=' + signerSha256 +
    '\nmanifestKeys=' + vector('keys.txt') + '\ntrustEpoch=1\n'
  const file = join(work, 'pins.properties')
  saveNew(file, properties)
  const task = ':app:assembleUpdateTest'
  const role = '-PupdateTestRepairRole=A'
  const pins = '-PupdateTestTrust=' + file
  const config = ['-PupdateTestHttps=' + path, '-PupdateTestHttpsRound=' + roundId]
  const digest = '-PupdateTestHttpsSha256='
  const approved = [...config, digest + fixture.httpsSha256]
  run('positive', [pins, role, ...approved, task])
  run('same-origin-legacy', [pins, role, task])
  run('override-id', [pins, '-PupdateTestApplicationId=' + httpsApp, task], '演练构建参数不符')
  run('wrong-version', [pins, role, '-PupdateTestCode=3', ...approved, task], '演练角色、版本、代次或修复计划不符')
  const nonlocal = join(work, 'nonlocal.properties')
  saveNew(nonlocal, properties.replace('127.0.0.1', '10.0.2.2'))
  run('wrong-origin', ['-PupdateTestTrust=' + nonlocal, role, ...approved, task], '隔离 HTTPS 必须指定')
  const legacy = join(work, 'old-https.json')
  const changed = JSON.stringify({ ...JSON.parse(fixture.raw), applicationId: ordinaryApp })
  saveNew(legacy, changed)
  run('old-identity', [pins, role, '-PupdateTestHttps=' + legacy, '-PupdateTestHttpsRound=' + roundId,
    digest + sha256(changed), task], 'HTTPS 描述格式、轮次或目标无效')
  // The configuration check only consumes the plan header. This old scope must fail before packaging.
  const epoch2 = join(work, 'epoch2.properties'), plan = join(work, 'old-plan.json')
  saveNew(epoch2, properties.replace('trustEpoch=1', 'trustEpoch=2'))
  saveNew(plan, JSON.stringify({ schema: 1, id: id(), scope: apiOrigin + '/' + ordinaryApp + '/stable',
    signerSha256, oldEpoch: 1, newEpoch: 2, repairVersion: 3 }))
  run('old-plan', ['-PupdateTestTrust=' + epoch2, '-PupdateTestRepairRole=B', '-PupdateTestCode=3',
    '-PupdateTestRepairPlan=' + plan, ...approved, task], '修复计划与演练目标不符')
  run('wrong-task', [pins, role, ...approved, ':app:assembleDebug'], '隔离 HTTPS 输入仅供专用')
  run('missing-hash', [pins, role, ...config, task], '隔离 HTTPS 必须指定')
  run('ordinary-mode', [pins, ...approved, task], '隔离 HTTPS 必须指定')
  run('wrong-hash', [pins, role, ...config, digest + '0'.repeat(64), task], 'HTTPS 描述与登记摘要不符')
  const misplaced = join(work, 'misplaced.properties')
  saveNew(misplaced, properties + 'httpsSha256=' + fixture.httpsSha256 + '\n')
  for (const mode of [[], [role]]) {
    run(mode.length ? 'wrong-file-A' : 'wrong-file-ordinary',
      ['-PupdateTestTrust=' + misplaced, ...mode, task], '演练公开配置字段不符')
  }
} finally {
  rmSync(work, { recursive: true, force: true, maxRetries: 3 })
}
