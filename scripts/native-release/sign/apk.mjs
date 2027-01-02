import { join, resolve } from 'node:path'
import { isDeepStrictEqual } from 'node:util'
import { probe, readFile, tool } from './io.mjs'
import { checkFields, parseJson, requireThat, seconds, sha256, utf8 } from './json.mjs'
import { checkAppMode, checkTrust, httpsApp, ordinaryApp } from './protocol.mjs'
import { validatePlan } from '../repair/plan.mjs'
import { checkOrdinaryRecipe, checkRepairTarget, repairRecipeDigest, verifyBuildHttps } from '../build/recipe.mjs'

const pkg = 'com.fitapp.nativeapp'
const limit = 268435456

export function apkBytes(path, size, digest) {
  const bytes = readFile(path, limit)
  requireThat(bytes.length === size && sha256(bytes) === digest, 'APK 长度或摘要不匹配')
  return bytes
}

function unsignedZip(bytes) {
  // No ZIP comment or ZIP64 in the pinned Gradle output. Signing blocks precede the central directory.
  const end = bytes.length - 22
  requireThat(end >= 0 && bytes.readUInt32LE(end) === 0x06054b50 && bytes.readUInt16LE(end + 20) === 0, 'APK 尾部无效')
  const start = bytes.readUInt32LE(end + 16)
  requireThat(start >= 16 && start + bytes.readUInt32LE(end + 12) === end
    && bytes.toString('latin1', start - 16, start) !== 'APK Sig Block 42', '拒绝已签名或异常 APK')
}

// Only the vetted Build Tools xmltree format is accepted. Fail closed on
// unknown elements, duplicate attributes and changes to permissions/components.
function elements(xml) {
  const found = []
  for (const line of xml.trim().split(/\r?\n/).map(s => s.trim())) {
    if (line.startsWith('N: ')) continue
    const tag = /^E: ([\w-]+) \(line=\d+\)$/.exec(line)
    if (tag) {
      found.push({ tag: tag[1], attrs: Object.create(null) })
      continue
    }
    const attr = /^A: (?:http:\/\/schemas\.android\.com\/apk\/res\/android:)?(\w+)(?:\(0x[\da-f]+\))?=(.*)$/.exec(line)
    const attrs = found.at(-1)?.attrs
    requireThat(attr && attrs && !Object.hasOwn(attrs, attr[1]), 'AndroidManifest 属性无效')
    const raw = attr[2]
    const quoted = /^"([^"]*)"(?: \(Raw: "\1"\))?$/.exec(raw)
    attrs[attr[1]] = quoted ? quoted[1] : raw
  }
  return found
}

