import assert from 'node:assert/strict'
import { spawnSync } from 'node:child_process'
import { mkdirSync, writeFileSync } from 'node:fs'
import { join } from 'node:path'
import { stringify } from './json.mjs'
import { tool } from './io.mjs'
import { httpsApp } from './protocol.mjs'

// A synthetic, non-runnable APK. Never pass untrusted source or a candidate to javac.
export function synthetic(dir, tools, trust, repair, planBytes, httpsBytes) {
  const { javaHome, buildTools } = tools
  const { applicationId: app, apiOrigin, signerSha256, trustEpoch, manifestKeys } = trust
  const code = repair?.role ? { A: 2, B: 3, C: 4 }[repair.role] : 2
  const apk = join(dir, 'unsigned.apk')
  const assets = join(dir, 'assets')
  mkdirSync(assets)
  writeFileSync(join(assets, 'native-update.json'), stringify({
    applicationId: app, apiOrigin, signerSha256, trustEpoch, manifestKeys, enabled: true,
  }))
  writeFileSync(join(assets, 'CHANGELOG.md'), '## 0.1.' + code + '\n\nUpdates.\n')
  if (planBytes !== undefined) writeFileSync(join(assets, 'repair-plan.json'), planBytes)
  if (httpsBytes !== undefined) writeFileSync(join(assets, 'isolated-https.json'), httpsBytes)
  const xml = [
    '<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="' + app + '"',
    'android:versionCode="' + code + '" android:versionName="0.1.' + code + '">',
    '<uses-sdk android:minSdkVersion="26" android:targetSdkVersion="34"/>',
    ...['INTERNET', 'VIBRATE', 'ACCESS_NETWORK_STATE', 'REQUEST_INSTALL_PACKAGES'].map(p =>
      '<uses-permission android:name="android.permission.' + p + '"/>'),
    '<permission android:name="' + app + '.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION" android:protectionLevel="signature"/>',
    '<uses-permission android:name="' + app + '.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION"/>',
    '<application android:name="com.fitapp.nativeapp.FitApplication" android:allowBackup="false" android:usesCleartextTraffic="false"',
    app === httpsApp ? 'android:label="Fit R9 升级演练">' : 'android:label="Fit Native 升级演练">',
    '<activity android:name="com.fitapp.nativeapp.MainActivity" android:exported="true">',
    '<intent-filter><action android:name="android.intent.action.MAIN"/><category android:name="android.intent.category.LAUNCHER"/></intent-filter>',
    '</activity>',
    '<service android:name="androidx.room.MultiInstanceInvalidationService" android:exported="false"/>',
    '<receiver android:name="com.fitapp.nativeapp.update.InstallReceiver" android:exported="false"/>',
    '<receiver android:name="androidx.profileinstaller.ProfileInstallReceiver" android:exported="true" android:permission="android.permission.DUMP"/>',
    '<provider android:name="androidx.core.content.FileProvider" android:exported="false" android:grantUriPermissions="true" android:authorities="' + app + '.pictures"/>',
    '<provider android:name="androidx.startup.InitializationProvider" android:exported="false" android:authorities="' + app + '.androidx-startup"/>',
    '</application></manifest>',
  ].join('\n')
  const manifest = join(dir, 'AndroidManifest.xml')
  writeFileSync(manifest, xml)
  tool(tools, 'aapt2', ['link', '-o', apk, '--manifest', manifest, '-A', assets,
    '-I', join(buildTools, '../../platforms/android-34/android.jar')])
  const src = join(dir, 'BuildConfig.java')
  writeFileSync(src, [
    'package com.fitapp.nativeapp; public final class BuildConfig {',
    'public static final boolean DEBUG=false,NATIVE_UPDATES_ENABLED=true;',
    'public static final int VERSION_CODE=' + code + ',UPDATE_TRUST_EPOCH=' + trustEpoch + ';',
    'public static final String APPLICATION_ID="' + app + '",BUILD_TYPE="updateTest",VERSION_NAME="0.1.' + code + '",',
    // Keep the original two-version fixture without either repair constant.
    repair ? 'UPDATE_REPAIR_ROLE="' + repair.role + '",UPDATE_REPAIR_SHA256="' + (repair.planSha256 ?? '') + '",' : '',
    repair?.httpsSha256 !== undefined ? 'UPDATE_HTTPS_SHA256="' + repair.httpsSha256 +
      '",UPDATE_HTTPS_ROUND="' + (repair.httpsSha256 ? repair.roundId : '') + '",' : '',
    'API="' + apiOrigin + '/api",UPDATE_SIGNER_SHA256="' + signerSha256 + '",',
    'UPDATE_KEYS="' + manifestKeys.join(',') + '";}',
  ].join('\n'))
  const jdk = (name, args) => {
    const result = spawnSync(join(javaHome, 'bin', name), args, { cwd: dir, windowsHide: true })
    assert.equal(result.status, 0, name)
  }
  jdk('javac', ['-proc:none', '--release', '17', src])
  tool(tools, 'java', ['-cp', join(buildTools, 'lib/d8.jar'), 'com.android.tools.r8.D8',
    '--min-api', '26', '--output', dir, join(dir, 'BuildConfig.class')])
  jdk('jar', ['--update', '--file', apk, '--no-manifest', '-C', dir, 'classes.dex'])
  return apk
}
