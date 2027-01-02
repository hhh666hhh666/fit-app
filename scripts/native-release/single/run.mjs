/** RFC 0010. No ADB, installation, production credentials or externally selected inputs. */
import { randomBytes } from 'node:crypto'
import { createSingleLeaf } from '../https/fixture.mjs'
import { verifyHttps } from '../https/policy.mjs'
import { requireThat } from '../sign/json.mjs'
import { buildRound } from './bundles.mjs'
import { withDatabase } from './database.mjs'
import { closed, exercise } from './exercise.mjs'
import { GradleError } from './gradle.mjs'
import { createClock, mergedSource, mode, watch } from './guard.mjs'
import { supervise } from './session.mjs'
import { terminal } from './terminal.mjs'
import { withWorkspace } from './workspace.mjs'

let phase = '启动检查'
async function run(device) {
  const tools = { javaHome: process.env.JAVA_HOME, buildTools: process.env.NATIVE_TEST_BUILD_TOOLS }
  requireThat(tools.javaHome && tools.buildTools, '需要 JDK 与 Android 构建工具')
  const control = new AbortController()
  const stop = () => control.abort(new Error('会话中断'))
  const signals = ['SIGINT', 'SIGTERM', 'SIGHUP']
  for (const signal of signals) process.on(signal, stop)
  const io = device ? terminal(control) : null
  try {
    let head, until
    if (device) {
      phase = '主干与授权核对'
      head = mergedSource()
      io.print('当前主干 ' + head)
      until = await io.deadline()
      await io.ask('仅限当次已获授权的 S2。确认上述截止时间、独立审阅、唯一小米、连续运行及私密终端条件已满足',
        ['START-R9'], control.signal)
    }
    const start = Date.now()
    const limit = start + 72 * 3600_000
    const grant = device ? Math.min(until, limit) : limit
    requireThat(grant - start >= 48 * 3600_000, '本轮授权剩余时间不足')
    await closed()
    control.signal.throwIfAborted()
    phase = '仓外临时目录与 HTTPS'
    await withWorkspace(async ({ certs, pkg, data }) => {
      const roundId = randomBytes(16).toString('hex')
      const tls = createSingleLeaf(certs, roundId, tools.javaHome)
      try {
        const { raw, cert, httpsSha256 } = tls
        const policy = verifyHttps(raw, { roundId, apiOrigin: 'https://127.0.0.1:19443', httpsSha256,
          javaHome: tools.javaHome })
        const clock = createClock(policy.notBefore, policy.notAfter, grant)
        phase = '三版离线构建与签验'
        console.log(phase)
        const verify = await buildRound({ root: pkg, tls: { raw, cert, httpsSha256 }, roundId, tools })
        control.signal.throwIfAborted()
        clock.check()
        console.log('源码提交 ' + verify.sourceCommit + '，HTTPS 描述 SHA-256 ' + httpsSha256)
        phase = '一次性数据库与回环读端'
        await withDatabase({ root: data, verify }, async db => {
          phase = device ? '实物轮次' : '三版主机联调'
          console.log(phase)
          await watch(db, clock, control, async check => {
            if (!device) return exercise({ db, verify, tls, check })
            requireThat(head === verify.sourceCommit && mergedSource() === head, '构建期间主干变更')
            clock.ready()
            io.print('最迟结束时间 ' + new Date(clock.end).toISOString())
            await supervise({ io, db, verify, check, end: clock.end, tls, control })
          })
          phase = '撤邀、停止并回收本轮材料'
        })
      } finally {
        tls.key.fill(0)
      }
    })
    await closed()
    control.signal.throwIfAborted()
    console.log(device ? '主机会话已结束，请核对实物检查表。' : '主机 A/B/C 联调与清理通过，未连接设备。')
  } finally {
    io?.close()
    for (const signal of signals) process.off(signal, stop)
    if (device) console.log('请确认本轮映射已撤销、权限已恢复并核对安装会话。勿重复安装。')
  }
}

try {
  const selected = mode(process.argv.slice(2), process.env, [process.stdin, process.stdout, process.stderr], process.execArgv)
  if (selected === 'help') {
    console.log('node scripts/native-release/single/run.mjs --check（主机）或 --device（仅限另行授权的本地实物会话）')
  } else await run(selected === 'device')
} catch (error) {
  // A subprocess error can include command lines, paths, account data or response bodies.
  if (error instanceof GradleError) console.error(error.message)
  const line = error?.stack?.match(/\/single\/([a-z]+\.mjs:\d+):\d+/)?.[1]
  console.error(phase + '未完成，检查本轮状态后再处理。' + (line ? ' 位置 ' + line : ''))
  process.exitCode = 1
}