// Use the same checks on the original, the aligned copy before signing and the signed APK.
export function checkApkManifest(path, applicationId, tools) {
  requireThat(applicationId === ordinaryApp || applicationId === httpsApp, '只允许签署隔离演练包')
  const metadata = tool(tools, 'aapt2', ['dump', 'badging', resolve(path)])
  requireThat(metadata.startsWith("package: name='" + applicationId + "' ")
    && !/^application-debuggable/m.test(metadata) && !/^package: .* split=/m.test(metadata), '单包身份不符')
  const xml = tool(tools, 'aapt2', ['dump', 'xmltree', resolve(path), '--file', 'AndroidManifest.xml'])
  const all = elements(xml)
  function take(tag, name) {
    const matches = all.filter(e => e.tag === tag && (!name || e.attrs.name === name))
    requireThat(matches.length === 1, '缺少或重复 Android 组件 ' + tag)
    all.splice(all.indexOf(matches[0]), 1)
    return matches[0].attrs
  }
  const root = take('manifest')
  requireThat(root.package === applicationId && (root.versionCodeMajor ?? '0') === '0'
    && !Object.keys(root).some(k => /split|sharedUser/i.test(k)), '单包身份不符')
  const sdk = take('uses-sdk')
  requireThat(sdk.minSdkVersion === '26' && sdk.targetSdkVersion === '34' && !sdk.maxSdkVersion, 'SDK 不符')
  const app = take('application', pkg + '.FitApplication')
  requireThat((app.debuggable ?? 'false') === 'false' && (app.testOnly ?? 'false') === 'false'
    && app.allowBackup === 'false' && app.usesCleartextTraffic === 'false'
    && !app.networkSecurityConfig && !app.isSplitRequired && !app.hasCode, '应用安全配置不符')
  const main = take('activity', pkg + '.MainActivity')
  // APKs without resources have no per-locale application-label lines.
  const label = /^application: label='([^']*)' /m.exec(metadata)?.[1]
  if (applicationId === httpsApp) {
    // A literal has no locale, night-mode or other resource overrides.
    requireThat(app.label === 'Fit R9 升级演练' && label === app.label, 'R9 应用展示名不符')
    requireThat(metadata.split(/\r?\n/).filter(line => line.startsWith('launchable-activity:')).length === 1 &&
      /^launchable-activity: name='com\.fitapp\.nativeapp\.MainActivity' /m.test(metadata), 'R9 桌面启动入口不符')
    requireThat(main.label === undefined && !all.some(e => e.tag === 'intent-filter' && e.attrs.label !== undefined),
      'R9 启动入口禁止覆盖展示名')
  } else if (app.label !== undefined || /^launchable-activity:/m.test(metadata)) {
    // Legacy inert fixtures have neither a label nor a launcher.
    requireThat(label === 'Fit Native 升级演练', '普通演练应用展示名不符')
  }

  for (const permission of ['INTERNET', 'VIBRATE', 'ACCESS_NETWORK_STATE', 'REQUEST_INSTALL_PACKAGES']) {
    const attrs = take('uses-permission', 'android.permission.' + permission)
    requireThat(!attrs.maxSdkVersion, '必要权限受限')
  }
  const dynamic = applicationId + '.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION'
  take('uses-permission', dynamic)
  requireThat(['2', '0x2', '0x00000002'].includes(take('permission', dynamic).protectionLevel), '动态接收器权限不符')
  const profile = take('receiver', 'androidx.profileinstaller.ProfileInstallReceiver')
  const files = take('provider', 'androidx.core.content.FileProvider')
  const startup = take('provider', 'androidx.startup.InitializationProvider')
  requireThat(main.exported === 'true'
    && take('receiver', pkg + '.update.InstallReceiver').exported === 'false'
    && take('service', 'androidx.room.MultiInstanceInvalidationService').exported === 'false'
    && files.exported === 'false' && files.grantUriPermissions === 'true' && files.authorities === applicationId + '.pictures'
    && startup.exported === 'false' && startup.authorities === applicationId + '.androidx-startup'
    && profile.exported === 'true' && profile.permission === 'android.permission.DUMP', '组件暴露范围不符')
  requireThat(all.every(e => ['intent-filter', 'meta-data', 'action', 'category'].includes(e.tag)), '存在未经核对的组件或权限')
  return root
}

