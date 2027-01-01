import assert from 'node:assert/strict'
import { spawnSync } from 'node:child_process'
import { mkdtempSync, rmSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { isAbsolute, join, resolve } from 'node:path'
import { parseArgs } from 'node:util'
import { setTimeout as delay } from 'node:timers/promises'
import { checkSample, debug, pkg, samples } from './samples.mjs'
import { sessionComplete } from './session.mjs'

function validate({ serial, avd, session, uid, smoke, 'debug-signer': debugSigner }) {
  const port = /^emulator-(\d{4})$/.exec(serial)?.[1]
  assert(port >= 5554 && port <= 5682 && +port % 2 === 0, '只接受本机 Android 模拟器序列号')
  assert.match(avd, /^fit_update_drill_[A-Za-z0-9_-]{1,64}$/, '必须指定一次性演练 AVD 全名')
  if (session !== undefined || uid !== undefined) {
    assert(typeof session === 'string' && /^[1-9]\d{0,9}$/.test(session) && +session <= 2147483647,
      '必须提供本次安装会话号 --session')
    assert(typeof uid === 'string' && /^1\d{4}$/.test(uid), '必须提供升级前应用 UID --uid')
    assert(smoke === undefined && debugSigner === undefined, '安装会话只读核对不能同时执行设备测试')
  }
}

export async function verify(options, files, run, wait = delay, check = checkSample) {
  validate(options)
  const { serial, avd, session } = options
  const call = (...args) => {
    const result = run(args)
    assert.equal(result.status, 0, 'ADB 调用失败 ' + args.slice(2, 4).join(' '))
    return result.stdout.trim().replace(/\r/g, '')
  }
  // Transport ID changes on reconnect, unlike the emulator port. Never follow a
  // replacement device, including one subsequently started under the same AVD name.
  function transport() {
    const rows = call('-s', serial, 'devices', '-l').split('\n').filter(row => row.split(/\s+/)[0] === serial)
    assert.equal(rows.length, 1, '演练模拟器未连接或目标不唯一')
    assert.equal(rows[0].split(/\s+/)[1], 'device')
    assert(!/\busb:/.test(rows[0]), '拒绝 USB 设备')
    return /\btransport_id:([1-9]\d*)\b/.exec(rows[0])?.[1] ?? assert.fail('无法固定 ADB 连接')
  }
  const id = transport()
  const shell = (...args) => call('-t', id, 'shell', ...args)
  const prop = key => shell('getprop', key)
  function identity() {
    const name = call('-s', serial, 'emu', 'avd', 'name').split('\n')
    assert(name[0] === avd && (name.length === 1 || name.length === 2 && name[1] === 'OK'), 'AVD 不符')
    assert.equal(transport(), id, '模拟器已重新连接')
    assert(prop('ro.kernel.qemu') === '1' || prop('ro.boot.qemu') === '1', '缺少模拟器标志')
    assert.equal(prop('sys.boot_completed'), '1')
    assert.equal(shell('am', 'get-current-user'), '0')
    const users = shell('pm', 'list', 'users')
    assert.deepEqual([...users.matchAll(/UserInfo\{(\d+):/g)].map(m => m[1]), ['0'], '只接受空白单用户 AVD')
    const api = Number(prop('ro.build.version.sdk'))
    assert(Number.isInteger(api) && api >= 26)
    return api
  }
  const api = identity()
  if (session !== undefined) {
    assert.equal(api, 29, '安装会话只读核对仅支持 API 29 演练镜像')
    assert(!files.debug && !files.test, '安装会话只读核对不能同时执行设备测试')
    const complete = () => sessionComplete(shell('dumpsys', 'package', 'installs'), session, options.uid)
    const deadline = performance.now() + 60000
    let polls = 0
    while (true) {
      const done = complete()
      polls++
      assert(performance.now() < deadline && (done || polls < 120), '等待系统安装结果超时')
      if (done) break
      await wait(500)
    }
    check(files.next)
    const uid = installed(files.next, 3)
    assert.equal(uid, options.uid, '应用内升级后 UID 改变')
    assert.equal(identity(), api)
    assert(complete(), '核对实装包期间安装状态发生变化')
    return { serial, avd, api, session, uid, upgraded: files.next.hash, polls }
  }
  const packages = () => {
    const list = shell('pm', 'list', 'packages', '-u', '--user', '0').split('\n')
    assert(list.includes('package:android') && list.every(p => p.startsWith('package:')), '无法核对已装包')
    return list
  }
  const names = files.debug ? [pkg, debug, debug + '.test'] : [pkg]
  const existing = packages()
  assert(names.every(name => !existing.includes('package:' + name)), '已有安装或保留数据，换用空白演练 AVD')

  function installed(sample, code) {
    const path = shell('pm', 'path', pkg)
    assert.match(path, /^package:\/data\/app\/(?:~~[\w+=-]+\/)?com\.fitapp\.nativeapp\.updateTest-[\w+=-]+\/base\.apk$/)
    assert.equal(shell('sha256sum', path.slice(8)).split(/\s+/)[0], sample.hash, '实装 APK 摘要不符')
    const dump = shell('dumpsys', 'package', pkg)
    assert.equal(/\bversionCode=(\d+)\b/.exec(dump)?.[1], String(code))
    assert.equal(/\bversionName=(\S+)/.exec(dump)?.[1], '0.1.' + code)
    const uid = /\b(?:userId|appId)=(\d+)\b/.exec(dump)?.[1]
    assert(Number(uid) >= 10000 && Number(uid) < 20000, '无法核对应用 UID')
    return uid
  }
  function install(sample, { replace = false, reject = false, development = null } = {}) {
    check(sample)
    assert.equal(identity(), api)
    if (!replace) assert(!packages().includes('package:' + (development || pkg)), '已有安装，停止')
    const args = ['-t', id, 'install', ...(replace ? ['-r'] : []), ...(development ? ['-t'] : []),
      '--user', '0', sample.path]
    const { status, stdout, stderr } = run(args)
    if (reject) {
      assert.equal(status, 1, '异签安装没有按预期被拒绝')
      assert.match(stdout + '\n' + stderr, /Failure \[INSTALL_FAILED_UPDATE_INCOMPATIBLE(?:[:\]])/,
        '异签拒绝原因与预期不符')
    } else {
      assert.equal(status, 0, '安装失败')
      assert(/^Success\s*$/m.test(stdout), '未确认安装成功')
    }
  }
  async function coldStart() {
    const component = pkg + '/com.fitapp.nativeapp.MainActivity'
    assert.equal(identity(), api)
    const result = shell('am', 'start', '-W', '-S', '--user', '0', '-n', component)
    assert(/^Status: ok$/m.test(result) && result.includes('Activity: ' + component), '冷启动失败')
    await wait(4000)
    assert.match(shell('pidof', pkg), /^\d+$/)
    assert(shell('dumpsys', 'activity', 'activities').split('\n').some(line =>
      /(?:mResumedActivity|topResumedActivity|ResumedActivity)/.test(line) && line.includes(component)),
    '应用未停留在前台')
  }

  install(files.first)
  const uid = installed(files.first, 2)
  await coldStart()
  assert.equal(installed(files.first, 2), uid)
  install(files.wrong, { replace: true, reject: true })
  assert.equal(installed(files.first, 2), uid, '异签拒绝后 UID 改变')
  install(files.next, { replace: true })
  assert.equal(installed(files.next, 3), uid, '同签安装后 UID 改变')
  await coldStart()
  assert.equal(installed(files.next, 3), uid)
  if (files.debug) {
    install(files.debug, { development: debug })
    install(files.test, { development: debug + '.test' })
    assert.equal(identity(), api)
    const classes = ['com.fitapp.nativeapp.update.InstallJournalDeviceTest',
      'com.fitapp.nativeapp.update.ArchiveSignatureTest']
    const report = shell('am', 'instrument', '-w', '-e', 'class', classes.join(','),
      debug + '.test/androidx.test.runner.AndroidJUnitRunner')
    assert.match(report, /^OK \(3 tests\)$/m, 'Debug 安装记录、权限隔离或 APK 归档签名测试失败')
  }
  return { serial, avd, api, uid, first: files.first.hash, rejected: 'INSTALL_FAILED_UPDATE_INCOMPATIBLE',
    upgraded: files.next.hash, coldStarts: 2, debugTests: files.debug ? 3 : 0 }
}

if (process.argv[1] && resolve(process.argv[1]) === import.meta.filename) {
  const { values } = parseArgs({ options: Object.fromEntries(
    ['serial', 'avd', 'dir', 'signer', 'smoke', 'debug-signer', 'session', 'uid'].map(k => [k, { type: 'string' }])) })
  validate(values)
  const sdk = process.env.ANDROID_HOME
  const javaHome = process.env.JAVA_HOME
  assert(isAbsolute(sdk) && isAbsolute(javaHome), '请指定 SDK 和 JDK 根目录')
  const adb = join(sdk, 'platform-tools', process.platform === 'win32' ? 'adb.exe' : 'adb')
  const temp = mkdtempSync(join(tmpdir(), 'fit-device-verify-'))
  try {
    const files = samples({ ...values, debugSigner: values['debug-signer'] }, temp,
      { javaHome, buildTools: join(sdk, 'build-tools', '34.0.0') })
    const env = { ...process.env }
    for (const key of Object.keys(env)) if (/^(?:ADB_SERVER_SOCKET|ANDROID_ADB_SERVER_.+|ANDROID_SERIAL)$/i.test(key)) delete env[key]
    const result = await verify(values, files, args => spawnSync(adb, args,
      { env, windowsHide: true, encoding: 'utf8', timeout: values.session ? 5000 : 120000, maxBuffer: 4 * 1024 * 1024 }))
    console.log(JSON.stringify({ ...result, signer: values.signer }))
  } finally {
    rmSync(temp, { recursive: true, force: true })
  }
}
