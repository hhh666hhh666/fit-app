// Install this runner and its dependencies separately from the candidate checkout.
import { execFileSync } from 'node:child_process'
import { existsSync, mkdirSync, readdirSync, realpathSync } from 'node:fs'
import { basename, join, resolve } from 'node:path'
import { pathToFileURL } from 'node:url'
import { checkDirectory, newPrivateDir, readFile, saveNew } from '../sign/io.mjs'
import { parseJson, requireThat, sha256, stringify } from '../sign/json.mjs'
import { collect, treeDigest } from './collector.mjs'
import { loadKey, readPass } from '../sign/keys.mjs'
import { checkTrust } from '../sign/protocol.mjs'

const command = `set -eu
umask 077
mkdir -p "$GRADLE_USER_HOME" /private/home /private/tmp
cp -R /seed/. "$GRADLE_USER_HOME"
cd /src/android-native
exec ./gradlew --offline --no-daemon --no-build-cache --no-configuration-cache \\
  --project-cache-dir /private/project -Pkotlin.compiler.execution.strategy=in-process \\
  -Duser.home=/private/home -Djava.io.tmpdir=/private/tmp \\
  -PfitApi=https://updates.test.invalid/api -PupdateTestTrust=/pins.properties -PupdateTestCode="$CODE" \\
  :app:testReleaseUnitTest :app:lintRelease :app:assembleRelease :app:testUpdateTestUnitTest :app:assembleUpdateTest`

export const recipeDigest = sha256(command)
const validHash = value => typeof value === 'string' && /^[a-f0-9]{64}$/.test(value)
const decision = (plan, approvalHash) => {
  requireThat(plan.schema === 1 && plan.environment === 'isolated' && plan.repository === 'hhh666hhh666/fit-app'
    && plan.branch === 'master' && plan.channel === 'stable' && plan.ciResult === 'success'
    && plan.mergedCommit === plan.head && plan.head === plan.ciCommit && /^[a-f0-9]{40}$/.test(plan.head)
    && /^[1-9]\d*$/.test(plan.ciRun) && plan.recipeSha256 === recipeDigest
    && [plan.taskId, plan.approvalId].every(value => /^[a-f0-9]{32}$/.test(value))
    && [plan.sourceSha256, plan.dependenciesSha256, plan.environmentSha256, plan.ciEvidenceSha256].every(validHash)
    && Number.isSafeInteger(plan.versionCode) && plan.versionCode > 0 && plan.versionCode <= 2100000000
    && plan.versionName === '0.1.' + plan.versionCode && plan.image === 'sha256:' + plan.environmentSha256,
  '隔离构建批准不完整或目标有误')
  checkTrust(plan.trust)
  requireThat(plan.trust.receiptKey && plan.trust.manifestKeys.length === 2
    && plan.trust.signingApprovalKey && plan.trust.approvalKey, '缺少独立公钥')
  requireThat(approvalHash === sha256(stringify(plan)), '须在受控端独立核对任务摘要')
}
const mounts = [
  ['project', '/src/android-native/build'], ['app', '/src/android-native/app/build'],
  ['kotlin', '/src/android-native/.kotlin'], ['private', '/private'],
]
export function argumentsFor(plan, job, uid, gid) {
  requireThat(uid > 0 && gid > 0, '构建使用普通账户')
  const args = ['run', '--rm', '--pull=never', '--read-only', '--network=none', '--cap-drop=ALL',
    '--security-opt=no-new-privileges', '--pids-limit=512', '--user', uid + ':' + gid,
    '--name', 'fit-build-' + plan.taskId, '--tmpfs', '/tmp:rw,nosuid,nodev,size=512m',
    '-e', 'HOME=/private/home', '-e', 'GRADLE_USER_HOME=/private/gradle',
    '-e', 'ANDROID_USER_HOME=/private/android', '-e', 'CODE=' + plan.versionCode]
  function mount(dir, target, ro) {
    requireThat(!/[,\n\r]/.test(dir) && resolve(dir) === dir, '挂载路径必须固定')
    args.push('--mount', 'type=bind,source=' + dir + ',target=' + target + (ro ? ',readonly' : ''))
  }
  mount(plan.source, '/src', true)
  mount(plan.dependencies, '/seed', true)
  mount(join(job, 'pins.properties'), '/pins.properties', true)
  for (const [name, dest] of mounts) mount(join(job, name), dest, false)
  return [...args, '--entrypoint', '/bin/sh', plan.image, '-c', command]
}

