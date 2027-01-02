import assert from 'node:assert/strict'
import { join } from 'node:path'
import test from 'node:test'
import { supervise } from './session.mjs'

const day = 24 * 3600_000, halfHour = 30 * 60_000
const a = ['HAND-A', 'OPEN-A', 'CLOSE', 'DONE-A']
const b = ['HAND-B', 'OPEN-B', 'CLOSE', 'DONE-B']
const c = ['OPEN-C', 'CLOSE', 'DONE-C']
const baseline = {
  A: { login: 1, workout: 1, manifest: 2, apk: 0 },
  B: { login: 0, workout: 0, manifest: 0, apk: 0 },
  C: { login: 0, workout: 0, manifest: 3, apk: 1 },
}

// 每步只接受当前菜单中的指令。带时间的步骤使用距本轮开始的毫秒数。
function drive(steps, options = {}) {
  let now = 0, stage = 'A', active, lastCommand
  const end = options.end ?? 3 * day
  const control = new AbortController(), tls = {}
  const events = [], menus = [], lines = [], checks = { A: 0, B: 0, C: 0 }
  function check() {
    control.signal.throwIfAborted()
    if (now >= end) throw new Error('授权到期')
    return now
  }
  const db = {
    credentials: { username: 'private-user', password: 'private-password' },
    async counts() {
      assert.ok(!active)
      events.push('counts-' + stage)
      return { workouts: 1, sets: 1, diaries: 0, ...options.counts }
    },
    async advance(next) {
      assert.ok(!active)
      assert.equal(next, stage === 'A' ? 'B' : 'C')
      assert.equal(lastCommand, next === 'B' ? 'DONE-A' : 'READY-C')
      events.push('advance-' + next)
      stage = next
    },
  }
  async function verify(target) {
    assert.ok(!active)
    assert.equal(target, stage)
    checks[stage]++
    if (stage + checks[stage] === options.badOriginal) throw new Error('原件异常')
    const index = 'ABC'.indexOf(stage)
    return { directory: join('synthetic', stage), sequence: BigInt(20 + index), versionCode: 2 + index,
      apkBytes: 1024 + index, apkSha256: '1'.repeat(64), trust: { signerSha256: '2'.repeat(64) },
      manifestSha256: '3'.repeat(64) }
  }
  async function listen(args) {
    assert.ok(!active)
    assert.equal(lastCommand, 'OPEN-' + stage)
    assert.equal(args.stage, stage)
    assert.equal(args.db, db)
    assert.equal(args.tls, tls)
    assert.equal(args.check(), now)
    active = args
    events.push('open-' + stage)
    const patch = options.stats?.[stage]?.shift()
    return {
      stats: { ...baseline[stage], detail: 1, pendingWrites: 0, uncertainWrites: 0, ...patch },
      async close() {
        assert.equal(active, args)
        await Promise.resolve()
        events.push('close-' + stage)
        active = null
        if (options.closeError) throw new Error('关闭异常')
      },
    }
  }
  const io = {
    async ask(message, commands, signal) {
      signal.throwIfAborted()
      assert.doesNotMatch(message, /private-user|private-password/)
      menus.push(commands)
      assert.equal(commands.includes('LOGIN'), !!active && stage === 'A')
      assert.ok(!commands.includes('HAND-C'))
      const step = steps.shift()
      const [time, cmd] = Array.isArray(step) ? step : [now, step]
      assert.ok(time >= now)
      now = time
      if (cmd === 'STOP' || cmd === 'SIGINT') control.abort(new Error(cmd))
      if (cmd === 'FAULT') active.onExpire(new Error('读端退出'))
      if (cmd === 'TIMEOUT') active.onExpire()
      signal.throwIfAborted()
      assert.ok(commands.includes(cmd), '指令 ' + cmd + ' 不在 ' + commands)
      lastCommand = cmd
      return cmd
    },
    async show(credentials, signal) {
      signal.throwIfAborted()
      assert.equal(credentials, db.credentials)
      assert.equal(active.stage, 'A')
      assert.equal(lastCommand, 'LOGIN')
      events.push('show')
    },
    print(value) {
      assert.doesNotMatch(value, /private-user|private-password/)
      if (options.printError && lastCommand === 'CLOSE') throw new Error('终端断开')
      lines.push(value)
    },
  }
  return {
    events, menus, lines, checks,
    async run() {
      try {
        await supervise({ io, db, verify, check, end, tls, control, listen })
        assert.equal(steps.length, 0)
      } finally {
        assert.ok(!active, '仍有窗口未关闭')
      }
    },
  }
}

test('A、B 分别批准并复验原件，C 只允许在线获取，A 末次关闭满 24 小时才推进', async () => {
  const session = drive(['HAND-A', 'OPEN-A', 'LOGIN', 'STAT', 'CLOSE', 'DONE-A', ...b,
    'FAILED', [day - 1, 'READY-C'], [day, 'READY-C'], ...c])
  await session.run()
  assert.deepEqual(session.checks, { A: 3, B: 3, C: 2 })
  assert.deepEqual(session.events, [
    'open-A', 'show', 'close-A', 'counts-A',
    'advance-B', 'open-B', 'close-B', 'counts-B',
    'advance-C', 'open-C', 'close-C', 'counts-C',
  ])
  const paths = session.lines.filter(line => line.includes('app.apk'))
  assert.equal(paths.length, 2)
  for (const [i, stage] of ['A', 'B'].entries()) assert.ok(paths[i].endsWith(join('synthetic', stage, 'app.apk')))
  assert.equal(session.lines.filter(line => line.startsWith('{')).length, 1)
})

