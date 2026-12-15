import { test } from 'node:test'
import assert from 'node:assert/strict'
import { circuitRenumbering } from './src/utils/circuit.ts'

function checkRenumbering(before, after) {
  const rows = before.map((circuitNo) => ({ circuitNo }))
  const changes = circuitRenumbering(rows)
  assert.deepEqual(rows.map((r) => r.circuitNo), before)
  for (const { index, circuitNo } of changes) rows[index].circuitNo = circuitNo
  assert.deepEqual(rows.map((r) => r.circuitNo), after)
  assert.deepEqual(circuitRenumbering(rows), [])
}

test('按首次出现顺序重编，互换组号不合并分组', () => {
  checkRenumbering([2, 2, 2, 3, 3, 3, 1, 1], [1, 1, 1, 2, 2, 2, 3, 3])
  checkRenumbering([2, null, 1, 2, 1], [1, null, 2, 1, 2])
})

test('补齐跳号，单独一组也从 A 开始', () => {
  checkRenumbering([1, 3, 3, 9], [1, 2, 2, 3])
  checkRenumbering([null, 2], [null, 1])
})

test('无分组或首次出现的组号已连续时无需重编', () => {
  for (const numbers of [[], [null], [1, 2, null, 1, 3, 2]]) {
    assert.deepEqual(circuitRenumbering(numbers.map((circuitNo) => ({ circuitNo }))), [])
  }
})