export function checkPlan(plan, hash) {
  decision(plan, hash)
  for (const path of [plan.source, plan.dependencies, plan.tasks]) checkDirectory(path)
  const roots = [plan.source, plan.dependencies, plan.tasks].map(path => realpathSync(path) + '/')
  requireThat(!roots.some((p, i) => roots.some((q, j) => i !== j && p.startsWith(q))), '源码、依赖、任务目录必须分离')
  requireThat(!existsSync(join(plan.tasks, plan.taskId)), '任务号已用，不得重跑')
  for (const [, target] of mounts.filter(([, target]) => target.startsWith('/src/'))) {
    const placeholder = join(plan.source, target.slice(5))
    checkDirectory(placeholder)
    requireThat(readdirSync(placeholder).length === 0, '挂载点必须预留为空目录')
  }
  requireThat(!existsSync(join(plan.source, 'android-native/local.properties')) &&
    !existsSync(join(plan.source, '.git')), '拒绝本地配置与可变检出')
  requireThat(treeDigest(plan.source) === plan.sourceSha256 &&
    treeDigest(plan.dependencies) === plan.dependenciesSha256, '源码或依赖摘要不符')
  requireThat(sha256(readFile(plan.ciEvidence, 1024 * 1024)) === plan.ciEvidenceSha256, 'CI 凭证有变')
  return join(plan.tasks, plan.taskId)
}

export function run(plan, approved, receiptKey) {
  requireThat(process.platform === 'linux', '仅供独立 Linux 构建端使用')
  const job = checkPlan(plan, approved)
  newPrivateDir(job)
  saveNew(join(job, 'plan.json'), stringify(plan))
  const { apiOrigin, manifestKeys, trustEpoch, applicationId, signerSha256 } = plan.trust
  saveNew(join(job, 'pins.properties'), 'apiOrigin=' + apiOrigin + '\nmanifestKeys=' + manifestKeys.join(',')
    + '\ntrustEpoch=' + trustEpoch + '\nsignerSha256=' + signerSha256 + '\n')
  for (const [name] of mounts) mkdirSync(join(job, name), { mode: 0o700 })
  const argv = argumentsFor(plan, job, process.getuid(), process.getgid())
  execFileSync('/usr/bin/docker', argv, { stdio: ['ignore', 'ignore', 'ignore'], timeout: 1800000,
    env: { PATH: '/usr/bin:/bin', HOME: '/nonexistent' } })
  // Host-side output after container exit. No candidate process has the key or handoff mount.
  const directory = join(job, 'app/outputs/apk/updateTest')
  checkDirectory(directory)
  const target = join(job, 'handoff')
  mkdirSync(target, { mode: 0o700 })
  const { versionCode, versionName, taskId, approvalId, ciRun, dependenciesSha256, environmentSha256, sourceSha256 } = plan
  requireThat(treeDigest(plan.dependencies) === dependenciesSha256, '依赖在构建期间改变')
  const after = treeDigest(plan.source)
  const pass = readPass()
  try {
    const privateKey = loadKey(receiptKey, pass, 'receipt')
    collect({ directory, target, privateKey, before: sourceSha256, after, approved: {
      schema: 1, taskId, approvalId, ciRun, keyId: plan.trust.receiptKey.split(':')[0], sourceSha256,
      sourceCommit: plan.head, dependenciesSha256, environmentSha256, recipeSha256: recipeDigest,
      applicationId, versionCode, versionName, minSdk: 26, apiOrigin, signerSha256, trustEpoch, notes: plan.notes,
    } })
  } finally { pass.fill(0) }
  return { task: basename(job), result: 'collected' }
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  try {
    const [path, flag, digest, keyDir] = process.argv.slice(2)
    if (!path) console.log('隔离配方 SHA-256', recipeDigest)
    else {
      const plan = parseJson(readFile(path))
      if (!flag) {
        const summary = { source: plan.head, version: plan.versionName, channel: plan.channel,
          origin: plan.trust.apiOrigin, signer: plan.trust.signerSha256, task: plan.taskId, sha256: sha256(stringify(plan)) }
        console.log(stringify(summary))
      } else {
        requireThat(flag === '--execute', '未知操作')
        console.log(stringify(run(plan, digest, keyDir)))
      }
    }
  } catch (error) {
    console.error('隔离任务未交接，请核对批准、环境和任务状态。')
    process.exitCode = 1
  }
}
