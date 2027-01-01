// Trusted recipe shared by the host collector, offline signer and distribution controller.
import { existsSync } from 'node:fs'
import { join } from 'node:path'
import { readFile } from '../sign/io.mjs'
import { checkFields, requireThat, sha256, stringify } from '../sign/json.mjs'
import { checkTrust, isolatedOrigin, parsePin } from '../sign/protocol.mjs'
import { verifyHttps } from '../https/policy.mjs'

const prelude = `set -eu
umask 077
mkdir -p "$GRADLE_USER_HOME" /private/home /private/tmp
cp -R /seed/. "$GRADLE_USER_HOME"
cd /src/android-native
exec ./gradlew --offline --no-daemon --no-build-cache --no-configuration-cache \\
  --project-cache-dir /private/project -Pkotlin.compiler.execution.strategy=in-process \\
  -Duser.home=/private/home -Djava.io.tmpdir=/private/tmp \\
  -PfitApi=https://updates.test.invalid/api -PupdateTestTrust=/pins.properties -PupdateTestCode="$CODE" \\
`
const tests = ':app:testUpdateTestUnitTest :app:assembleUpdateTest'
const ordinary = prelude + '  :app:testReleaseUnitTest :app:lintRelease :app:assembleRelease ' + tests
export const recipeDigest = sha256(ordinary)

// The optional local two-version runner is part of this trusted installation.
// Neither a candidate pathname nor an extra digest supplied by a caller is accepted.
export function checkOrdinaryRecipe({ recipeSha256 }) {
  if (recipeSha256 === recipeDigest) return 'isolated'
  const local = join(import.meta.dirname, '..', 'drill.mjs')
  requireThat(existsSync(local) && recipeSha256 === sha256(readFile(local, 256 * 1024)), '普通构建配方未获准')
  return 'local'
}

const versions = { A: 2, B: 3, C: 4 }
const hash = v => typeof v === 'string' && /^[a-f0-9]{64}$/.test(v)

export function checkHttpsTarget({ apiOrigin, httpsSha256 }) {
  requireThat(hash(httpsSha256) && isolatedOrigin(apiOrigin) && apiOrigin.startsWith('https://127.0.0.1:'),
    '隔离 HTTPS 需要本轮描述摘要和规范回环源')
}

export function verifyBuildHttps(bytes, trust, repair, javaHome, oldKeys, at) {
  const { apiOrigin, manifestKeys, receiptKey, signingApprovalKey, approvalKey } = trust
  const { roundId, httpsSha256 } = repair
  const policy = verifyHttps(bytes, { roundId, apiOrigin, httpsSha256, javaHome, oldKeys,
    manifestKeys: [...manifestKeys, receiptKey, signingApprovalKey, approvalKey].filter(pin => pin !== undefined) }, at)
  requireThat(![policy.caSha256, policy.leafSha256].includes(trust.signerSha256), 'HTTPS 禁止复用 APK 证书')
}

function checkRepair(repair) {
  const https = Object.hasOwn(repair, 'httpsSha256')
  checkFields(repair, {
    roundId: v => typeof v === 'string' && /^[a-f0-9]{32}$/.test(v),
    role: v => typeof v === 'string' && Object.hasOwn(versions, v),
    planSha256: v => repair.role === 'B' ? hash(v) : v === null,
    ...(https ? { httpsSha256: hash } : {}),
  })
  return https
}

export function commandFor(repair) {
  if (repair === undefined) return ordinary
  const https = checkRepair(repair)
  return prelude + '  -PupdateTestRepairRole=' + repair.role +
    (repair.role === 'B' ? ' -PupdateTestRepairPlan=/repair-plan.json' : '') +
    (https ? ' -PupdateTestHttps=/isolated-https.json -PupdateTestHttpsSha256=' + repair.httpsSha256 +
      ' -PupdateTestHttpsRound=' + repair.roundId : '') + ' ' + tests
}

export function checkRepairTarget(target, trust, repair) {
  requireThat(!Object.hasOwn(trust, 'httpsSha256'), 'HTTPS 摘要仅允许登记在演练角色中')
  const https = checkRepair(repair)
  if (https) checkHttpsTarget({ apiOrigin: trust.apiOrigin, httpsSha256: repair.httpsSha256 })
  const code = versions[repair.role]
  requireThat(target.versionCode === code && target.versionName === '0.1.' + code && target.minSdk === 26 &&
    target.applicationId === trust.applicationId && target.apiOrigin === trust.apiOrigin &&
    target.signerSha256 === trust.signerSha256 && target.trustEpoch === trust.trustEpoch &&
    trust.trustEpoch === (code === 2 ? 1 : 2) && trust.manifestKeys.length === 2,
  '修复配方与目标、版本或信任代次不符')
}

// Project to this exact order. Neither generated output attributes nor the digest itself are inputs.
export function repairRecipeDigest(receipt, trust, repair) {
  checkTrust(trust)
  checkRepairTarget(receipt, trust, repair)
  const { schema, keyId, applicationId, apiOrigin, signerSha256, trustEpoch, versionCode, versionName, minSdk,
    notes, taskId, approvalId, sourceCommit, sourceSha256, environmentSha256, dependenciesSha256, ciRun } = receipt
  const { manifestKeys, receiptKey, signingApprovalKey, approvalKey } = trust
  requireThat(schema === 1 && keyId === parsePin(receiptKey).id && signingApprovalKey && approvalKey,
    '修复配方的来源身份不完整')
  const https = Object.hasOwn(repair, 'httpsSha256')
  return sha256(stringify({
    domain: https ? 'fit-native-repair-https-build-v1' : 'fit-native-repair-build-v1', command: commandFor(repair),
    roundId: repair.roundId, role: repair.role, planSha256: repair.planSha256,
    ...(https ? { httpsSha256: repair.httpsSha256 } : {}),
    source: { schema, keyId, taskId, approvalId, sourceCommit, sourceSha256, environmentSha256, dependenciesSha256, ciRun },
    target: { applicationId, apiOrigin, channel: 'stable', signerSha256, trustEpoch, versionCode, versionName, minSdk, notes },
    pins: { manifestKeys, receiptKey, signingApprovalKey, approvalKey },
  }))
}
