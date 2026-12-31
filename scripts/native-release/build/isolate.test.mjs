import test from 'node:test'
import { generateKeyPairSync } from 'node:crypto'
import assert from 'node:assert/strict'
import { mkdirSync, mkdtempSync, rmSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { treeDigest } from './collector.mjs'
import { argumentsFor, checkPlan, recipeDigest } from './isolate.mjs'
import { sha256, stringify } from '../sign/json.mjs'

function pin(id) {
  return id + ':' + generateKeyPairSync('ec', { namedCurve: 'prime256v1' }).publicKey
    .export({ format: 'der', type: 'spki' }).toString('base64')
}
test('离线任务固定提交、工具、依赖与空挂载点。拒绝混入产物、失败 CI 及重复任务', t => {
  const root = mkdtempSync(join(tmpdir(), 'fit-isolate-'))
  t.after(() => rmSync(root, { recursive: true, force: true }))
  const [source, dependencies, tasks, ciEvidence] = ['src', 'seed', 'jobs', 'ci'].map(n => join(root, n))
  for (const dir of [dependencies, tasks, ...['build', '.kotlin', 'app/build'].map(d => join(source, 'android-native', d))]) {
    mkdirSync(dir, { recursive: true })
  }
  const head = '1'.repeat(40)
  writeFileSync(ciEvidence, 'ci')
  const plan = {
    source, dependencies, tasks, ciEvidence, schema: 1, environment: 'isolated', repository: 'hhh666hhh666/fit-app',
    branch: 'master', channel: 'stable', head, ciResult: 'success', mergedCommit: head, ciCommit: head, ciRun: '1',
    recipeSha256: recipeDigest, taskId: '1'.repeat(32), approvalId: '2'.repeat(32),
    sourceSha256: treeDigest(source), dependenciesSha256: treeDigest(dependencies), environmentSha256: sha256('img'),
    ciEvidenceSha256: sha256('ci'), versionCode: 2, versionName: '0.1.2', image: 'sha256:' + sha256('img'),
    trust: { applicationId: 'com.fitapp.nativeapp.updateTest', apiOrigin: 'https://updates.test.invalid',
      signerSha256: sha256('apk'), trustEpoch: 1, manifestKeys: [pin('main'), pin('spare')],
      receiptKey: pin('receipt'), signingApprovalKey: pin('sign'), approvalKey: pin('activate') },
  }
  const check = p => checkPlan(p, sha256(stringify(p)))
  const job = check(plan)
  const args = argumentsFor(plan, job, 1000, 1000)
  for (const flag of ['--network=none', '--pull=never', '--read-only', '--cap-drop=ALL']) assert(args.includes(flag))
  assert.throws(() => argumentsFor(plan, job, 0, 0))
  assert.throws(() => checkPlan(plan, ''))
  for (const bad of [{ ciResult: 'failure' }, { ciCommit: '2'.repeat(40) }, { image: 'latest' },
    { environment: 'production' }, { dependenciesSha256: head + head.slice(0, 24) }]) {
    assert.throws(() => check({ ...plan, ...bad }))
  }
  mkdirSync(job)
  assert.throws(() => check(plan), /任务号已用/)
  writeFileSync(join(source, 'android-native/app/build/old.apk'), 'old')
  assert.throws(() => check({ ...plan, taskId: '3'.repeat(32) }), /挂载点/)
})
