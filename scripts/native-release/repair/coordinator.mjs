import { existsSync } from 'node:fs'
import { join } from 'node:path'
import { isDeepStrictEqual } from 'node:util'
import { requireThat, seconds, sha256, stringify } from '../sign/json.mjs'
import { signRepairBuild } from '../sign/offline.mjs'
import { initRepairLedger, readRepairLedger, freezeRepairLedger, rotateRepairLedger,
  completeRepairLedger, repairLedgerPath, repairLedgerSha256 } from '../sign/repair-ledger.mjs'
import { executeRepair, frozenSummary, repairSnapshot } from '../control/validator.mjs'
import { checkVault, repairPaths } from '../control/storage.mjs'
import { handoff, checkApprovals } from './handoff.mjs'
import { checkTransition, makePlan } from './plan.mjs'
import { checkSigningOriginals, checkControlOriginals } from './originals.mjs'
import { checkArchivedHttps, checkBinding } from './registration.mjs'
import { witness } from './witness.mjs'

export { registrationHash } from './registration.mjs'

// The custodian supplies independently verified directories, public registration,
// live readers and an external monotonic checkpoint. No keys are accepted here.
export function coordinator(registration, checks, anchor, clock = seconds) {
  const reg = structuredClone(registration)
  const { root, ledger, tools, oldTrust, newTrust, roundId, resumeKey, audienceKey } = reg
  const config = { environment: 'isolated', root, trust: oldTrust, tools, resumeKey, audienceKey }
  checkTransition(oldTrust, newTrust, [resumeKey, audienceKey])
  const log = witness({ root: reg.witnessRoot, roundId, anchor, clock, registration: reg, verifyHistory, snapshots() {
    checkVault(repairPaths(root, reg))
    return {
      ledger: existsSync(repairLedgerPath(ledger, reg)) ? repairLedgerSha256(ledger, reg) : null,
      control: existsSync(join(root, 'public/state.json')) ? repairSnapshot(config, reg) : null,
    }
  } })
  let raw = null
  if (reg.plan) {
    const { bytes, rawA, rawX, checkedAt } = reg.plan
    const rebuilt = makePlan({ ...reg, id: reg.rotationId, rawA, rawX, now: checkedAt })
    requireThat(rebuilt.equals(bytes) && sha256(bytes) === reg.planSha256, '计划与原件不符')
  } else requireThat(!reg.planSha256, '缺少原计划')
  if (reg.frozen) {
    requireThat(reg.frozen.ledger.state.records[0].manifestSha256 === sha256(reg.plan.rawA), '原版与交接不符')
    raw = handoff(reg, reg.frozen.ledger, reg.frozen.control, Buffer.from(reg.plan.bytes))
    requireThat(sha256(raw) === reg.handoffSha256, '冻结证据不符')
  } else requireThat(!reg.handoffSha256, '缺失冻结依据')

  // A restart must supply the exact frozen evidence even if the only operation
  // is to reconcile an interrupted adoption or query an existing receipt.
  function verifyHistory(history, action) {
    if (reg.httpsSha256) checkArchivedHttps(reg, history[0].at)
    const intents = history.filter(e => e.type === 'intent' && e.action === 'adopt')
    if (!raw) {
      // guardRepair still permits an emergency pause or narrower audience when
      // handoff evidence has been lost. Never use this path to replay a receipt.
      requireThat(!intents.length || ['pause', 'cancel', 'challenge', 'submit'].includes(action), '缺失承接的冻结依据')
      return
    }
    for (const who of ['ledger', 'control']) {
      const stored = history.find(e => e.type === 'confirmed' && e.action === 'freeze' && e.side === who)
      requireThat(stored && history[stored.index - 1].frozen === sha256(stringify(reg.frozen[who])),
        '交接材料与锁内冻结原件不符')
    }
    const adopted = history.find(e => e.type === 'confirmed' && e.action === 'adopt' && e.side === 'ledger')
    for (const entry of intents) {
      requireThat(entry.side === 'ledger' || entry.side === 'control' && adopted?.index < entry.index,
        '承接顺序或回执不符')
      const retry = entry.side === 'control' &&
        !isDeepStrictEqual(entry.evidence, history[adopted.index - 1].evidence)
      checkApprovals(reg, raw, entry.evidence, entry.at, retry ? adopted.digest : null)
    }
  }

  function requireProbe(stage, expected) {
    const p = checks.readiness?.(stage, expected)
    requireThat(p?.stage === stage && p.snapshotSha256 === expected && Number.isSafeInteger(p.readers) &&
      p.readers > 0, '缺少本轮读服务核验或交付证明')
    checkBinding(reg, p)
  }

  function apply(side, action, fn, proof = null, requested) {
    return log.run(side, action, (fence, history) => {
      const confirmed = (who, op) => history.find(e =>
        e.type === 'confirmed' && e.action === op && e.side === who)
      const receipt = who => confirmed(who, 'adopt')
      const before = history.at(-1).current
      const both = op => confirmed('ledger', op) && confirmed('control', op)
      const adopted = receipt('ledger')
      const prior = adopted && history[adopted.index - 1].evidence
      function audit(who) {
        const done = receipt(who)
        requireThat(raw && done && adopted, '承接收据不完整')
        const intent = history[done.index - 1]
        requireThat(intent.evidence && intent.digest === done.digest &&
          intent.current[who] === (who === 'ledger' ? reg.frozen.ledger.sha256 : reg.frozen.control.snapshotSha256),
        '收据与冻结状态不符')
      }
      function verifyRotation(stage, state) {
        requireThat(raw && both('freeze'), '未独立登记冻结快照')
        if (stage === 'adopt') {
          requireThat(action === 'adopt' && !receipt(side) && proof, '缺少批准或换代已提交')
          if (side === 'control') audit('ledger')
          const spent = history.filter(e => e.type === 'aborted' && e.action === 'adopt')
            .map(e => history[e.index - 1].evidence)
          for (const old of spent) {
            requireThat(old.request.challenge !== proof.request.challenge &&
              ![old.ledger.approvalId, old.control.approvalId].some(value =>
                value === proof.ledger.approvalId || value === proof.control.approvalId), '已中止的批准不可复用')
          }
          const retry = side === 'control' && !isDeepStrictEqual(proof, prior)
          if (side === 'control' && history.some(e => e.side === 'control' &&
            e.action === 'adopt' && e.type === 'aborted')) requireThat(retry, '承接中止后须补批')
          requireThat(before.ledger === (side === 'ledger' ? reg.frozen.ledger.sha256 : adopted.digest) &&
            before.control === reg.frozen.control.snapshotSha256, '冻结后发生变化')
          if (retry) requireThat(proof.request.challenge !== prior.request.challenge &&
            proof.ledger.approvalId !== prior.ledger.approvalId && proof.control.approvalId !== prior.control.approvalId,
          '缺失步骤需要全新批准')
          return checkApprovals(reg, raw, proof, clock(), retry ? adopted.digest : null)
        }
        const info = side === 'ledger' ? state : state.repair
        requireThat(info.handoffSha256 === reg.handoffSha256 && info.rotationId === reg.rotationId, '跨代回执错误')
        audit(side)
        if (stage === 'complete') {
          audit('ledger')
          audit('control')
          requireThat(action === 'complete' && !confirmed(side, 'complete') &&
            ['ledger', 'control'].every(who => before[who] === (confirmed(who, 'complete') ?? receipt(who)).digest),
          '对账期间状态已变更')
        } else requireThat(stage === 'history', '换代检查错误')
        return true
      }
      if (action === 'adopt' || action === 'complete' || action === 'freeze') {
        const existing = confirmed(side, action)
        if (existing) {
          requireThat(isDeepStrictEqual(proof, history[existing.index - 1].evidence), '同号异内容')
          fence.checkFence('before', before[side])
          return { replay: true, receipt: existing }
        }
      }
      if (adopted && !both('complete')) {
        requireThat(['inspect', 'read', 'pause', 'cancel', 'adopt', 'complete', 'challenge', 'submit'].includes(action),
          '两端尚未完成对账')
      }
      if (action === 'sign' && confirmed('ledger', 'freeze')) requireThat(both('complete'), '冻结期间停签')
      const { plan, frozen, ...rest } = reg
      let restricted = false
      let liveGate
      function checkFence(stage, digest, state) {
        if (side === 'control' && stage === 'before') {
          const op = action === 'submit' ? state.pending?.action : action === 'challenge' ? requested : action
          restricted = !['pause', 'cancel', 'audience', 'withdraw', 'reject'].includes(op)
          if (action === 'submit' && both('complete') && ['activate', 'resume-empty'].includes(op)) {
            const afterStage = op === 'activate'
            const entry = history.findLast(e => e.type === 'confirmed' && e.side === 'control' &&
              e.action === (afterStage ? 'stage' : 'challenge'))
            requireThat(entry, '缺少控制端上一步证明')
            const name = afterStage ? (state.pending.sequence === 21n ? 'empty' : 'migrated') : 'paused'
            liveGate = () => requireProbe(name, history[entry.index - 1].current.control)
          }
        }
        if (restricted && stage !== 'after') {
          checkSigningOriginals(ledger, before.ledger, reg)
          liveGate?.()
        }
        if (action === 'sign' && stage !== 'after') {
          const index = stage === 'before' ? state.records.length : state.records.length - 1
          checkControlOriginals(root, before.control, index, checks.verifyAudience, reg)
          if (index !== 0) requireProbe(index === 1 ? 'empty' : 'migrated', before.control)
        }
        if (action === 'stage' && stage === 'commit') {
          const last = history.findLast(entry => entry.type === 'confirmed' && entry.side === 'ledger')
          const signed = last && history[last.index - 1].record
          const record = state.versions.at(-1)
          requireThat(last?.action === 'sign' && last.digest === before.ledger && signed?.status === 'signed' &&
            record.fields.jobId === signed.taskId && record.fields.sequence === signed.sequence &&
            record.fields.apkSha256 === signed.apkSha256 && record.fields.manifestSha256 === signed.manifestSha256 &&
            record.receiptSha256 === signed.receiptSha256 && record.sourceApprovalId === signed.approvalId &&
            record.candidateSha256 === signed.candidateSha256, '候选与本轮独立签包记录不符')
          if (record.fields.sequence > 20n) requireProbe(record.fields.sequence === 21n ? 'empty' : 'migrated', before.control)
        }
        let frozen = null
        if (action === 'freeze' && stage === 'commit') {
          const bound = side === 'control' ? frozenSummary(state, digest) : { state, sha256: digest }
          frozen = sha256(stringify(bound))
        }
        return fence.checkFence(stage, digest, state, frozen)
      }
      return fn({ ...rest, ...fence, clock, verifyRotation, checkFence }, history)
    }, proof)
  }

  function control(args, proof) {
    return apply('control', args[0], (session, history) => {
      if (args[0] === 'challenge' && args[1] === 'resume-empty' && history.some(e => e.action === 'freeze')) {
        requireThat(['ledger', 'control'].every(who => history.some(e => e.type === 'confirmed' &&
          e.side === who && e.action === 'complete')), '双端未完成，禁止恢复')
        requireProbe('paused', session.expectedSha256)
      }
      return executeRepair(config, args, checks, session)
    }, proof, args[1])
  }
  const actions = { init: initRepairLedger, read: readRepairLedger, freeze: freezeRepairLedger,
    adopt: rotateRepairLedger, complete: completeRepairLedger }
  return {
    ledger: (op, proof) => apply('ledger', op, ctx => actions[op](ctx), proof),
    sign: input => apply('ledger', 'sign', ctx => signRepairBuild(input, ctx)),
    control,
    inspect: () => control(['inspect']),
    evidence: log.inspect,
    reconcile: log.reconcile,
  }
}
