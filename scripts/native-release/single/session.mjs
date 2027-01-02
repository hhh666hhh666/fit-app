import { join } from 'node:path'
import { requireThat } from '../sign/json.mjs'
import { openWindow } from './window.mjs'

const hour = 3600_000
const iso = t => new Date(t).toISOString()

// Human evidence stays outside the tool. These counters can veto a transition, never certify an installation.
function complete(stage, totals, counts) {
  if (counts.workouts !== 1 || counts.sets < 1 || counts.diaries || !totals.detail) return false
  if (stage === 'A') return totals.login > 0 && totals.workout > 0 && totals.manifest >= 2 && !totals.apk
  if (totals.login || totals.workout) return false
  if (stage === 'B') return !totals.manifest && !totals.apk
  return totals.manifest >= 3 && totals.apk > 0
}

const evidence = {
  A: '本人确认已核对登录、同版落盘与冷启复查、训练、草稿、无在途和待传，准许停 A',
  B: '本人确认 B 离线迁移与复读、登录、原训练和草稿，已回首页并退后台',
  C: '本人确认自动发现、两次在线复核、系统会话终态、C 实装与冷启数据、权限恢复及旧包无变化',
}

async function operate({ stage, db, tls, check, control, io, listen }) {
  const local = new AbortController()
  const signal = AbortSignal.any([control.signal, local.signal])
  const window = await listen({ stage, db, tls, check, onExpire(error) {
    if (error) control.abort(error)
    local.abort()
  } })
  try {
    const commands = stage === 'A' ? ['STAT', 'CLOSE', 'LOGIN'] : ['STAT', 'CLOSE']
    io.print('已开放 ' + stage + '，最长 30 分钟。仅使用演练应用，离开或断线立即关闭。')
    while (!signal.aborted) {
      const cmd = await io.ask('查看计数或关闭窗口，A 可短时查看登录信息', commands, signal)
      if (cmd === 'CLOSE') break
      if (cmd === 'LOGIN') await io.show(db.credentials, signal)
      else io.print(JSON.stringify(window.stats))
    }
  } catch (error) {
    if (!local.signal.aborted || control.signal.aborted) throw error
  } finally {
    try { io.print('关闭入口，请立即撤销本轮 USB 映射。') } finally { await window.close() }
  }
  check()
  requireThat(!window.stats.pendingWrites && !window.stats.uncertainWrites, '在途写入未核清')
  return window.stats
}

async function stageWindows(options) {
  const { stage, io, db, verify, check, control } = options
  const totals = {}
  for (;;) {
    await io.ask('核对本机、安装阶段、操作人和专用映射归属，并授权开放 ' + stage,
      ['OPEN-' + stage], control.signal)
    check()
    await verify(stage)
    check()
    const stats = await operate(options)
    for (const [key, value] of Object.entries(stats)) totals[key] = (totals[key] ?? 0) + value
    const counts = await db.counts()
    const closedAt = check()
    io.print(iso(closedAt) + ' ' + stage + ' 已关闭，累计 ' + JSON.stringify({ ...totals, ...counts }))
    const ready = complete(stage, totals, counts)
    const done = 'DONE-' + stage
    const action = await io.ask('确认映射已撤销。' + (ready ? evidence[stage] + ' 后才可选择 ' + done : '证据不足，仅可复核本阶段'),
      ready ? [done, 'RECHECK'] : ['RECHECK'], control.signal)
    check()
    if (ready && action === done) return closedAt
  }
}

async function waitForC({ io, control, check, end }, lastA, lastB) {
  // The phone may also have failed offline. Require its own last outcome to be checked separately.
  let earliest = Math.max(lastA + 24 * hour, lastB + hour / 2)
  for (;;) {
    requireThat(earliest < end, '本轮剩余时间不足')
    const cmd = await io.ask('入口已关闭，可拔线。最早 ' + iso(earliest) +
      '，以手机末次成功加 24 小时和末次失败加 30 分钟中较晚者为准。新增失败输入 FAILED，届时复核原机、B、数据和间隔后输入 READY-C',
    ['READY-C', 'FAILED'], control.signal)
    const now = check()
    if (cmd === 'FAILED') earliest = Math.max(earliest, now + hour / 2)
    else if (now >= earliest) return
  }
}

export async function supervise({ io, db, verify, check, end, tls, control, listen = openWindow }) {
  const options = { io, db, verify, check, end, tls, control, listen }
  let lastA, lastB
  for (const stage of ['A', 'B', 'C']) {
    if (stage === 'C') await waitForC(options, lastA, lastB)
    check()
    if (stage !== 'A') await db.advance(stage)
    const bundle = await verify(stage)
    check()
    io.print(stage + ' 版本码 ' + bundle.versionCode + ' 序号 ' + bundle.sequence +
      ' 字节数 ' + bundle.apkBytes + ' APK SHA-256 ' + bundle.apkSha256 + ' 签名 ' + bundle.trust.signerSha256 +
      ' 清单 SHA-256 ' + bundle.manifestSha256)
    if (stage !== 'C') {
      const action = stage === 'A' ? 'R9 空闲、旧包及会话核对完成，批准本人首装 A' :
        'A 实装和基准复核完成，已离线，批准本人手工同签覆盖 B'
      await io.ask(action, ['HAND-' + stage], control.signal)
      check()
      const current = await verify(stage)
      const now = check()
      requireThat(stage !== 'A' || end - now >= 48 * hour, '首装剩余时间不足 48 小时')
      io.print('仅此原件可交给本轮已登记的手机 ' + join(current.directory, 'app.apk'))
      io.print(stage === 'A' ? '安装后核对 A 实装，再开放入口。' : '核对 B 实装及两次离线冷启，再开放业务读取。')
    }
    const last = await stageWindows({ ...options, stage })
    if (stage === 'A') lastA = last
    if (stage === 'B') lastB = last
  }
}
