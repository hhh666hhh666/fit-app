/** 仅供隔离演练。读取各自账号的 SHOW GRANTS，拒绝多授、缺授、继承角色和来源变化。 */
import { spawnSync } from 'node:child_process'
import { readFileSync, realpathSync } from 'node:fs'
import { isAbsolute, join } from 'node:path'
import { checkFile, readFile } from '../sign/io.mjs'
import { requireThat } from '../sign/json.mjs'

export const manifest = name => readFileSync(join(import.meta.dirname, name + '.sql'), 'utf8').trim()
const migration = 'GRANT SELECT, INSERT, UPDATE, DELETE, CREATE, DROP, REFERENCES, INDEX, ALTER, CREATE TEMPORARY TABLES ON `fit\\_app`.* TO `fit_migration`@`%`'
const roles = ['service', 'admission', 'migration', 'audience', 'recovery']

function accountGrants(role, after, audit) {
  const account = '`fit_' + role + '`@`%`'
  const files = ['runtime', ...(audit ? ['audit'] : []), ...(after ? ['after', 'extra'] : [])]
  const grants = files.flatMap(name => manifest(name).split(/;\s*/))
    .map(g => g.replace(/^--.*$/gm, '').trim()).filter(g => g.endsWith(' TO ' + account))
  if (role === 'migration') grants.push(migration)
  return ['GRANT USAGE ON *.* TO ' + account, ...grants].sort()
}

function client(env, user, password, input) {
  const port = env.FIT_MYSQL_PORT
  requireThat(env.FIT_TEST_DISPOSABLE_NATIVE_DB === 'true' && /^\d{4,5}$/.test(port) &&
    Number(port) >= 1024 && Number(port) <= 65535 && isAbsolute(env.FIT_TEST_DATADIR), '需要独立测试实例')
  const { status, stdout, stderr } = spawnSync('mysql', ['--no-defaults', '--no-login-paths',
    '--protocol=TCP', '--host=127.0.0.1', '--port=' + port, '--connect-timeout=3',
    '--user=' + user, '--default-character-set=utf8mb4', '-BNr'], {
    windowsHide: true, encoding: 'utf8', timeout: 30_000, input,
    env: { PATH: process.env.PATH, SystemRoot: process.env.SystemRoot, MYSQL_PWD: password },
  })
  requireThat(status === 0, '数据库操作失败 ' + (/ERROR (\d+)/.exec(stderr)?.[1] ?? ''))
  return stdout.replaceAll('\r\n', '\n').trimEnd()
}

function identify(env, user, password) {
  const sql = input => client(env, user, password, input)
  const [data, port, address, version, account, peer, active] = sql(
    'SELECT @@datadir, @@port, @@bind_address, @@version, CURRENT_USER(), USER(), CURRENT_ROLE()'
  ).split('\t')
  requireThat(realpathSync(data) === realpathSync(env.FIT_TEST_DATADIR) &&
    port === env.FIT_MYSQL_PORT && address === '127.0.0.1' && version.startsWith('8.4.') &&
    (peer === user + '@localhost' || peer === user + '@127.0.0.1') && active === 'NONE' &&
    account === user + (user === 'root' ? '@localhost' : '@%'), '拒绝错误实例或账号')
  return sql
}

export function connect(role, { after = true, audit = false } = {}, env = process.env) {
  requireThat(roles.includes(role), '角色无效')
  const path = env['FIT_' + role.toUpperCase() + '_PASSWORD_FILE']
  requireThat(isAbsolute(path), '凭据路径无效')
  const info = checkFile(path, 4096)
  requireThat(process.platform === 'win32' || !(info.mode & 0o077), '凭据文件权限过宽')
  const password = readFile(path, 4096).toString().replace(/\r?\n$/, '')
  requireThat(password.length > 0 && !/[\r\n\0]/.test(password), '凭据无效')
  const sql = identify(env, 'fit_' + role, password)
  const actual = sql('SHOW GRANTS').split('\n').sort()
  requireThat(actual.join('\n') === accountGrants(role, after, audit).join('\n'), '授权清单不符')
  return input => sql('USE fit_app;\n' + input)
}

// 管理员仅用于一次性实例的建号、授权、全局检查和测试注入。不能替代各角色的读写验证。
export function fixtureAdmin(env) {
  requireThat(/^[0-9a-f]{64}$/.test(env.FIT_TEST_ROOT_PASSWORD), '缺少夹具凭据')
  const sql = identify(env, 'root', env.FIT_TEST_ROOT_PASSWORD)
  return input => sql('USE fit_app;\n' + input)
}

export function checkRoles(env, options) {
  const admin = fixtureAdmin(env)
  const users = roles.map(role => "'fit_" + role + "'").join(',')
  const ok = admin(`
    SELECT @@global.partial_revokes=0 AND @@global.mandatory_roles=''
      AND (SELECT COUNT(*) FROM mysql.user WHERE user IN (${users}))=5
      AND (SELECT COUNT(*) FROM mysql.user WHERE user IN (${users}) AND host='%')=5
      AND NOT EXISTS (SELECT 1 FROM mysql.role_edges WHERE to_user IN (${users}))
      AND NOT EXISTS (SELECT 1 FROM information_schema.processlist WHERE user IN (${users}));
  `)
  requireThat(ok === '1', '拒绝额外来源、角色或旧连接')
  for (const role of roles) connect(role, options, env)
}
