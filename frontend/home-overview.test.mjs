import assert from 'node:assert/strict'
import test from 'node:test'
import { getHomeStyle, setHomeStyle, weekDates, weightTrend } from './src/utils/home-overview.ts'

test('本机未选样式或值无效时使用数据概览，经典模式可记住', t => {
  const data = new Map()
  globalThis.uni = { getStorageSync: key => data.get(key), setStorageSync: (key, value) => data.set(key, value) }
  t.after(() => { delete globalThis.uni })
  assert.equal(getHomeStyle(), 'overview')
  setHomeStyle('classic')
  assert.equal(getHomeStyle(), 'classic')
  setHomeStyle('unknown')
  assert.equal(getHomeStyle(), 'overview')
})

test('本周始终为周一到周日，跨年不截断', () => {
  const days = weekDates('2027-01-03')
  assert.deepEqual(days[0], { date: '2026-12-28', label: '一' })
  assert.deepEqual(days[6], { date: '2027-01-03', label: '日' })
  assert.deepEqual(days, weekDates('2026-12-28'))
})

test('周均仅比较两段有测量的日期，排除窗口外记录，缺测日保留横轴间距', () => {
  const series = [
    { date: '2026-12-05', weight: 80 }, { date: '2026-12-06', weight: 70 },
    { date: '2026-12-12', weight: 72 }, { date: '2026-12-13', weight: 68 },
    { date: '2026-12-19', weight: 70 }, { date: '2026-12-20', weight: 90 }
  ]
  const trend = weightTrend(series, '2026-12-19')
  assert.equal(trend.diff, -2)
  assert.equal(trend.line, 'M0 13 L60 3 L70 23 L130 13')
})

test('缺测不补零，不足两天不画折线，体重相同画水平线', () => {
  const today = '2026-12-19'
  const point = { date: today, weight: 65 }
  for (const points of [[], [point]]) {
    assert.deepEqual(weightTrend(points, today), { diff: null, line: '', area: '' })
  }
  const trend = weightTrend([point, { ...point, date: '2026-12-18' }], today)
  assert.equal(trend.diff, null)
  assert.equal(trend.line, 'M120 13 L130 13')
})
