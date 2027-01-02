import { spawnSync } from 'node:child_process'
import { resolve } from 'node:path'
import { checkRun } from '../../ai/watch-ci.mjs'
import { requireThat } from '../sign/json.mjs'

const repo = resolve(import.meta.dirname, '../../..')
const origin = 'hhh666hhh666/fit-app'
const hour = 3600000

export function mode(args, env, streams, options) {
  if (!args.length) return 'help'
  requireThat(args.length === 1 && ['--check', '--device'].includes(args[0]), '仅支持 --check 或 --device')
  requireThat(!options.length && !env.NODE_OPTIONS && !env.NODE_DEBUG && !env.NODE_DEBUG_NATIVE &&
    !env.NODE_USE_ENV_PROXY && !env.NODE_TLS_REJECT_UNAUTHORIZED && !env.FIT_IT_JAR, '单机运行环境不符')
  if (args[0] === '--check') return 'check'
  requireThat(![env.CI, env.GITHUB_ACTIONS, env.GITHUB_RUN_ID, env.TF_BUILD, env.BUILD_NUMBER, env.GITLAB_CI,
    env.JENKINS_URL, env.TEAMCITY_VERSION, env.SSH_CONNECTION, env.SSH_TTY].some(Boolean) &&
    streams.length === 3 && streams.every(stream => stream.isTTY === true), '实物轮次仅限本机受监督终端')
  return 'device'
}

// No VCS or CI mutations. Only the interactive path consults GitHub.
export function mergedSource() {
  function read(command, args) {
    const result = spawnSync(command, args, { cwd: repo, windowsHide: true, timeout: 30000, encoding: 'utf8' })
    requireThat(result.status === 0, '未能读取受审合入提交或 CI')
    return result.stdout.trim()
  }
  const git = (...args) => read('git', ['--no-replace-objects', ...args])
  const gh = (...args) => JSON.parse(read('gh', ['run', ...args, '--repo', 'github.com/' + origin]))
  const head = git('rev-parse', '--verify', 'HEAD')
  requireThat(/^[0-9a-f]{40}$/.test(head) && !git('status', '--porcelain=v1', '--untracked-files=all') &&
    git('remote', 'get-url', 'origin') === 'https://github.com/' + origin + '.git' &&
    git('rev-parse', 'refs/remotes/origin/master') === head &&
    git('ls-remote', '--exit-code', 'origin', 'refs/heads/master') === head + '\trefs/heads/master',
  '需使用与远端主干一致的干净合入提交')
  const [run] = gh('list', '--commit', head, '--branch', 'master', '--event', 'push', '--workflow', 'ci.yml',
    '--limit', '1', '--json', 'databaseId')
  requireThat(Number.isSafeInteger(run?.databaseId) &&
    checkRun(gh('view', String(run.databaseId), '--json', 'headSha,event,workflowName,status,conclusion,jobs,url'),
      head, 'push'), '主干 CI 未完整通过')
  return head
}

// Only an unambiguous, second-precision deadline from the local operator is accepted.
export function grantDeadline(value, now = Date.now()) {
  const match = /^(\d{4}-\d\d-\d\dT\d\d:\d\d:\d\d)(Z|\+08:00)$/.exec(value)
  const time = Date.parse(value)
  const offset = match?.[2] === '+08:00' ? 8 * hour : 0
  requireThat(match && Number.isSafeInteger(time) &&
    new Date(time + offset).toISOString() === match[1] + '.000Z' && time - now >= 48 * hour,
  '授权截止时间无效或不足 48 小时')
  return time
}

// Keep one monotonic anchor across build, operator pauses, windows and the overnight wait.
export function createClock(before, after, grant, now = Date.now, tick = () => performance.now()) {
  const start = now(), mono = tick()
  requireThat(Number.isSafeInteger(grant), '缺少本轮授权期限')
  const end = Math.min(grant, after * 1000, start + 72 * hour)
  let last = start
  function check() {
    const wall = now(), elapsed = tick() - mono
    requireThat(wall >= before * 1000 && wall >= last && wall < end && elapsed >= 0 &&
      start + elapsed < end && Math.abs(wall - start - elapsed) < 5000, '本轮已过期或时钟异常')
    last = wall
    return wall
  }
  function ready() {
    requireThat(end - check() >= 48 * hour, '本轮可用时间不足 48 小时')
  }
  ready()
  return { check, end, ready }
}

export async function watch(db, clock, control, run) {
  const check = () => {
    control.signal.throwIfAborted()
    requireThat(db.alive(), '单机后台进程退出')
    return clock.check()
  }
  check()
  const timer = setInterval(() => {
    try { check() } catch (error) { control.abort(error) }
  }, 1000)
  try {
    await run(check)
    check()
  } finally {
    clearInterval(timer)
  }
}