test('窗口超时仅关闭当前阶段，重新批准开放后累计证据，按最后关闭时间重新计算冷却', async () => {
  const session = drive(['HAND-A', 'OPEN-A', 'LOGIN', [halfHour, 'TIMEOUT'], 'RECHECK',
    'OPEN-A', [halfHour + 1, 'CLOSE'], 'DONE-A', ...b,
    [day + halfHour, 'READY-C'], [day + halfHour + 1, 'READY-C'], ...c], {
    stats: { A: [{ manifest: 1, detail: 0 }, { manifest: 1, login: 0, workout: 0 }] },
  })
  await session.run()
  assert.deepEqual(session.events.slice(0, 8), [
    'open-A', 'show', 'close-A', 'counts-A', 'open-A', 'close-A', 'counts-A', 'advance-B',
  ])
  assert.equal(session.checks.A, 4)
})

test('B 晚于 A 的间隔时仍须等 30 分钟，新增失败再次顺延', async () => {
  const session = drive([...a, [day, 'HAND-B'], ...b.slice(1),
    [day + halfHour - 1, 'READY-C'], [day + halfHour, 'FAILED'],
    [day + 2 * halfHour - 1, 'READY-C'], [day + 2 * halfHour, 'READY-C'], ...c])
  await session.run()
})

test('等待期限达到授权上限时不切换到 C', async () => {
  const late = ['HAND-A', [day, 'OPEN-A'], 'CLOSE', 'DONE-A', ...b]
  for (const [steps, end] of [[late, 2 * day], [[...a, ...b, [2 * day, 'FAILED']], 2 * day + halfHour]]) {
    const session = drive(steps, { end })
    await assert.rejects(session.run(), /时间不足/)
    assert.equal(session.checks.C, 0)
    assert.equal(session.events.at(-1), 'counts-B')
  }
})

test('未批准首装不展示交付路径，批准后超出授权期限也不能开放', async () => {
  const stopped = drive(['STOP'])
  await assert.rejects(stopped.run(), /STOP/)
  assert.ok(!stopped.lines.some(line => line.includes('app.apk')))
  const late = drive([[day + 1, 'HAND-A']])
  await assert.rejects(late.run(), /48 小时/)
  assert.ok(!late.lines.some(line => line.includes('app.apk')))
  const expired = drive(['HAND-A', [3 * day, 'OPEN-A']])
  await assert.rejects(expired.run(), /授权到期/)
  assert.deepEqual(expired.events, [])
})

const invalid = {
  A: [{ login: 0 }, { workout: 0 }, { manifest: 1 }, { apk: 1 }],
  B: [{ login: 1 }, { workout: 1 }, { manifest: 1 }, { apk: 1 }],
  C: [{ login: 1 }, { workout: 1 }, { manifest: 2 }, { apk: 0 }],
}
for (const [stage, cases] of Object.entries(invalid)) {
  test(stage + ' 缺少证据或出现越界计数时只允许复核', async () => {
    const steps = { A: a, B: [...a, ...b], C: [...a, ...b, [day, 'READY-C'], ...c] }[stage]
    for (const patch of [...cases, { detail: 0 }]) {
      const session = drive([...steps.slice(0, -1), 'STOP'], { stats: { [stage]: [patch] } })
      await assert.rejects(session.run(), /STOP/)
      assert.deepEqual(session.menus.at(-1), ['RECHECK'])
    }
  })
}

test('训练、组数或服务端日记不符合基准时禁止推进', async () => {
  for (const counts of [{ workouts: 0 }, { workouts: 2 }, { sets: 0 }, { diaries: 1 }]) {
    const session = drive([...a.slice(0, -1), 'STOP'], { counts })
    await assert.rejects(session.run(), /STOP/)
    assert.deepEqual(session.menus.at(-1), ['RECHECK'])
  }
})

test('手交或开放前复验失败，禁止交付有疑问的原件或启动入口', async () => {
  for (const badOriginal of ['A2', 'A3']) {
    const session = drive(['HAND-A', 'OPEN-A'], { badOriginal })
    await assert.rejects(session.run(), /原件异常/)
    assert.deepEqual(session.events, [])
    if (badOriginal === 'A2') assert.ok(!session.lines.some(line => line.includes('app.apk')))
  }
})

test('操作人停止、终端或读端异常、未核清写入均关闭窗口并中止', async () => {
  for (const [cmd, failure, options] of [
    ['STOP', /STOP/], ['SIGINT', /SIGINT/], ['FAULT', /读端退出/],
    ['CLOSE', /终端断开/, { printError: true }], ['CLOSE', /关闭异常/, { closeError: true }],
    ['CLOSE', /在途写入/, { stats: { A: [{ pendingWrites: 1 }] } }],
    ['CLOSE', /在途写入/, { stats: { A: [{ uncertainWrites: 1 }] } }],
  ]) {
    const session = drive(['HAND-A', 'OPEN-A', cmd], options)
    await assert.rejects(session.run(), failure)
    assert.deepEqual(session.events, ['open-A', 'close-A'])
  }
})
