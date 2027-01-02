import assert from 'node:assert/strict'
import { PassThrough } from 'node:stream'
import test from 'node:test'
import { createClock, watch } from './guard.mjs'
import { terminal } from './terminal.mjs'

const hour = 3600_000

function consoleFixture(t) {
  const control = new AbortController()
  const input = new PassThrough()
  const output = Object.assign(new PassThrough(), { isTTY: true, rows: 25, columns: 80 })
  let cleared = false
  output.on('data', bytes => {
    if (bytes.toString().includes('\x1b[2J\x1b[H\x1b[?1049l')) cleared = true
  })
  const io = terminal(control, input, output)
  t.after(() => {
    io.close()
    input.destroy()
    output.destroy()
  })
  return { control, input, io, cleared: () => cleared }
}

test('截止录入和普通提示都响应 STOP，未回答其他问题时也能中止', async t => {
  for (const where of ['deadline', 'question', 'idle']) {
    const { control, input, io } = consoleFixture(t)
    const pending = where === 'deadline' ? io.deadline()
      : where === 'question' ? io.ask('确认', ['OPEN-A'], control.signal) : null
    input.write('STOP\r')
    if (pending) await assert.rejects(pending)
    assert.equal(control.signal.aborted, true)
  }
})

test('真实 readline 显示期间 STOP、Ctrl+C 和控制终端关闭都立即清屏', { timeout: 5000 }, async t => {
  for (const cmd of ['STOP\r', '\x03', null]) {
    const { control, input, io, cleared } = consoleFixture(t)
    const question = io.ask('查看', ['LOGIN'], control.signal)
    input.write('LOGIN\r')
    assert.equal(await question, 'LOGIN')
    const pending = io.show({ username: 'sample', password: 'sample' }, control.signal)
    if (cmd) input.write(cmd)
    else input.end()
    await assert.rejects(pending, { name: 'AbortError' })
    assert.equal(control.signal.aborted, true)
    assert.equal(cleared(), true)
  }
})

test('操作人输入的短授权在等待中失效，中止当前交互', async t => {
  t.mock.timers.enable({ apis: ['setInterval'] })
  const { input, io, control } = consoleFixture(t)
  const start = Math.floor(Date.now() / 1000) * 1000
  let elapsed = 0
  const prompt = io.deadline()
  input.write(new Date(start + 52 * hour).toISOString().replace('.000Z', 'Z') + '\r')
  const clock = createClock(start / 1000, start / 1000 + 6 * 86400, await prompt, () => start + elapsed, () => elapsed)
  assert.equal(clock.end, start + 52 * hour)
  await assert.rejects(watch({ alive: () => true }, clock, control, async () => {
    const answer = io.ask('等待', ['READY-C'], control.signal)
    elapsed = 52 * hour
    t.mock.timers.tick(1000)
    assert.equal(control.signal.aborted, true)
    await answer
  }), { name: 'AbortError' })
})
