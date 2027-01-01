import assert from 'node:assert/strict'
import { mkdtempSync, rmSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import test from 'node:test'
import { sha256 } from '../sign/json.mjs'
import { initWitness, witness } from './witness.mjs'

function setup(t) {
  const dir = mkdtempSync(join(tmpdir(), 'fit-witness-'))
  t.after(() => rmSync(dir, { recursive: true, force: true }))
  const root = join(dir, 'log')
  const roundId = 'a'.repeat(32)
  const live = { ledger: null, control: null }
  let tip = null
  const anchor = { get: () => tip, advance: (previous, digest) => {
    if (previous !== tip) return false
    tip = digest
    return true
  } }
  const options = { root, roundId, anchor, snapshots: () => ({ ...live }) }
  initWitness(root, roundId, anchor, sha256('registration'))
  const log = witness(options)
  function change(side, digest, stop) {
    return log.run(side, 'adopt', ({ checkFence, expectedSha256 }) => {
      checkFence('before', expectedSha256)
      checkFence('commit', digest)
      if (stop === 'before') throw Error('before')
      live[side] = digest
      if (stop === 'after') throw Error('after')
      checkFence('after', digest)
    })
  }
  return { root, live, anchor, options, log, change }
}

test('both snapshots must match the separately held tip after restart', t => {
  const { live, options, change, root, anchor } = setup(t)
  const first = anchor.get()
  change('ledger', sha256('A'))
  change('control', sha256('B'))
  const reopened = witness(options)
  assert.deepEqual(reopened.inspect().history.at(-1).current, live)
  Object.assign(live, { ledger: null, control: null })
  assert.throws(() => change('ledger', sha256('rollback')), /原件/)
  assert.throws(() => witness({ ...options, anchor: { get: () => first } }).inspect(), /检查点/)
  writeFileSync(join(root, '1.json'), '{}')
  assert.throws(() => reopened.inspect(), /断链/)
})

test('old, concurrent and time-reversed execution cannot advance the registration', t => {
  const { log, change, options } = setup(t)
  let late
  log.run('control', 'inspect', ({ checkFence }) => {
    late = checkFence
    checkFence('before', null)
    assert.throws(() => change('ledger', sha256('other')), { code: 'EEXIST' })
  })
  assert.throws(() => late('commit', sha256('late')), /独占/)
  assert.throws(() => witness({ ...options, clock: () => 1 }).inspect(), /检查点/)
  assert.equal(log.inspect().history.length, 1)
})

for (const stop of ['before', 'after']) test('reconcile a single pending action ' + stop + ' replacement', t => {
  const { log, live, change, anchor } = setup(t)
  const digest = sha256('next')
  assert.throws(() => change('ledger', digest, stop), new RegExp(stop))
  assert.throws(() => change('control', sha256('other')), /待对账/)
  const tip = anchor.get()
  const committed = stop === 'after'
  assert.throws(() => log.reconcile(tip, () => false), /独立确认/)
  live.control = sha256('conflict')
  assert.throws(() => log.reconcile(tip, () => digest), /未知写入/)
  live.control = null
  log.reconcile(tip, (intent, readBack) => {
    assert.equal(readBack, committed)
    assert.equal(intent.digest, digest)
    return sha256('verified')
  })
  assert.equal(log.inspect().history.at(-1).type, committed ? 'confirmed' : 'aborted')
  assert.throws(() => log.reconcile(tip, () => digest), /待核/)
})