function inspect(path, expected, trust, tools, mode, repair, at) {
  checkTrust(trust)
  if (repair !== undefined) checkRepairTarget(expected, trust, repair)
  else checkAppMode(trust, false)
  const { applicationId, apiOrigin, trustEpoch, signerSha256, manifestKeys } = trust
  requireThat(expected.applicationId === applicationId && expected.apiOrigin === apiOrigin && expected.trustEpoch === trustEpoch
    && expected.signerSha256 === signerSha256 && expected.minSdk === 26, 'APK 目标不符')
  const root = checkApkManifest(path, applicationId, tools)
  requireThat(root.versionName === expected.versionName && root.versionCode === String(expected.versionCode), '单包身份不符')
  const [config, changelog, asset, httpsAsset, ...fields] = probe(tools, mode, path).split(/\r?\n/)
  let oldKeys
  if (repair?.role === 'B') {
    requireThat(asset !== '-', '修复版缺少计划资产')
    const plan = validatePlan(Buffer.from(asset, 'base64'), trust, repair.planSha256)
    oldKeys = plan.oldKeys
    requireThat(plan.normal.payload.sourceCommit === expected.sourceCommit, '计划与实际来源提交不符')
  } else requireThat(asset === '-', '仅修复版允许计划资产')
  if (Object.hasOwn(repair ?? {}, 'httpsSha256')) {
    requireThat(httpsAsset !== '-', '隔离 HTTPS 包缺少描述资产')
    verifyBuildHttps(Buffer.from(httpsAsset, 'base64'), trust, repair, tools.javaHome, oldKeys, at)
  } else requireThat(httpsAsset === '-', '非专用包禁止 HTTPS 描述资产')
  const actual = parseJson(Buffer.from(config, 'base64'))
  requireThat(isDeepStrictEqual(actual, { applicationId, apiOrigin, trustEpoch, signerSha256, manifestKeys, enabled: true }),
    '包内信任配置不符')
  checkDex(expected, fields, repair, manifestKeys)
  const history = utf8(Buffer.from(changelog, 'base64')).replaceAll('\r\n', '\n').split(/^## /m)
  const [version, ...text] = (history[1] ?? '').split('\n')
  requireThat(history.length === 2 && version === expected.versionName && text.join('\n').trim() === expected.notes
    && !expected.notes.includes('### '), '包内用户说明不符')
}

function checkDex(expected, fields, repair, manifestKeys) {
  const { applicationId, apiOrigin, trustEpoch, signerSha256 } = expected
  const https = Object.hasOwn(repair ?? {}, 'httpsSha256')
  const constants = {
    DEBUG: false, APPLICATION_ID: applicationId, BUILD_TYPE: 'updateTest', VERSION_CODE: expected.versionCode,
    VERSION_NAME: expected.versionName, API: apiOrigin + '/api', NATIVE_UPDATES_ENABLED: true,
    UPDATE_SIGNER_SHA256: signerSha256, UPDATE_TRUST_EPOCH: trustEpoch,
  }
  if (manifestKeys !== undefined) constants.UPDATE_KEYS = manifestKeys.join(',')
  else {
    requireThat(fields.some(field => /^UPDATE_KEYS=.+/.test(field)), 'DEX 缺少清单公钥')
    fields = fields.filter(field => !field.startsWith('UPDATE_KEYS='))
  }
  // Earlier ordinary builds lack both fields. A partial pair or any nonempty value fails closed.
  if (repair !== undefined || fields.some(field => field.startsWith('UPDATE_REPAIR_'))) {
    constants.UPDATE_REPAIR_ROLE = repair?.role ?? ''
    constants.UPDATE_REPAIR_SHA256 = repair?.planSha256 ?? ''
  }
  if (https || fields.some(field => field.startsWith('UPDATE_HTTPS_'))) {
    constants.UPDATE_HTTPS_SHA256 = https ? repair.httpsSha256 : ''
    constants.UPDATE_HTTPS_ROUND = https ? repair.roundId : ''
  }
  requireThat(isDeepStrictEqual(fields, Object.keys(constants).sort().map(key => key + '=' + constants[key])),
    'DEX BuildConfig 不匹配')
}

// Only the pinned local drill omits trust and tools. It supplies no independent
// manifest keys until signing, but we can already reject mixed-mode assets and DEX.
export function verifyLocalDrill(path, receipt) {
  requireThat(checkOrdinaryRecipe(receipt) === 'local', '仅本地两版脚本可使用此探针')
  unsignedZip(apkBytes(path, receipt.unsignedBytes, receipt.unsignedSha256))
  const [, , asset, httpsAsset, ...fields] = probe({ javaHome: process.env.JAVA_HOME }, 'unsigned', path).split(/\r?\n/)
  requireThat(asset === '-' && httpsAsset === '-', '普通包不得含演练专用资产')
  checkDex(receipt, fields)
}

export function verifyUnsigned(path, receipt, trust, tools, repair) {
  if (repair !== undefined) {
    requireThat(receipt.recipeSha256 === repairRecipeDigest(receipt, trust, repair), '修复配方摘要不符')
  } else checkOrdinaryRecipe(receipt)
  unsignedZip(apkBytes(path, receipt.unsignedBytes, receipt.unsignedSha256))
  inspect(path, receipt, trust, tools, 'unsigned', repair)
}

// Only archive replay supplies the recorded signing or staging time. Live callers omit audit.
export function verifyApk(path, manifest, trust, tools, repair, audit) {
  if (audit !== undefined) {
    checkFields(audit, { at: v => Number.isSafeInteger(v) && v > 0 && v <= seconds() })
  }
  apkBytes(path, manifest.apkBytes, manifest.apkSha256)
  tool(tools, 'zipalign', ['-c', '-p', '4', resolve(path)])
  const report = tool(tools, 'java', ['-Duser.language=en', '-jar', join(tools.buildTools, 'lib/apksigner.jar'),
    'verify', '--verbose', '--print-certs', '--min-sdk-version', '26', resolve(path)]).split(/\r?\n/)
  const cert = report.filter(line => /^Signer #\d+ certificate SHA-256 digest: /.test(line))
  requireThat(report.includes('Number of signers: 1')
    && report.includes('Verified using v2 scheme (APK Signature Scheme v2): true')
    && !report.some(line => /^Verified using v3.*: true$/.test(line))
    && cert.length === 1 && cert[0] === 'Signer #1 certificate SHA-256 digest: ' + trust.signerSha256, '签名方案或证书不匹配')
  inspect(path, manifest, trust, tools, 'signed', repair, audit?.at)
}
