// Install this runner and its dependencies separately from the candidate checkout.
import { execFileSync } from 'node:child_process'
import { existsSync, mkdirSync, readdirSync, realpathSync } from 'node:fs'
import { basename, isAbsolute, join, resolve, sep } from 'node:path'
import { pathToFileURL } from 'node:url'
import { checkDirectory, newPrivateDir, readFile, saveNew } from '../sign/io.mjs'
import { parseJson, requireThat, sha256, stringify } from '../sign/json.mjs'
import { collect, treeDigest } from './collector.mjs'
import { loadKey, readPass } from '../sign/keys.mjs'
import { checkAppMode, checkTrust } from '../sign/protocol.mjs'
import { validatePlan } from '../repair/plan.mjs'
import { commandFor, recipeDigest, repairRecipeDigest, verifyBuildHttps } from './recipe.mjs'

export { recipeDigest }

// The trusted launcher sets these before loading any task. Never use PATH or
// environment variables read from the candidate, the task file or the container.
const hostJava = process.env.JAVA_HOME
const hostSdk = process.env.ANDROID_HOME

export function sourceFields(plan) {
  const { taskId, approvalId, ciRun, sourceSha256, dependenciesSha256, environmentSha256,
    versionCode, versionName, notes } = plan
  const { applicationId, apiOrigin, signerSha256, trustEpoch, receiptKey } = plan.trust
  return {
    schema: 1, taskId, approvalId, ciRun, keyId: receiptKey.split(':')[0], sourceSha256,
    sourceCommit: plan.head, dependenciesSha256, environmentSha256, recipeSha256: plan.recipeSha256,
    applicationId, versionCode, versionName, minSdk: 26, apiOrigin, signerSha256, trustEpoch, notes,
  }
}

export function recipeFor(plan) {
  // Only the host path and repair.httpsSha256 are task inputs. The raw policy
  // and Gradle properties belong to other boundaries and must never be ignored.
  for (const fields of [plan, plan.trust, plan.tools ?? {}]) {
    requireThat(!Object.keys(fields).some(key => key.startsWith('updateTestApplicationId') ||
      key === 'applicationIdSuffix' || (fields !== plan.trust && key === 'applicationId')), '应用标识参数位置错误')
    requireThat(!Object.keys(fields).some(key => key === 'httpsPolicy' || key === 'httpsSha256' ||
      key.startsWith('updateTestHttps') || (fields !== plan && key === 'isolatedHttps')), '隔离 HTTPS 参数位置错误')
  }
  const enabled = Object.hasOwn(plan.repair ?? {}, 'httpsSha256')
  requireThat(Object.hasOwn(plan, 'isolatedHttps') === enabled, '仅隔离 HTTPS 三版任务须提供描述文件')
  if (enabled) {
    requireThat(typeof plan.isolatedHttps === 'string' && isAbsolute(plan.isolatedHttps), '需要 HTTPS 描述绝对路径')
  }
  if (plan.repair !== undefined) return repairRecipeDigest(sourceFields(plan), plan.trust, plan.repair)
  checkAppMode(plan.trust, false)
  return recipeDigest
}

function frozenInputs(plan, javaHome, roots = []) {
  function input(path, name) {
    requireThat(typeof path === 'string' && isAbsolute(path), '需要' + name + '绝对路径')
    const source = realpathSync(path)
    requireThat(!roots.some(dir => source.startsWith(dir)), name + '须独立于源码、依赖和任务目录')
    return readFile(path, 16384)
  }
  let asset, oldKeys, https
  if (plan.repair?.role === 'B') {
    asset = input(plan.repairPlan, '修复计划')
    const repair = validatePlan(asset, plan.trust, plan.repair.planSha256)
    requireThat(repair.normal.payload.sourceCommit === plan.head, '修复计划与本轮源码不符')
    oldKeys = repair.oldKeys
  } else requireThat(!Object.hasOwn(plan, 'repairPlan'), '只有修复版 B 需要计划')
  if (Object.hasOwn(plan, 'isolatedHttps')) {
    https = input(plan.isolatedHttps, 'HTTPS 描述')
    verifyBuildHttps(https, plan.trust, plan.repair, javaHome, oldKeys)
  }
  return { asset, https }
}

