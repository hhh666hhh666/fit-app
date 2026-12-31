/** 日志巡检、独立迁移、逐表授权、注销、恢复和重新邀请均在同一次性实例完成。 */
import assert from 'node:assert/strict'
import { spawnSync } from 'node:child_process'
import { existsSync, mkdirSync, readFileSync, readdirSync, writeFileSync } from 'node:fs'
import { basename, dirname, join, resolve } from 'node:path'
import { gunzipSync } from 'node:zlib'
import { digest, id } from '../control/storage.mjs'
import { sha256, stringify } from '../sign/json.mjs'
import { disposable } from './disposable.mjs'
import { checkRoles, connect, fixtureAdmin } from './roles.mjs'
import { prepare } from './setup.mjs'
import { admit, markReady, verifyAudience } from './admission.mjs'

const here = import.meta.dirname
const jar = resolve(process.argv[2] ?? '')
assert.ok(jar.endsWith('.jar') && existsSync(jar), '需要本次构建的后端 JAR')
const bash = process.platform === 'win32'
  ? resolve(dirname(spawnSync('where.exe', ['git.exe'], { encoding: 'utf8' }).stdout.split(/\r?\n/)[0]), '../bin/bash.exe')
  : 'bash'
const put = (path, value) => writeFileSync(path, value, { mode: 0o600 })
const get = path => readFileSync(path, 'utf8').trim()

function backup(env, root, phase) {
  const result = spawnSync(bash, ['backup-test.sh', basename(dirname(root)), phase], {
    cwd: here, windowsHide: true, timeout: 900_000, stdio: 'inherit',
    env: { PATH: env.PATH, SystemRoot: env.SystemRoot, TEMP: root, TMP: root, TMPDIR: root,
      FIT_TEST_DISPOSABLE_NATIVE_DB: 'true', FIT_MYSQL_PORT: env.FIT_MYSQL_PORT,
      FIT_EXPECTED_DATA: env.FIT_TEST_DATADIR.replaceAll('\\', '/') },
  })
  assert.equal(result.status, 0, phase + ' 备份验收失败')
  const path = join(root, 'backups/db', get(join(root, phase)))
  const bytes = readFileSync(path)
  assert.ok(get(path + '.verified') === sha256(bytes))
  const raw = gunzipSync(bytes)
  assert.equal(raw.includes('-- fit-app-schema-v2 native_update_grant'), phase !== 'pre')
  return raw
}

function restrictions(env, admin, api) {
  const admission = connect('admission', {}, env)
  const deny = (sql, commands) => {
    for (const command of commands) assert.throws(() => sql(command), /数据库操作失败 11(42|43)|数据库操作失败 1044/)
  }
  const table = 'native_update_grant'
  deny(api, [
    'INSERT INTO ' + table + ' VALUES (701,RANDOM_BYTES(16),RANDOM_BYTES(16))',
    'UPDATE ' + table + ' SET grant_id=RANDOM_BYTES(16)', 'DELETE FROM ' + table,
    'ALTER TABLE ' + table + ' ADD COLUMN invalid INT', 'DROP TABLE ' + table,
    'CREATE TEMPORARY TABLE ' + table + ' (id INT)', 'SELECT * FROM flyway_schema_history',
    'SELECT * FROM flyway_native_update_history', 'SELECT * FROM mysql.user',
  ])
  deny(admission, ['SELECT username FROM user', 'DELETE FROM user', 'UPDATE ' + table + ' SET grant_id=RANDOM_BYTES(16)'])
  deny(connect('audience', {}, env), ['SELECT user_id FROM ' + table, 'DELETE FROM ' + table])
  admin("GRANT UPDATE ON fit_app.native_update_grant TO 'fit_service'@'%'")
  assert.throws(() => connect('service', { audit: true }, env), /授权清单/)
  admin("REVOKE UPDATE ON fit_app.native_update_grant FROM 'fit_service'@'%'")
  admin("CREATE ROLE extra; GRANT extra TO 'fit_service'@'%'")
  assert.throws(() => checkRoles(env, { audit: true }), /来源/)
  admin("REVOKE extra FROM 'fit_service'@'%'; CREATE USER 'fit_service'@'localhost' ACCOUNT LOCK")
  assert.throws(() => checkRoles(env, { audit: true }), /来源/)
  admin("DROP USER 'fit_service'@'localhost'")
  checkRoles(env, { audit: true })
}

