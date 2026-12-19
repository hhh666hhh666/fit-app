import { test } from 'node:test'
import assert from 'node:assert/strict'
import { convertEnergy } from './src/utils/energy.ts'

test('标签热量按 4.184 换算，空白不变成零', () => {
  assert.equal(convertEnergy('418.4', '大卡'), '100')
  assert.equal(convertEnergy('100', '千焦'), '418.4')
  assert.equal(convertEnergy('1000', '大卡'), '239.01')
  assert.equal(convertEnergy('3765.6', '大卡'), '900')
  assert.equal(convertEnergy('0', '千焦'), '0')
  assert.equal(convertEnergy('', '大卡'), '')
  assert.equal(convertEnergy('.', '大卡'), '.')
})
