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
  return ['--offline', ...daemon, '--no-build-cache', '--no-configuration-cache', '--max-workers=2']
}
