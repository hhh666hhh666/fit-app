import assert from 'node:assert/strict'
import test from 'node:test'
import { chartScale, count, valueOf } from './src/views/analytics.ts'

const day = { day: '2026-12-18', pv: 0, uv: 0, active: 0, added: 2 }

test('访问采集前显示缺测，注册账号仍按当天计数', () => {
  for (const first of [null, undefined, '2026-12-19T00:00:00']) {
    for (const key of ['pv', 'uv', 'active']) assert.equal(valueOf(day, key, first), null)
    assert.equal(valueOf(day, 'added', first), 2)
  }
  assert.equal(count(null), '—')
})

test('采集首日的零值和有效读数都有意义', () => {
  const first = '2026-12-18T19:15:00'
  assert.equal(count(valueOf(day, 'pv', first)), '0')
  assert.equal(valueOf({ ...day, uv: 7 }, 'uv', first), 7)
})

test('趋势纵轴从零起，覆盖峰值，刻度为等距整数', () => {
  for (const peak of [0, 1, 2, 5, 9, 11, 12, 99, 200, 999, 2637, 1_234_567, 2 ** 31 - 1]) {
    const { top, ticks } = chartScale(peak)
    assert.ok(top > 0 && top >= peak)
    assert.equal(ticks.at(-1), top)
    assert.ok(ticks.length >= 2 && ticks.length <= 5)
    assert.ok(ticks.every((v, i) => Number.isInteger(v) && v === i * ticks[1]))
  }
})
