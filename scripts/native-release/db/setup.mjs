/** 一次性实例的测试专用入口。不会装入生产镜像。 */
import assert from 'node:assert/strict'
import { spawnSync } from 'node:child_process'
import { randomBytes } from 'node:crypto'
import { readFileSync, rmSync, writeFileSync } from 'node:fs'
import { join, resolve } from 'node:path'
import { checkRoles, connect, fixtureAdmin, manifest } from './roles.mjs'

const backend = resolve(import.meta.dirname, '../../../backend')
const put = (path, value) => writeFileSync(path, value, { mode: 0o600 })
const get = path => readFileSync(path, 'utf8').trim()

function setup(env, root, admin) {
  let fixture = get(join(backend, 'src/test/resources/fit-service.sql'))
  for (const role of ['service', 'recovery', 'audience', 'migration', 'admission']) {
    const password = randomBytes(32).toString('hex')
    const path = join(root, role)
    put(path, password)
    env['FIT_' + role.toUpperCase() + '_PASSWORD_FILE'] = path
    const create = "CREATE USER 'fit_" + role + "'@'%' IDENTIFIED BY "
    if (role === 'migration' || role === 'admission') {
      fixture = fixture.replace(create + "'test'", create + "'" + password + "'")
    } else {
      fixture = create + "'" + password + "';\n" + fixture
    }
  }
  assert.ok(!fixture.includes("IDENTIFIED BY 'test'"))
  admin(fixture)
  assert.throws(() => connect('service', { after: false }, env), /授权清单/)
  admin("REVOKE ALL PRIVILEGES, GRANT OPTION FROM 'fit_service'@'%'")
  connect('migration', {}, env)
}

function migrate(env, root, admin, jar, exercise) {
  const run = (command, ok, extra = false) => {
    const result = spawnSync('java', ['-Xmx128m', '-Dloader.main=com.example.fitapp.diagnostics.ControlledMigration',
      '-cp', jar, 'org.springframework.boot.loader.launch.PropertiesLauncher', command], {
      cwd: root, windowsHide: true, encoding: 'utf8', timeout: 120_000,
      env: { PATH: env.PATH, SystemRoot: env.SystemRoot, FIT_LOG_STATUS_DIR: root,
        FIT_MIGRATION_URL: 'jdbc:mysql://127.0.0.1:' + env.FIT_MYSQL_PORT + '/fit_app?serverTimezone=Asia/Shanghai',
        FIT_MIGRATION_PASSWORD_FILE: env.FIT_MIGRATION_PASSWORD_FILE, FITAPP_LOGS_EXTRA_MIGRATE: String(extra) },
    })
    assert.equal(result.status, ok ? 0 : 1, command + ' 独立进程退出码异常')
  }
  const count = name => admin("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema='fit_app' AND table_name='" + name + "'")
  if (exercise) {
    run('native-update', false)
    run('business', false)
    assert.equal(count('user'), '1')
    assert.equal(count('flyway_log_history'), '0')
  }
  const now = Math.floor(Date.now() / 1000)
  const hour = now - now % 3600
  const plan = hour + 300 > now ? hour - 3300 : hour + 300
  put(join(root, 'file'), 'file ' + hour + ' ' + now + ' ' + now + ' OK 0')
  put(join(root, 'db'), 'db ' + plan + ' ' + now + ' 0 DISABLED 0')
  if (exercise) {
    put(join(root, 'index-paused'), '')
    run('business', false)
    rmSync(join(root, 'index-paused'))
  }
  run('business', true)
  assert.equal(count('flyway_log_history'), '1')
  assert.equal(count('native_update_grant'), '0')
  admin(manifest('runtime'))
  if (exercise) checkRoles(env, { after: false })
  put(join(root, 'db-required'), '')
  put(join(root, 'db'), 'db ' + plan + ' ' + now + ' ' + now + ' OK 0')
  if (exercise) run('business', false, true)
  assert.equal(count('log_audit'), '0')
  put(join(root, 'extra-approved'), '')
  run('business', true, true)
  assert.equal(count('native_update_grant'), '0')
  admin(manifest('audit'))
  checkRoles(env, { after: false, audit: true })
  return run
}

export function prepare(env, root, jar, { beforeNative, afterNative } = {}) {
  const admin = fixtureAdmin(env)
  setup(env, root, admin)
  const run = migrate(env, root, admin, jar, Boolean(beforeNative))
  beforeNative?.()
  run('native-update', true)
  if (beforeNative) run('native-update', true)
  admin(manifest('after') + '\n' + manifest('extra'))
  checkRoles(env, { audit: true })
  afterNative?.()
  admin("ALTER USER 'fit_migration'@'%' ACCOUNT LOCK")
  assert.throws(() => connect('migration', {}, env), /数据库操作失败/)
}
