import test from 'node:test'
import assert from 'node:assert/strict'
import { verify } from './verify.mjs'
import { pkg } from './samples.mjs'
import { sessionComplete } from './session.mjs'

const options = { serial: 'emulator-5554', avd: 'fit_update_drill_api28' }
const fixture = code => ({ path: code + '.apk', hash: String(code).repeat(64) })
const files = { first: fixture(2), wrong: fixture('3-other'), next: fixture(3) }

function simulate({ api = 28, avd = options.avd, existing = false, qemu = true, usb = false,
  reconnect = false, wrong = 'UPDATE_INCOMPATIBLE', changeUid = false, smoke = false, tests = 3,
  sessions, installedCode = 3, badHash = false } = {}) {
  const writes = [], calls = []
  let code = sessions ? installedCode : 0, transport = 1, polls = 0
  const component = pkg + '/com.fitapp.nativeapp.MainActivity'
  function run(args) {
    const ok = stdout => ({ status: 0, stdout, stderr: '' })
    const command = args.slice(2).join(' ')
    if (command === 'devices -l') return ok('List of devices attached\n' + options.serial +
      ' device ' + (usb ? 'usb:1-1 ' : '') + 'transport_id:' + transport)
    if (command === 'emu avd name') return ok(avd + '\r\nOK\r\n')
    assert.deepEqual(args.slice(0, 2), ['-t', '1'])
    if (sessions) {
      assert.equal(args[2], 'shell')
      assert(!['start', 'instrument'].includes(args[4]))
      calls.push(args[3])
      if (command === 'shell dumpsys package installs') {
        if (reconnect) transport++
        return ok(sessions[Math.min(polls++, sessions.length - 1)])
      }
    }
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
    if (args[3] === 'sha256sum') return ok(fixture(badHash ? 1 : code).hash + '  base.apk')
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
  const samples = smoke ? { ...files, debug: fixture('debug'), test: fixture('test') } : files
  return { writes, calls, verify: extra => verify({ ...options, ...extra }, samples, run, async () => {}, () => {}) }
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

const target = { session: '741', uid: '10043' }
function dump(active = '', historical = '') {
  return 'Active install sessions:\n' + active + '\nHistorical install sessions:\n' + historical
}
function entry(id = target.session, status = 1, name = pkg) {
  return '  Session ' + id + ':\n      userId=0 mOriginalInstallerUid=10043 mInstallerPackageName=' + name +
    ' mInstallerUid=10043\n      appPackageName=' + name + ' mCommitted=true mSealed=true mDestroyed=' +
    (status !== 0) + ' mFinalStatus=' + status + '\n'
}
const pending = dump(entry('741', 0))
const success = dump('', entry())

test('应用内升级只有同一会话完成才能核对实装包，全程不启动或安装', async () => {
  const mock = simulate({ api: 29, sessions: [pending, pending, success] })
  const result = await mock.verify(target)
  assert.deepEqual(result, { ...options, ...target, api: 29, polls: 3, upgraded: files.next.hash })
  assert.deepEqual(mock.writes, [])
  assert.deepEqual(mock.calls.filter(x => ['dumpsys', 'sha256sum'].includes(x)),
    ['dumpsys', 'dumpsys', 'dumpsys', 'sha256sum', 'dumpsys', 'dumpsys'])
  const other = entry('13', 0, pkg + '.other').replaceAll('10043', '10047')
  assert(sessionComplete(dump(other, entry()), target.session, target.uid))
  assert.equal(sessionComplete(pending + '\nLegacy install sessions:\n  {}', target.session, target.uid), false)
  const wrapped = success.replaceAll(pkg, 'com.fitapp.native\n  app.updateTest').replace('mFinalStatus', 'mFinalSt\n  atus')
  assert(sessionComplete(wrapped, target.session, target.uid))
  assert.equal(sessionComplete(dump(entry()), target.session, target.uid), false)
})

test('安装结果缺失、失败、重复或归属不明时停止', () => {
  const other = entry('13', 0, pkg + '.other').replaceAll('10043', '10047')
  for (const bad of [
    dump(other.replace('mInstallerUid=10047', ''), entry()),
    dump(other.replace('mOriginalInstallerUid=10047', 'mOriginalInstallerUid=10047 mOriginalInstallerUid=10043'), entry()),
    '', dump(), dump('', entry('741', -115)), dump('', entry('7410')), dump(entry('12', 0), entry()),
    dump(entry('741', 0), entry()), dump('', entry() + entry()), dump('', entry('741', 1, pkg + '.other')),
    dump(entry('13', 0, pkg + '.other'), entry()), dump(entry('13', 0, 'null').replaceAll('10043', '0'), entry()),
    success.replace('userId=0', 'userId=1'), success.replace('10043', '10044'),
    success.replace('mInstallerUid=10043', 'mInstallerUid=10044'),
    success.replace('mInstallerPackageName=' + pkg, 'mInstallerPackageName=null'),
    success.replace('appPackageName=' + pkg, 'appPackageName=' + pkg + '.other'),
    success.replace('mCommitted=true', 'mCommitted=false'), success.replace('mSealed=true', 'mSealed=false'),
    success.replace('mDestroyed=true', 'mDestroyed=false'), success.replace('mFinalStatus=1', 'mFinalStatus=10'),
    success + ' mFinalStatus=1'
  ]) assert.throws(() => sessionComplete(bad, target.session, target.uid))
})

test('必需字段出现空值和有效值时，核对实装包前拒绝整个会话', async t => {
  const other = entry('13', 0, pkg + '.other').replaceAll('10043', '10047')
  for (const [name, bad, reason] of [
    ['历史结果末尾重复空值', success + ' mFinalStatus=', /未确认本次安装成功/],
    ['目标 UID 首次为空', success.replace('mInstallerUid=10043', 'mInstallerUid= mInstallerUid=10043'), /归属不符/],
    ['其他活动会话 UID 末次为空', dump(other + ' mInstallerUid= ', entry()), /无法核实归属/],
  ]) {
    await t.test(name, async () => {
      const mock = simulate({ api: 29, sessions: [bad] })
      await assert.rejects(mock.verify(target), reason)
      assert(!mock.calls.includes('sha256sum'))
      assert.deepEqual(mock.writes, [])
    })
  }
})

test('同包的其他历史成功不能覆盖本次等待、取消或消失', async () => {
  const previous = entry('740')
  const busy = dump(entry('741', 0), previous)
  const cancelled = dump('', previous + entry('741', -115))
  const missing = dump('', previous)
  assert.equal(sessionComplete(busy, target.session, target.uid), false)
  for (const last of [cancelled, missing]) {
    const mock = simulate({ api: 29, sessions: [busy, last] })
    await assert.rejects(mock.verify(target), /未确认本次安装成功|未找到本次安装会话/)
    assert(!mock.calls.includes('sha256sum'))
  }
  const done = dump('', previous + entry())
  await assert.rejects(simulate({ api: 29, sessions: [done, missing] }).verify(target), /未找到本次安装会话/)
})

test('只读核对拒绝残缺参数、超时、实装信息不符和核对期间连接或会话变化', async () => {
  for (const bad of [{ session: '741' }, { uid: '10043' }, { ...target, session: '0' },
    { ...target, session: '2147483648' }, { ...target, uid: '0' }, { ...target, smoke: 'dir' }]) {
    await assert.rejects(verify({ ...options, ...bad }, files, () => assert.fail('不应访问设备')), /必须提供|只读核对/)
  }
  await assert.rejects(simulate({ api: 29, sessions: [pending] }).verify(target), /超时/)
  for (const bad of [{ api: 28 }, { reconnect: true }, { installedCode: 2 }, { badHash: true },
    { changeUid: true }, { sessions: [success, pending] }, { sessions: [success, dump(entry('774', 0), entry())] }]) {
    const mock = simulate({ api: 29, sessions: [success], ...bad })
    await assert.rejects(mock.verify(target))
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
