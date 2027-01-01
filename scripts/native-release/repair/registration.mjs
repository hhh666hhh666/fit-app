import { checkHttpsTarget } from '../build/recipe.mjs'
import { inspectHttps, verifyHttps } from '../https/policy.mjs'
import { requireThat, seconds, sha256, stringify } from '../sign/json.mjs'

// Only absence selects RFC 0007. Never project an invalid value to an omitted JSON field.
export function httpsBinding(value) {
  requireThat(value && typeof value === 'object' && !Array.isArray(value), '隔离连接登记无效')
  if (!Object.hasOwn(value, 'httpsSha256')) return {}
  const { httpsSha256 } = value
  requireThat(typeof httpsSha256 === 'string' && /^[0-9a-f]{64}$/.test(httpsSha256), '隔离连接摘要无效')
  return { httpsSha256 }
}

export function checkBinding(expected, ...actual) {
  const { httpsSha256 } = httpsBinding(expected)
  requireThat(actual.every(value => httpsBinding(value).httpsSha256 === httpsSha256 &&
    !Object.hasOwn(value, 'httpsPolicy')), '隔离连接与独立登记不符')
}

export function registeredBinding(reg) {
  const binding = httpsBinding(reg)
  requireThat(!!binding.httpsSha256 === Object.hasOwn(reg, 'httpsPolicy'), '隔离连接描述缺失或多余')
  for (const trust of [reg.oldTrust, reg.newTrust]) {
    checkBinding({}, trust)
    if (binding.httpsSha256) checkHttpsTarget({ apiOrigin: trust.apiOrigin, ...binding })
  }
  if (binding.httpsSha256) {
    requireThat(reg.oldTrust.apiOrigin === reg.newTrust.apiOrigin, '禁止跨代更换回环源')
    requireThat(reg.httpsPolicy instanceof Uint8Array && reg.httpsPolicy.length <= 16384 &&
      sha256(reg.httpsPolicy) === binding.httpsSha256, '隔离连接描述与登记摘要不符')
  }
  return binding
}

// Only the independent registration sees all roles and both generations at once.
// Keep the public description outside both ledgers and the append-only journal.
function checkPolicy(reg, verify) {
  const { oldTrust, newTrust, resumeKey, audienceKey, roundId, tools } = reg
  const binding = registeredBinding(reg)
  if (!binding.httpsSha256) return
  const keys = [resumeKey, audienceKey]
  for (const trust of [oldTrust, newTrust]) {
    keys.push(...trust.manifestKeys, trust.receiptKey, trust.signingApprovalKey, trust.approvalKey)
  }
  const policy = verify(reg.httpsPolicy, { ...binding, roundId, javaHome: tools?.javaHome,
    apiOrigin: oldTrust.apiOrigin, manifestKeys: [...new Set(keys)] })
  requireThat(![policy.caSha256, policy.leafSha256].includes(oldTrust.signerSha256), '禁止复用 APK 证书')
  return policy
}

function checkWindow(policy, at) {
  requireThat(Number.isSafeInteger(at) && at >= policy.notBefore && at < policy.notAfter, 'HTTPS 授权期限无效')
}

export function checkArchivedHttps(reg, at) {
  const policy = checkPolicy(reg, inspectHttps)
  if (policy) checkWindow(policy, at)
}

export function checkLiveHttps(reg, now) {
  if (reg === undefined || (!Object.hasOwn(reg, 'httpsSha256') && !Object.hasOwn(reg, 'httpsPolicy'))) return
  const policy = checkPolicy(reg, verifyHttps)
  // Always check the wall clock as well as the controller and independent clocks.
  if (now && now !== seconds) checkWindow(policy, now())
  if (reg.clock && reg.clock !== seconds && reg.clock !== now) checkWindow(policy, reg.clock())
  const at = seconds()
  checkWindow(policy, at)
  return at
}

export function repairRole(reg, index) {
  const role = ['A', 'B', 'C'][index]
  requireThat(role, '仅接受三版演练原件')
  return { roundId: reg.roundId, role, planSha256: role === 'B' ? reg.planSha256 : null, ...httpsBinding(reg) }
}

// Only the migration plan and the frozen handoff may be added after registration.
export function registrationHash(reg) {
  const { root, ledger, witnessRoot, tools, oldTrust, newTrust, roundId, rotationId, sourceCommit,
    resumeKey, audienceKey } = reg
  checkPolicy(reg, inspectHttps)
  const fixed = { root, ledger, witnessRoot, tools, oldTrust, newTrust, roundId, rotationId,
    sourceCommit, resumeKey, audienceKey, ...httpsBinding(reg) }
  const extra = ['httpsPolicy', 'plan', 'planSha256', 'frozen', 'handoffSha256']
  requireThat(Object.keys(reg).every(key => Object.hasOwn(fixed, key) || extra.includes(key)), '独立登记含未知字段')
  return sha256(stringify(fixed))
}
