import assert from 'node:assert/strict'
import { existsSync, mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import test from 'node:test'
import { checkApkManifest } from './apk.mjs'
import { tool } from './io.mjs'
import { signAligned } from './keys.mjs'
import { httpsApp, ordinaryApp } from './protocol.mjs'
import { synthetic } from './synthetic.mjs'

const javaHome = process.env.NATIVE_TEST_JAVA_HOME
const buildTools = process.env.NATIVE_TEST_BUILD_TOOLS

test('对齐后按受信目标检查实际包名、组件和 R9 展示名，错配先于密钥读取失败',
  { skip: !javaHome && !buildTools }, t => {
    const tools = { javaHome, buildTools }
    const root = mkdtempSync(join(tmpdir(), 'fit-apk-target-'))
    t.after(() => rmSync(root, { recursive: true, force: true }))
    const apk = synthetic(root, tools, {
      applicationId: httpsApp, apiOrigin: 'https://127.0.0.1:18443', signerSha256: '1'.repeat(64),
      trustEpoch: 1, manifestKeys: ['fixture'],
    })
    const manifest = join(root, 'AndroidManifest.xml')
    const original = readFileSync(manifest, 'utf8')
    const unsigned = join(root, 'relinked.apk'), aligned = join(root, 'aligned.apk')
    const destination = join(root, 'signed.apk')
    function link(xml, ...resources) {
      writeFileSync(manifest, xml)
      tool(tools, 'aapt2', ['link', '-o', unsigned, '--manifest', manifest,
        '-I', join(buildTools, '../../platforms/android-34/android.jar'), ...resources])
      tool(tools, 'zipalign', ['-f', '-p', '4', unsigned, aligned])
    }
    function reject(target, reason) {
      // Even the key directory is deliberately absent. An attempted read fails with ENOENT.
      assert.throws(() => signAligned(tools, aligned, destination, join(root, 'missing'), null, null, target), reason)
      assert.ok(!existsSync(destination))
    }

    tool(tools, 'zipalign', ['-p', '4', apk, aligned])
    checkApkManifest(aligned, httpsApp, tools)
    reject(undefined, /单包身份/)
    reject(ordinaryApp, /单包身份/)
    const ordinary = original.replaceAll(httpsApp, ordinaryApp).replace('Fit R9', 'Fit Native')
    link(ordinary)
    checkApkManifest(aligned, ordinaryApp, tools)
    reject(httpsApp, /单包身份/)
    link(ordinary.replace('Fit Native', 'Fit R9'))
    reject(ordinaryApp, /普通演练应用展示名/)
    link(ordinary.replace('android:label="Fit Native 升级演练"', '').replace(/<intent-filter>.*<\/intent-filter>/, ''))
    checkApkManifest(aligned, ordinaryApp, tools)
    for (const other of ['com.fitapp.nativeapp', 'com.fitapp.nativeapp.d48.updateTest', httpsApp + '.updateTest']) {
      link(original.replaceAll(httpsApp, other))
      reject(other, /只允许签署隔离演练包/)
      reject(httpsApp, /单包身份/)
    }
    for (const suffix of ['.pictures', '.androidx-startup']) {
      link(original.replace(httpsApp + suffix, ordinaryApp + suffix))
      reject(httpsApp, /组件暴露/)
    }
    link(original.replaceAll(httpsApp + '.DYNAMIC', ordinaryApp + '.DYNAMIC'))
    reject(httpsApp, /缺少或重复 Android 组件/)
    for (const label of ['', 'android:label="Fit Native 升级演练"']) {
      link(original.replace('android:label="Fit R9 升级演练"', label))
      reject(httpsApp, /R9 应用展示名/)
    }
    link(original.replace(/<intent-filter>.*<\/intent-filter>/, ''))
    reject(httpsApp, /桌面启动入口/)
    for (const tag of ['activity', 'intent-filter']) {
      link(original.replace('<' + tag, '<' + tag + ' android:label="Fit Native 升级演练"'))
      reject(httpsApp, /启动入口禁止覆盖/)
    }

    // Badging alone reports the approved default despite a different night-mode label.
    const res = join(root, 'res'), compiled = join(root, 'res.zip')
    for (const [name, label] of [['values', 'Fit R9 升级演练'], ['values-night', 'Fit Native 升级演练']]) {
      mkdirSync(join(res, name), { recursive: true })
      writeFileSync(join(res, name, 'strings.xml'), '<resources><string name="label">' + label + '</string></resources>')
    }
    tool(tools, 'aapt2', ['compile', '--dir', res, '-o', compiled])
    link(original.replace('Fit R9 升级演练', '@string/label'), compiled)
    assert.match(tool(tools, 'aapt2', ['dump', 'badging', aligned]), /^application: label='Fit R9 升级演练'/m)
    reject(httpsApp, /R9 应用展示名/)
  })