const validHash = value => typeof value === 'string' && /^[a-f0-9]{64}$/.test(value)
const decision = (plan, approvalHash) => {
  requireThat(plan.schema === 1 && plan.environment === 'isolated' && plan.repository === 'hhh666hhh666/fit-app'
    && plan.branch === 'master' && plan.channel === 'stable' && plan.ciResult === 'success'
    && plan.mergedCommit === plan.head && plan.head === plan.ciCommit && /^[a-f0-9]{40}$/.test(plan.head)
    && /^[1-9]\d*$/.test(plan.ciRun) && plan.recipeSha256 === recipeFor(plan)
    && [plan.taskId, plan.approvalId].every(value => /^[a-f0-9]{32}$/.test(value))
    && [plan.sourceSha256, plan.dependenciesSha256, plan.environmentSha256, plan.ciEvidenceSha256].every(validHash)
    && Number.isSafeInteger(plan.versionCode) && plan.versionCode > 0 && plan.versionCode <= 2100000000
    && plan.versionName === '0.1.' + plan.versionCode && plan.image === 'sha256:' + plan.environmentSha256,
  '隔离构建批准不完整或目标有误')
  checkTrust(plan.trust)
  requireThat(plan.trust.receiptKey && plan.trust.manifestKeys.length === 2
    && plan.trust.signingApprovalKey && plan.trust.approvalKey, '缺少独立公钥')
  if (plan.repair !== undefined) {
    requireThat(typeof plan.notes === 'string' && plan.notes.trim() &&
      ['javaHome', 'buildTools'].every(name => typeof plan.tools?.[name] === 'string' && isAbsolute(plan.tools[name])),
    '缺少本版说明或受信验包工具')
  }
  requireThat(approvalHash === sha256(stringify(plan)), '须在受控端独立核对任务摘要')
}
const mounts = [
  ['project', '/src/android-native/build'], ['app', '/src/android-native/app/build'],
  ['kotlin', '/src/android-native/.kotlin'], ['private', '/private'],
]
export function argumentsFor(plan, job, uid, gid) {
  requireThat(uid > 0 && gid > 0, '构建使用普通账户')
  requireThat(plan.recipeSha256 === recipeFor(plan), '隔离构建配方与批准不符')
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
  if (plan.repair?.role === 'B') mount(join(job, 'repair-plan.json'), '/repair-plan.json', true)
  if (Object.hasOwn(plan, 'isolatedHttps')) mount(join(job, 'isolated-https.json'), '/isolated-https.json', true)
  for (const [name, dest] of mounts) mount(join(job, name), dest, false)
  return [...args, '--entrypoint', '/bin/sh', plan.image, '-c', commandFor(plan.repair)]
}

function checkToolDirectories(tools, roots) {
  for (const tool of [tools.javaHome, tools.buildTools]) {
    checkDirectory(tool)
    const path = realpathSync(tool) + sep
    requireThat(!roots.some(dir => path.startsWith(dir) || dir.startsWith(path)), '验包工具须独立于源码、依赖和任务目录')
  }
}

// Old ordinary tasks have no tools field in their approved JSON. Resolve only
// the fixed host toolchain, before creating a job or starting a container.
export function legacyHostTools(plan) {
  requireThat(plan.repair === undefined && !Object.hasOwn(plan, 'tools') &&
    plan.recipeSha256 === recipeFor(plan) && hostJava && hostSdk && isAbsolute(hostJava) && isAbsolute(hostSdk),
  '普通任务需要受信宿主 JDK 21 和 Android Build Tools 34.0.0')
  const tools = { javaHome: hostJava, buildTools: join(hostSdk, 'build-tools', '34.0.0') }
  checkToolDirectories(tools, [plan.source, plan.dependencies, plan.tasks].map(path => realpathSync(path) + sep))
  const jdk = readFile(join(hostJava, 'release')).toString('utf8')
  const sdk = readFile(join(tools.buildTools, 'source.properties')).toString('utf8')
  requireThat(/^JAVA_VERSION="21(?:[.+-][^"]*)?"$/m.test(jdk) && /^Pkg\.Revision\s*=\s*34\.0\.0\s*$/m.test(sdk),
    '受信宿主验包工具版本不符')
  return tools
}

export function checkPlan(plan, hash) {
  decision(plan, hash)
  for (const path of [plan.source, plan.dependencies, plan.tasks]) checkDirectory(path)
  const roots = [plan.source, plan.dependencies, plan.tasks].map(path => realpathSync(path) + sep)
  requireThat(!roots.some((p, i) => roots.some((q, j) => i !== j && p.startsWith(q))), '源码、依赖、任务目录必须分离')
  if (plan.tools !== undefined) checkToolDirectories(plan.tools, roots)
  frozenInputs(plan, plan.tools?.javaHome, roots)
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
  const tools = plan.tools ?? legacyHostTools(plan)
  newPrivateDir(job)
  saveNew(join(job, 'plan.json'), stringify(plan))
  const { apiOrigin, manifestKeys, trustEpoch, signerSha256 } = plan.trust
  const { asset, https } = frozenInputs(plan, tools.javaHome)
  if (asset) saveNew(join(job, 'repair-plan.json'), asset)
  if (https) saveNew(join(job, 'isolated-https.json'), https)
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
  requireThat(treeDigest(plan.dependencies) === plan.dependenciesSha256, '依赖在构建期间改变')
  if (asset) requireThat(readFile(join(job, 'repair-plan.json'), 16384).equals(asset), '计划在构建期间改变')
  if (https) requireThat(readFile(join(job, 'isolated-https.json'), 16384).equals(https)
    && readFile(plan.isolatedHttps, 16384).equals(https), 'HTTPS 描述在构建期间改变')
  const after = treeDigest(plan.source)
  const pass = readPass()
  try {
    const privateKey = loadKey(receiptKey, pass, 'receipt')
    collect({ directory, target, privateKey, before: plan.sourceSha256, after, approved: sourceFields(plan),
      trust: plan.trust, tools, repair: plan.repair })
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
        const summary = { source: plan.head, applicationId: plan.trust.applicationId, version: plan.versionName,
          channel: plan.channel, origin: plan.trust.apiOrigin, signer: plan.trust.signerSha256, task: plan.taskId,
          repair: plan.repair, recipeSha256: recipeFor(plan), sha256: sha256(stringify(plan)) }
        // A preview must never execute a JDK selected by the unapproved task file.
        frozenInputs(plan, hostJava)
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