await disposable(async env => {
  const root = join(dirname(env.FIT_TEST_DATADIR), 'fixture')
  mkdirSync(root, { mode: 0o700 })
  put(join(root, '.env'), 'MYSQL_ROOT_PASSWORD=' + env.FIT_TEST_ROOT_PASSWORD + '\n')
  const admin = fixtureAdmin(env)
  prepare(env, root, jar, {
    beforeNative() {
      const before = connect('service', { after: false, audit: true }, env)
      before("INSERT INTO user(id,username,password_hash,token_version) VALUES(701,'testA','-',3),(702,'testB','-',3)")
      const pre = backup(env, root, 'pre')
      assert.ok(!pre.includes('native_update_grant'))
      console.log('业务、日志、巡检阻断、建表前授权与备份通过')
    },
    afterNative() { restrictions(env, admin, connect('service', { audit: true }, env)) },
  })
  const api = connect('service', { audit: true }, env)
  backup(env, root, 'ready')
  console.log('专用迁移、逐表授权、越权拒绝和空表恢复通过')

  const dir = join(root, 'public')
  mkdirSync(dir)
  let epoch = id(), generation = 0
  function state(audience) {
    const data = { schema: 1, generation: ++generation, audience, paused: true, authEpoch: epoch, pending: null }
    put(join(dir, 'state.json'), stringify({ ...data, checksum: digest(data) }))
  }
  const invite = userId => {
    const output = join(root, id())
    admit('invite', dir, { authEpoch: epoch, userId }, output, env)
    return JSON.parse(get(output))[0]
  }
  const verify = grants => verifyAudience(dir, grants, epoch, env)
  state([])
  assert.throws(() => invite('701'))
  markReady(dir, epoch, api)
  const first = invite('701'), second = invite('702')
  assert.throws(() => invite('701'))
  assert.throws(() => invite('999'))
  state([first, second])
  verify([first, second])
  assert.throws(() => verify([first, id()]))
  assert.throws(() => admit('revoke', dir, { authEpoch: epoch, grantId: first }, null, env))

  const dump = backup(env, root, 'full')
  const leftover = admin("SELECT schema_name FROM information_schema.schemata WHERE schema_name REGEXP '^fit_app_verify_'")
  assert.match(leftover, /^fit_app_verify_\d+_\d+$/)
  admin('DROP DATABASE ' + leftover)
  assert.equal(admin("SELECT COUNT(*) FROM information_schema.schemata WHERE schema_name REGEXP '^fit_app_verify_'"), '0')
  const remote = join(root, 'remote')
  const copies = readdirSync(remote).filter(name => name.startsWith('fit_app-'))
  assert.equal(copies.length, 5)
  for (const name of copies) {
    const file = gunzipSync(readFileSync(join(remote, name)))
    for (const marker of [first, second, epoch]) {
      assert.ok(!file.includes(Buffer.from(marker, 'hex')) && !file.includes(marker) && !file.includes(marker.toUpperCase()))
    }
  }
  assert.equal(api('START TRANSACTION; DELETE FROM user WHERE id=701; SELECT COUNT(*) FROM native_update_grant; ROLLBACK'), '1')
  verify([first, second])
  api("DELETE FROM user WHERE id=701; INSERT INTO user(id,username,password_hash) VALUES (703,'testA','-')")
  assert.throws(() => verify([first]))
  verify([second])
  api('UPDATE user SET token_version=4 WHERE id=702')
  console.log('三种备份、异常隔离、模拟异地同步、注销级联、回滚和同名重注册通过')

  const previousEpoch = epoch
  epoch = id()
  state([])
  admin(dump.toString())
  assert.equal(api('SELECT token_version FROM user WHERE id=702'), '3')
  assert.equal(api('SELECT COUNT(*) FROM native_update_grant'), '0')
  admin("INSERT INTO native_update_grant VALUES(702,X'" + second + "',X'" + previousEpoch + "')")
  assert.throws(() => invite('702'))
  assert.throws(() => verify([second]))
  const clean = () => admit('restore-clean', dir, { authEpoch: epoch, previousEpoch }, null, env)
  assert.deepEqual(clean(), { before: 1, after: 0 })
  markReady(dir, epoch, api)
  const fresh = invite('702')
  assert.notEqual(fresh, second)
  assert.throws(clean)
  assert.throws(() => verify([second]))
  verify([fresh])
  admit('revoke', dir, { authEpoch: epoch, grantId: fresh }, null, env)
  assert.throws(() => verify([fresh]))
  console.log('旧映射重放、换代、恢复清理、重邀及撤权通过')
})
