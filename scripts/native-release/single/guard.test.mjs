import assert from 'node:assert/strict'
import { spawnSync } from 'node:child_process'
import { join } from 'node:path'
import test from 'node:test'
import { createClock, grantDeadline, mode, watch } from './guard.mjs'

const hour = 3600_000
const tty = [{ isTTY: true }, { isTTY: true }, { isTTY: true }]

test('默认仅显示帮助，无法用外部材料、非交互环境或额外参数启动设备', () => {
  const help = spawnSync(process.execPath, [join(import.meta.dirname, 'run.mjs')], { encoding: 'utf8' })
  assert.equal(help.status, 0)
  assert.match(help.stdout, /^node .* --check.*--device.*\r?\n$/)
  const select = (args, env = {}, streams = tty, opts = []) => mode(args, env, streams, opts)
  assert.equal(select(['--check'], { CI: 'true' }, []), 'check')
  assert.equal(select(['--device']), 'device')
  for (const args of [['--device', '--check'], ['--device', '--origin'], ['--check', 'file'], ['--run']]) {
    assert.throws(() => select(args))
  }
  for (const name of ['CI', 'GITHUB_ACTIONS', 'SSH_TTY', 'SSH_CONNECTION', 'NODE_OPTIONS', 'NODE_DEBUG',
    'NODE_USE_ENV_PROXY', 'NODE_TLS_REJECT_UNAUTHORIZED', 'FIT_IT_JAR']) {
    assert.throws(() => select(['--device'], { [name]: '1' }))
  }
  for (const i of [0, 1, 2]) assert.throws(() => select(['--device'], {}, tty.with(i, {})))
  assert.throws(() => select(['--device'], {}, tty, ['--use-env-proxy']))
})

test('启动至少剩余 48 小时，最长 72 小时，授权到期、时钟跳变或回退均停', () => {
  const create = (lifetime, offset = 0) => createClock(offset, lifetime / 1000, lifetime, () => wall, () => mono)
  let wall = 0, mono = 0
  assert.throws(() => create(48 * hour - 1000))
  assert.throws(() => create(72 * hour, 1))
  const shorter = create(48 * hour), longer = create(90 * hour)
  assert.equal(longer.end, 72 * hour)
  wall = mono = 1
  assert.throws(() => shorter.ready())
  assert.equal(shorter.check(), 1)
  wall = 0
  assert.throws(() => shorter.check())
  wall = 10_000
  assert.throws(() => longer.check())
  wall = mono = 48 * hour
  assert.throws(() => shorter.check())
  assert.equal(longer.check(), wall)
  wall = mono = 72 * hour
  assert.throws(() => longer.check())
})

test('授权截止早于证书与 72 小时上限时按授权停，不接受缺失、歧义或无效日期', () => {
  const start = Date.parse('2027-01-01T00:00:00Z')
  let wall = start
  const end = grantDeadline('2027-01-03T12:00:00+08:00', start)
  assert.equal(end, start + 52 * hour)
  assert.equal(end, grantDeadline('2027-01-03T04:00:00Z', start))
  for (const bad of ['', '2027-01-03T04:00:00', '2027-01-02T23:59:59Z', '2027-02-30T00:00:00Z',
    '2027-01-03T24:00:00Z', '2027-01-03T00:00:00+07:00']) assert.throws(() => grantDeadline(bad, start))
  const clock = grant => createClock(start / 1000, start / 1000 + 6 * 86400, grant, () => wall, () => wall - start)
  assert.throws(() => clock(undefined))
  const active = clock(end)
  assert.equal(active.end, end)
  wall = end - 1
  active.check()
  wall++
  assert.throws(() => active.check())
  wall += hour
  assert.throws(() => active.check())
})

test('等待期间读端退出取消交互，正常结束移除轮询，已中止时不回调', async t => {
  t.mock.timers.enable({ apis: ['setInterval'] })
  const control = new AbortController()
  let alive = true
  const db = { alive: () => alive }
  const clock = { check: () => 42 }
  const run = fn => watch(db, clock, control, fn)
  await run(async check => assert.equal(check(), 42))
  alive = false
  t.mock.timers.tick(1100)
  assert.equal(control.signal.aborted, false)
  alive = true
  await assert.rejects(run(async () => {
    alive = false
    t.mock.timers.tick(1100)
    assert.equal(control.signal.aborted, true)
  }), /后台进程退出/)
  alive = true
  await assert.rejects(run(assert.fail), /后台进程退出/)
})
