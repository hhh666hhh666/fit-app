import { test } from 'node:test'
import assert from 'node:assert/strict'
import { createSession } from './src/utils/session.ts'
import { applySessionPlan, sessionRows } from './src/utils/session-plan.ts'

function example() {
  const s = createSession(42, '胸背')
  s.pauses.push({ from: 1000, to: 2000 })
  s.calories = '123'
  s.blocks = ['卧推', '划船'].map((name, i) => ({
    exerciseId: i + 1, name, muscle: i ? '背' : '胸', metric: '', last: '暂无记录',
    goal: '目标 2 组', targetSets: 2, targetWeight: null, targetReps: null, circuitNo: 1,
    sets: [
      { w: '25', r: '8', f: '', done: !i, doneAt: i ? null : 3000, dur: i ? null : 2 },
      { w: '30.', r: '6', f: '', done: false, doneAt: null, dur: null }
    ]
  }))
  return s
}

test('未完成组的空白、无效值和负值留空，保留合法零重量与小数', () => {
  const s = example()
  const sets = s.blocks[1].sets
  Object.assign(sets[0], { w: '.', r: '-1', f: 'Infinity' })
  Object.assign(sets[1], { w: '  ', r: ' ', f: '.' })
  sets.push({ ...sets[0], w: '0', r: ' 10 ', f: '' })
  const rows = sessionRows(s)
  assert.deepEqual(rows[1].sets, [
    { weight: null, reps: null, floors: null },
    { weight: null, reps: null, floors: null },
    { weight: 0, reps: 10, floors: null }
  ])
  assert.equal(rows[0].sets[0].weight, 30)
  assert.equal(sets[0].w, '.')
  assert.equal(sets[1].w, '  ')
})

test('本次计划独立编辑，调整顺序、循环和剩余目标保留实绩与原计时', () => {
  const s = example()
  const before = structuredClone(s)
  const rows = sessionRows(s).reverse()
  rows[1].sets[0].reps = 12
  rows[1].targetsChanged = true
  rows[1].circuitNo = null
  assert.deepEqual(s, before)
  assert.ok(applySessionPlan(s, '本次胸背', rows))
  assert.equal(s.current, 1)
  assert.deepEqual(s.blocks[0], before.blocks[1])
  assert.deepEqual(s.blocks[1].sets[0], before.blocks[0].sets[0])
  assert.equal(s.blocks[1].sets[1].r, '12')
  assert.equal(s.blocks[1].circuitNo, null)
  assert.equal(s.title, '本次胸背')
  for (const key of ['planId', 'calories', 'startedAt', 'pauses']) assert.deepEqual(s[key], before[key])
})

test('不能删除已有实绩的动作或清空计划，可只保留已完成组并替换未练动作', () => {
  const s = example()
  s.current = 1
  const before = structuredClone(s)
  const rows = sessionRows(s)
  assert.equal(applySessionPlan(s, '其他', []), false)
  assert.equal(applySessionPlan(s, '其他', [rows[1]]), false)
  assert.deepEqual(s, before)
  rows[0].sets = []
  rows[0].targetsChanged = true
  rows[1] = {
    exerciseId: 3, name: '爬楼', muscle: 'cardio', metric: 'floors', circuitNo: null,
    sets: [{ floors: 21, weight: null, reps: null }]
  }
  assert.ok(applySessionPlan(s, s.title, rows))
  assert.equal(s.blocks[0].sets.length, 1)
  assert.equal(s.blocks[1].muscle, '有氧')
  assert.equal(s.blocks[1].sets[0].f, '21')
  assert.equal(s.blocks[1].sets[0].done, false)
  assert.equal(s.blocks[1].goal, '目标 1 组 × 21 层')
  assert.ok(applySessionPlan(s, s.title, sessionRows(s).slice(0, 1)))
  assert.equal(s.current, 0)
})
