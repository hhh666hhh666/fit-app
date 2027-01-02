import { spawnSync } from 'node:child_process'
import { existsSync, readdirSync } from 'node:fs'
import { homedir } from 'node:os'
import { dirname, join } from 'node:path'
import { singleArtifact } from '../build/collector.mjs'
import { checkDirectory, checkFile, saveNew } from '../sign/io.mjs'
import { requireThat } from '../sign/json.mjs'

export class GradleError extends Error {}

const knownTasks = [
  ':app:testUpdateTestUnitTest', ':app:assembleUpdateTest', ':app:packageUpdateTest',
  ':app:writeUpdateTestNotes', ':app:mergeUpdateTestAssets', ':app:processUpdateTestResources',
  ':app:kspUpdateTestKotlin', ':app:compileUpdateTestKotlin', ':app:compileUpdateTestUnitTestKotlin',
]

// Construct a new summary from fixed labels and bounded counts. Never forward a log line or a child error.
export function gradleFailure({ error, signal, stdout, stderr }) {
  if (error?.code === 'ETIMEDOUT') return '执行超时'
  if (error?.code === 'ENOBUFS') return '输出超限'
  if (error) return '进程启动失败'
  if (signal) return '进程中断'
  const output = [stdout, stderr].join('\n')
  const task = knownTasks.find(name => output.includes('> Task ' + name + ' FAILED') ||
    output.includes("Execution failed for task '" + name + "'."))
  const counts = /^(\d{1,5}) tests? completed, (\d{1,5}) failed(?:, \d{1,5} skipped)?$/m.exec(output)
  if (task === ':app:testUpdateTestUnitTest' && counts && +counts[2] > 0 && +counts[2] <= +counts[1]) {
    return task + ' 单测失败（完成 ' + Number(counts[1]) + '，失败 ' + Number(counts[2]) + '）'
  }
  const category = output.includes('available for offline mode') ? '离线依赖缺失' :
    output.includes('Compilation error') ? '编译失败' : '执行失败'
  return task ? task + ' ' + category : category
}

// --offline alone cannot prevent a wrapper bootstrap download. Use only the already installed 8.9 bin distribution.
function installedGradle() {
  const home = process.env.GRADLE_USER_HOME || join(homedir(), '.gradle')
  checkDirectory(home)
  requireThat(!['init.d', 'init.gradle', 'init.gradle.kts', 'gradle.properties'].some(name => existsSync(join(home, name))),
    '需要不含额外初始化脚本和全局属性的 Gradle 缓存')
  const cache = join(home, 'wrapper/dists/gradle-8.9-bin')
  checkDirectory(cache)
  const installs = readdirSync(cache).map(name => join(cache, name, 'gradle-8.9'))
    .filter(dir => existsSync(join(dir, 'lib/gradle-gradle-cli-main-8.9.jar')))
  requireThat(installs.length === 1, '需要唯一的本地 Gradle 8.9 离线发行包')
  const launcher = join(installs[0], 'lib/gradle-gradle-cli-main-8.9.jar')
  checkFile(launcher, 1024 * 1024)
  return { home, launcher }
}

export function buildAndroid(job, tools, source, trust, repair, versionCode) {
  source.check()
  const { home, launcher } = installedGradle()
  const { javaHome, buildTools } = tools
  const { role, roundId, httpsSha256 } = repair
  const { apiOrigin, signerSha256, manifestKeys, trustEpoch } = trust
  const pins = join(job, role + '.properties')
  saveNew(pins, 'apiOrigin=' + apiOrigin + '\nsignerSha256=' + signerSha256 +
    '\nmanifestKeys=' + manifestKeys.join(',') + '\ntrustEpoch=' + trustEpoch + '\n')
  const cwd = join(job, 'android-native')
  const result = spawnSync(join(javaHome, 'bin/java'), [
    '-classpath', launcher, 'org.gradle.launcher.GradleMain',
    '--offline', '--no-daemon', '--no-build-cache', '--no-configuration-cache', '--max-workers=2', '--console=plain',
    '-Pkotlin.compiler.execution.strategy=in-process', '-Dorg.gradle.java.installations.auto-download=false',
    '-Dorg.gradle.jvmargs=-Xmx1900m -XX:MaxMetaspaceSize=640m -Dfile.encoding=UTF-8',
    '-PfitApi=https://updates.test.invalid/api', '-PupdateTestTrust=' + pins, '-PupdateTestCode=' + versionCode,
    '-PupdateTestRepairRole=' + role, ...(role === 'B' ? ['-PupdateTestRepairPlan=' + join(job, 'plan.json')] : []),
    '-PupdateTestHttps=' + join(job, 'https.json'), '-PupdateTestHttpsSha256=' + httpsSha256,
    '-PupdateTestHttpsRound=' + roundId, ':app:testUpdateTestUnitTest', ':app:assembleUpdateTest',
  ], { cwd, windowsHide: true, timeout: 1_800_000, stdio: ['ignore', 'pipe', 'pipe'], maxBuffer: 4 * 1024 * 1024, env: {
    SystemRoot: process.env.SystemRoot, LANG: 'C.UTF-8', JAVA_HOME: javaHome, GRADLE_USER_HOME: home,
    ANDROID_HOME: dirname(dirname(buildTools)), ANDROID_USER_HOME: join(job, 'sdk-home'),
    TEMP: job, TMP: job, TMPDIR: job, GITHUB_ACTIONS: process.env.GITHUB_ACTIONS === 'true' ? 'true' : 'false',
  } })
  try {
    if (result.error || result.status !== 0) throw new GradleError('单机 ' + role + ' Gradle ' + gradleFailure(result))
  } finally {
    result.stdout?.fill(0)
    result.stderr?.fill(0)
  }
  source.check()
  return singleArtifact(join(cwd, 'app/build/outputs/apk/updateTest'), 'app-updateTest-unsigned.apk')
}
