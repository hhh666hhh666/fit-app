// Independent, append-only witness for a single isolated round. anchor must be
// separately held and supply atomic compare-and-set. A local mock is not DR evidence.
import { randomBytes } from 'node:crypto'
import { mkdirSync, readdirSync, rmdirSync } from 'node:fs'
import { join } from 'node:path'
import { isDeepStrictEqual } from 'node:util'
import { checkDirectory, newPrivateDir, readFile, saveNew } from '../sign/io.mjs'
import { parseJson, requireThat, seconds, sha256, stringify } from '../sign/json.mjs'
import { checkBinding, checkLiveHttps, httpsBinding, registrationHash } from './registration.mjs'

const hex = s => typeof s === 'string' && /^[0-9a-f]{64}$/.test(s)
const initial = { ledger: null, control: null }
const limit = 65536

function format(root, roundId, registration) {
  const binding = httpsBinding(registration === undefined ? {} : registration)
  if (registration) requireThat(root === registration.witnessRoot && roundId === registration.roundId,
    '见证路径或轮次与登记不符')
  const https = !!binding.httpsSha256
  return {
    header: https ? { schema: 2, ...binding } : {},
    path: i => join(root, (https ? 'https-' : '') + i + '.json'),
    expected: registration && registrationHash(registration),
  }
}

export function initWitness(root, roundId, anchor, registry, registration) {
  const { header, path, expected } = format(root, roundId, registration)
  if (registration) requireThat(registry === expected, '独立登记摘要不符')
  requireThat(hex(registry) && /^[0-9a-f]{32}$/.test(roundId) && anchor.get() === null, '轮次已登记或编号无效')
  const at = checkLiveHttps(registration) ?? seconds()
  newPrivateDir(root)
  const raw = stringify({ ...header, roundId, index: 0, registry, previous: null, current: initial, at, type: 'start' })
  saveNew(path(0), raw)
  requireThat(anchor.advance(null, sha256(raw)) === true, '独立登记失败')
}

export function witness({ root, roundId, anchor, snapshots, clock = seconds, registration, verifyHistory }) {
  const { header, path, expected } = format(root, roundId, registration)
  const lock = join(root, 'writing')
  function load(action) {
    checkDirectory(root)
    const names = readdirSync(root).filter(name => name !== 'writing')
    requireThat(names.length > 0 && names.length <= 512, '交接记录缺失或过多')
    const history = []
    let tip = null
    for (let i = 0; i < names.length; i++) {
      const raw = readFile(path(i), limit)
      const event = parseJson(raw)
      requireThat(event.roundId === roundId && event.index === i && event.previous === tip &&
        event.schema === header.schema && event.at >= (history.at(-1)?.at ?? 1), '独立记录断链或时间回退')
      checkBinding(header, event)
      tip = sha256(raw)
      history.push(event)
    }
    requireThat(anchor.get() === tip && clock() >= history.at(-1).at, '外部检查点不符')
    // These checks also apply to evidence reads and independent reconciliation.
    if (registration) requireThat(history[0].registry === expected, '独立登记与本轮身份不符')
    verifyHistory?.(history, action)
    return { history, tip }
  }

  function exclusive(work, action) {
    checkDirectory(root)
    mkdirSync(lock, { mode: 0o700 }) // Never break an existing writer lock on timeout.
    let active = true
    try {
      const log = load(action)
      const owner = randomBytes(16).toString('hex')
      const valid = () => {
        requireThat(active && log.tip === anchor.get(), '独占权失效')
        checkDirectory(lock)
      }
      function append(type, current, data) {
        valid()
        const at = clock()
        const index = log.history.length
        requireThat(at >= log.history.at(-1).at && index < 512, '登记时间回退或记录已满')
        const event = { ...header, roundId, index, previous: log.tip, owner, current, at, type, ...data }
        // An adoption intent must be verifiable at the precise second that will be
        // journalled, even if the approval expires between the first check and append.
        if (type === 'intent' && data.action === 'adopt') verifyHistory?.([...log.history, event], action)
        const raw = stringify(event)
        const file = path(index)
        requireThat(Buffer.byteLength(raw) <= limit, '交接记录超限')
        saveNew(file, raw)
        const next = sha256(readFile(file, limit))
        requireThat(next === sha256(raw) && anchor.advance(log.tip, next) === true, '登记回读失败')
        log.tip = next
        log.history.push(parseJson(raw))
      }
      return work(log.history, valid, append)
    } finally {
      active = false
      rmdirSync(lock)
    }
  }

  function check(current) {
    requireThat(isDeepStrictEqual(current, snapshots()), '两端原件与独立记录不符')
  }
  function run(side, action, work, evidence = null) {
    requireThat(['ledger', 'control'].includes(side) && /^[a-z-]{1,32}$/.test(action), '动作无效')
    return exclusive((history, valid, append) => {
      const last = history.at(-1)
      requireThat(last.type !== 'intent', '待对账，禁止继续')
      const current = { ...last.current }
      check(current)
      let pending = null
      let started = false
      function checkFence(stage, digest, state, frozen = null) {
        valid()
        if (stage === 'before') {
          requireThat(!started && current[side] === digest, '锁内前态不符')
          started = true
        } else if (stage === 'commit') {
          requireThat(started && !pending && hex(digest), '未经核对或重复提交')
          if (header.httpsSha256) checkBinding(header, side === 'ledger' ? state : state.repair)
          check(current)
          const { sequence, taskId, reservedAt, signedAt, approvalId, approvalSha256, receiptSha256,
            manifestSha256, apkSha256, candidateSha256, status } = state?.records?.at(-1) ?? {}
          const record = taskId ? { sequence, taskId, reservedAt, signedAt, approvalId, approvalSha256,
            receiptSha256, manifestSha256, apkSha256, candidateSha256, status } : null
          append('intent', { ...current }, { side, action, digest, evidence, record, frozen })
          pending = digest
        } else {
          requireThat(stage === 'after' && started && digest === (pending ?? current[side]), '写入结果不符')
          const next = { ...current, [side]: digest }
          check(next)
          if (pending) append('confirmed', next, { side, action, digest })
          current[side] = digest
          pending = null
        }
        return true
      }
      const result = work({ expectedSha256: current[side], checkFence }, structuredClone(history))
      requireThat(!result?.then && started && !pending, '只能同步执行且必须完成回读')
      valid()
      check(current)
      return result
    }, action)
  }

  // No data is re-signed or replayed. After fencing the old writer, an
  // independent operator must check the exact action, history and stored bytes.
  function reconcile(expectedTip, verifyEvidence) {
    return exclusive((history, valid, append) => {
      const last = history.at(-1)
      requireThat(last.type === 'intent' && anchor.get() === expectedTip, '无匹配的待核记录')
      const next = { ...last.current, [last.side]: last.digest }
      const current = snapshots()
      const committed = isDeepStrictEqual(next, current)
      requireThat(committed || isDeepStrictEqual(last.current, current), '未知写入，保持关闭')
      const receipt = verifyEvidence(structuredClone(last), committed)
      requireThat(hex(receipt), '需独立确认原件、批准和旧执行权已失效')
      valid()
      check(current)
      append(committed ? 'confirmed' : 'aborted', current, {
        side: last.side, action: last.action, digest: last.digest, receipt,
      })
    })
  }
  return { run, reconcile, inspect: () => load() }
}
