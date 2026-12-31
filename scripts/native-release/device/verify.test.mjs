import test from 'node:test'
import assert from 'node:assert/strict'
import { verify } from './verify.mjs'
import { pkg } from './samples.mjs'

const options = { serial: 'emulator-5554', avd: 'fit_update_drill_api28' }
const fixture = code => ({ path: code + '.apk', hash: String(code).repeat(64) })
const files = { first: fixture(2), wrong: fixture('3-other'), next: fixture(3) }

function simulate({ api = 28, avd = options.avd, existing = false, qemu = true, usb = false,
  reconnect = false, wrong = 'UPDATE_INCOMPATIBLE', changeUid = false, smoke = false, tests = 3 } = {}) {
  const writes = []
  let code = 0, transport = 1
  const component = pkg + '/com.fitapp.nativeapp.MainActivity'
  function run(args) {
    const ok = stdout => ({ status: 0, stdout, stderr: '' })
    const command = args.slice(2).join(' ')
    if (command === 'devices -l') return ok('List of devices attached\n' + options.serial +
      ' device ' + (usb ? 'usb:1-1 ' : '') + 'transport_id:' + transport)
    if (command === 'emu avd name') return ok(avd + '\r\nOK\r\n')
    assert.deepEqual(args.slice(0, 2), ['-t', '1'])
    if (args[2] === 'install') {
      writes.push(args.slice(3))
      if (args.at(-1) === '3-other.apk') {
        if (reconnect) transport++
        return { status: 1, stdout: '', stderr: 'adb: failed to install: Failure [INSTALL_FAILED_' + wrong + ': bad]' }
      }
      if (/^\d\.apk$/.test(args.at(-1))) code = Number(args.at(-1)[0])
      return ok('Performing Streamed Install\nSuccess\n')
    }
    assert.equal(args[2], 'shell')
    if (args[3] === 'sha256sum') return ok(fixture(code).hash + '  base.apk')
    if (args[4] === 'instrument') {
      assert.deepEqual(args[8].split(','), [
        'com.fitapp.nativeapp.update.InstallJournalDeviceTest',
        'com.fitapp.nativeapp.update.ArchiveSignatureTest',
      ])
      return ok(`OK (${tests} tests)`)
    }
    if (args[4] === 'start') return ok('Status: ok\nActivity: ' + component)
    const response = {
      'getprop ro.kernel.qemu': qemu ? '1' : '',
      'getprop ro.boot.qemu': '',
      'getprop sys.boot_completed': '1',
      'getprop ro.build.version.sdk': String(api),
      'am get-current-user': '0',
      'pm list users': 'Users:\n UserInfo{0:Owner:13} running',
      'pm list packages -u --user 0': 'package:android' + (existing || code ? '\npackage:' + pkg : ''),
      ['pm path ' + pkg]: 'package:/data/app/~~x==/' + pkg + '-5J__==/base.apk',
      ['dumpsys package ' + pkg]: 'appId=' + (changeUid && code === 3 ? '10044' : '10043') +
        ' versionCode=' + code + ' versionName=0.1.' + code,
      ['pidof ' + pkg]: '12345',
      'dumpsys activity activities': 'mResumedActivity: ActivityRecord{123 u0 ' + component + ' t1}',
    }[args.slice(3).join(' ')]
    assert.notEqual(response, undefined, '未授权命令 ' + command)
    return ok(response)
  }
  return { writes, verify: () => verify(options, smoke ? { ...files, debug: fixture('debug'), test: fixture('test') } : files,
    run, async () => {}, () => {}) }
}

test('显式要求模拟器序列号与演练 AVD，拒绝真机和保留数据', async () => {
  for (const bad of [{ serial: 'physical' }, { serial: 'emulator-5555' }, { avd: 'personal' }]) {
    let called = false
    await assert.rejects(verify({ ...options, ...bad }, files, () => { called = true }))
    assert.equal(called, false)
  }
  for (const bad of [{ avd: options.avd + '_other' }, { qemu: false }, { usb: true }, { existing: true }, { api: 25 }]) {
    const mock = simulate(bad)
    await assert.rejects(mock.verify())
    assert.deepEqual(mock.writes, [])
  }
})

test('异签未按预期失败、连接变化或 UID 改变均停止', async () => {
  for (const bad of [{ wrong: 'INSUFFICIENT_STORAGE' }, { reconnect: true }, { changeUid: true }]) {
    const mock = simulate(bad)
    await assert.rejects(mock.verify())
    assert.equal(mock.writes.length, bad.changeUid ? 3 : 2)
  }
})

test('只返回原有的两项 Debug 检查时不能判为通过', async () => {
  await assert.rejects(simulate({ smoke: true, tests: 2 }).verify(), /APK 归档签名测试失败/)
})

test('两次冷启动，异签被拒后才允许同签更新，无授权和清理命令', async () => {
  for (const api of [26, 28, 29, 31, 34]) {
    const smoke = api === 28 || api === 29
    const mock = simulate({ api, smoke })
    const result = await mock.verify()
    assert.equal(result.api, api)
    assert.equal(result.coldStarts, 2)
    assert.equal(result.debugTests, smoke ? 3 : 0)
    assert.deepEqual(mock.writes.slice(0, 3), [
      ['--user', '0', '2.apk'], ['-r', '--user', '0', '3-other.apk'], ['-r', '--user', '0', '3.apk'],
    ])
  }
})
