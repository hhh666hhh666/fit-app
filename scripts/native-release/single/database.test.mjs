import assert from 'node:assert/strict'
import childProcess from 'node:child_process'
import { EventEmitter } from 'node:events'
import {
  chmodSync, existsSync, mkdirSync, readdirSync, readFileSync, rmdirSync, symlinkSync, unlinkSync, writeFileSync,
} from 'node:fs'
import { syncBuiltinESMExports } from 'node:module'
import net from 'node:net'
import { dirname, join, resolve } from 'node:path'
import test from 'node:test'
import { disposable, disposableSingle } from '../db/disposable.mjs'
import { withWorkspace } from './workspace.mjs'

// 只替换本测试进程中的端口分配和外部命令。临时目录的创建、归属检查和清理均走真实夹具。
function simulate(t, startup) {
  const server = Object.assign(new EventEmitter(), { exitCode: null, signalCode: null, killed: false })
  let directory, shutdown = 0, commands = 0
  t.mock.method(net, 'createServer', () => Object.assign(new EventEmitter(), {
    listen() { queueMicrotask(() => this.emit('listening')) },
    address: () => ({ port: 17442 }),
    close(done) { done() },
  }))
  t.mock.method(childProcess, 'spawn', command => {
    assert.equal(command, 'mysqld')
    queueMicrotask(() => {
      if (startup === 'error') return server.emit('error', Error('private detail'))
      server.emit('spawn')
      if (startup === 'signal') {
        server.signalCode = 'SIGTERM'
        server.emit('exit', null, 'SIGTERM')
      }
    })
    return server
  })
  t.mock.method(childProcess, 'spawnSync', (command, args, { input, cwd }) => {
    commands++
    if (command === 'mysqld') {
      if (args.includes('--version')) return { status: 0, stdout: 'Ver 8.4.0' }
      assert.ok(args.includes('--initialize-insecure'))
      directory = join(cwd, 'data')
      assert.ok(args.includes('--datadir=' + directory))
      mkdirSync(directory)
      return { status: 0 }
    }
    assert.equal(command, 'mysql')
    assert.ok(args.includes('--host=127.0.0.1') && args.includes('--port=17442'))
    assert.equal(server.signalCode, null, '进程已退出，禁止再查原端口')
    if (input.startsWith('SELECT @@datadir,')) return { status: 0, stdout: directory + '\t17442\t127.0.0.1\t8.4.0' }
    if (input === 'SELECT @@datadir') return { status: 0, stdout: directory }
    if (input.includes('information_schema.plugins')) return { status: 0, stdout: '0' }
    if (input === 'SHUTDOWN') {
      shutdown++
      queueMicrotask(() => {
        server.exitCode = 0
        server.emit('exit', 0)
      })
    } else assert.ok(input.startsWith('CREATE DATABASE fit_app '))
    return { status: 0 }
  })
  syncBuiltinESMExports()
  t.after(() => { t.mock.restoreAll(); syncBuiltinESMExports() })
  return { server, shutdown: () => shutdown, commands: () => commands }
}

test('非本轮空目录、仓库和目录链接在启动数据库前被拒绝', t => withWorkspace(async ({ data, pkg }) => {
  const db = simulate(t)
  const round = dirname(data)
  for (const path of [round, pkg, join(pkg, 'fit-s10-ABCDEF/data')]) {
    await assert.rejects(disposableSingle(path, assert.fail), /临时目录不符/)
  }
  const marker = join(data, 'marker')
  writeFileSync(marker, 'existing')
  await assert.rejects(disposableSingle(data, assert.fail), /临时目录不符/)
  assert.equal(readFileSync(marker, 'utf8'), 'existing')
  unlinkSync(marker)
  const repository = join(round, '.git')
  mkdirSync(repository)
  await assert.rejects(disposableSingle(data, assert.fail), /仓库外/)
  rmdirSync(repository)
  if (process.platform !== 'win32') {
    chmodSync(data, 0o755)
    await assert.rejects(disposableSingle(data, assert.fail), /权限异常/)
    chmodSync(data, 0o700)
  }
  rmdirSync(data)
  symlinkSync(pkg, data, process.platform === 'win32' ? 'junction' : 'dir')
  await assert.rejects(disposableSingle(data, assert.fail), /临时目录不符/)
  assert.equal(db.commands(), 0)
}))

for (const startup of ['error', 'signal']) {
  test('MySQL 启动中发生 ' + startup + ' 时回收临时目录且不探测端口', t => withWorkspace(async ({ data }) => {
    const db = simulate(t, startup)
    await assert.rejects(disposableSingle(data, assert.fail), error => {
      assert.match(error.message, /临时实例启动失败/)
      assert.doesNotMatch(error.message, /private detail/)
      return true
    })
    assert.equal(db.commands(), 2) // 只查询过版本、执行过初始化。
    assert.deepEqual(readdirSync(data), [])
  }))
}

test('单机回调失败时关闭自己的实例并保留同轮其他材料', t => withWorkspace(async ({ data, pkg }) => {
  const db = simulate(t)
  const marker = join(pkg, 'marker')
  writeFileSync(marker, 'keep')
  let alive
  await assert.rejects(disposableSingle(data, (env, running) => {
    assert.equal(dirname(dirname(env.FIT_TEST_DATADIR)), data)
    assert.ok(running())
    alive = running
    throw Error('主动中止')
  }), /主动中止/)
  assert.equal(alive(), false)
  assert.equal(db.shutdown(), 1)
  assert.deepEqual(readdirSync(data), [])
  assert.equal(readFileSync(marker, 'utf8'), 'keep')
}))

test('MySQL 被信号终止时存活检查失效，清理不能等待第二次退出', t => withWorkspace(async ({ data }) => {
  const db = simulate(t)
  await disposableSingle(data, (_, alive) => {
    assert.ok(alive())
    db.server.signalCode = 'SIGTERM'
    db.server.emit('exit', null, 'SIGTERM')
    assert.equal(alive(), false)
  })
  assert.equal(db.shutdown(), 0)
  assert.deepEqual(readdirSync(data), [])
}))

test('原夹具忽略额外目录参数，仍固定使用 db/target 并只传一个环境对象', t => withWorkspace(async ({ data }) => {
  const db = simulate(t)
  let root
  await disposable((...args) => {
    assert.equal(args.length, 1)
    root = dirname(args[0].FIT_TEST_DATADIR)
    assert.equal(dirname(root), resolve(import.meta.dirname, '../db/target'))
    assert.deepEqual(readdirSync(data), [])
  }, data)
  assert.equal(db.shutdown(), 1)
  assert.equal(existsSync(root), false)
}))
