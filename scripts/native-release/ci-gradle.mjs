import { isAbsolute, join } from 'node:path'

// Only the two disposable CI rehearsals can reuse a JVM. Keep the registry
// outside the Gradle dependency cache and configure each invocation anew.
export function offlineGradle(job, env = process.env) {
  const reuse = env.GITHUB_ACTIONS === 'true' && env.RUNNER_ENVIRONMENT === 'github-hosted' &&
    env.GITHUB_JOB === job && isAbsolute(env.RUNNER_TEMP ?? '')
  const daemon = reuse ? [
    '--daemon', '-Dorg.gradle.daemon.idletimeout=120000',
    '-Dorg.gradle.daemon.registry.base=' + join(env.RUNNER_TEMP, job),
  ] : ['--no-daemon']
  const options = ['--offline', ...daemon, '--no-build-cache', '--no-configuration-cache', '--max-workers=2']
  if (job === 'android-repair') {
    // The reused VM loads Android, Kotlin and Lint classes across both triples.
    // At the single-build limit Gradle retired the VM twice between builds.
    const metaspace = reuse ? 1536 : 640
    options.push('-Pkotlin.compiler.execution.strategy=in-process',
      `-Dorg.gradle.jvmargs=-Xmx1900m -XX:MaxMetaspaceSize=${metaspace}m -Dfile.encoding=UTF-8`)
  }
  return options
}
