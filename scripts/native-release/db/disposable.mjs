/** 一次性、仅回环的 MySQL 8.4 夹具。禁止指定现有实例或数据目录。 */
import { spawn, spawnSync } from 'node:child_process'
import { randomBytes } from 'node:crypto'
import { once } from 'node:events'
import { mkdtempSync, mkdirSync, readFileSync, realpathSync, rmSync, writeFileSync } from 'node:fs'
import { createServer } from 'node:net'
import { dirname, join, resolve } from 'node:path'
import { setTimeout as delay } from 'node:timers/promises'
import { fileURLToPath } from 'node:url'

const here = dirname(fileURLToPath(import.meta.url))
const base = resolve(here, 'target')
const safe = { windowsHide: true, timeout: 60_000, encoding: 'utf8' }

async function freePort() {
  const probe = createServer()
  probe.listen(0, '127.0.0.1')
  await once(probe, 'listening')
  const { port } = probe.address()
  await new Promise(resolve => probe.close(resolve))
  return String(port)
}

export async function disposable(run) {
  const version = spawnSync('mysqld', ['--no-defaults', '--version'], safe)
  if (version.status !== 0 || !/Ver 8\.4\./.test(version.stdout)) throw Error('需要 MySQL 8.4')
  mkdirSync(base, { recursive: true })
  const root = mkdtempSync(join(base, 'mysql-'))
  const data = join(root, 'data')
  const init = join(root, 'init.sql')
  const port = await freePort()
  const password = randomBytes(32).toString('hex')
  const log = join(root, 'mysqld.log')
  // 初始化只传路径配置。发行版未编入 X Plugin 时允许忽略该选项，启动后仍核实未启用。
  const paths = ['--no-defaults', '--datadir=' + data, '--log-error=' + log, '--secure-file-priv=NULL']
  const options = [...paths, '--skip-log-bin', '--innodb-buffer-pool-size=32M',
    '--loose-mysqlx=OFF', '--performance-schema=OFF', '--max-connections=25', '--bind-address=127.0.0.1',
    '--port=' + port, '--socket=' + join(root, 'mysql.sock'), '--pid-file=' + join(root, 'mysqld.pid')]
  function failure(stage, code, stderr = '') {
    // 只报告错误编号。原始日志可能包含 SQL、路径或临时凭据。
    let details = stderr
    try { details += readFileSync(log, 'utf8') } catch { /* 未能创建日志 */ }
    const errors = details.split('\n').filter(line => /\[ERROR\]/.test(line)).join('\n')
    const codes = errors.match(/MY-\d+|(?:errno|OS errno|error code)[: ]+\d+/gi) ?? []
    return Error(`临时实例${stage}失败，退出码 ${code ?? '未知'}，错误编号 ${[...new Set(codes)].join(', ') || '无'}`)
  }
  const client = ['--no-defaults', '--no-login-paths', '--protocol=TCP', '--host=127.0.0.1',
    '--port=' + port, '--user=root', '--connect-timeout=2']
  const sql = input => spawnSync('mysql', [...client, '-BNr'], {
    ...safe, input, env: { ...process.env, MYSQL_PWD: password }
  })
  let server
  try {
    const setup = spawnSync('mysqld', [...paths, '--initialize-insecure'], { ...safe, cwd: root })
    if (setup.status !== 0) throw failure('初始化', setup.status, setup.stderr)
    writeFileSync(init, "ALTER USER 'root'@'localhost' IDENTIFIED BY '" + password + "';\n", { mode: 0o600 })
    server = spawn('mysqld', [...options, '--init-file=' + init], { windowsHide: true, stdio: 'ignore', cwd: root })
    for (let i = 0; ; ++i) {
      if (server.exitCode !== null || i > 100) throw failure('启动', server.exitCode)
      const identity = sql('SELECT @@datadir, @@port, @@bind_address, @@version')
      if (identity.status === 0) {
        const [path, actualPort, bind, actualVersion] = identity.stdout.trim().split('\t')
        if (realpathSync(path) !== realpathSync(data) || actualPort !== port ||
            bind !== '127.0.0.1' || !actualVersion.startsWith('8.4.')) throw Error('拒绝非本次创建的 MySQL')
        const x = sql("SELECT COUNT(*) FROM information_schema.plugins WHERE plugin_name='mysqlx' AND plugin_status='ACTIVE'")
        if (x.status !== 0 || x.stdout.trim() !== '0') throw Error('未能确认 X 协议已停用')
        break
      }
      await delay(200)
    }
    rmSync(init)
    if (sql('CREATE DATABASE fit_app CHARACTER SET utf8mb4').status !== 0) throw Error('建库失败')
    return await run({ ...process.env, FIT_TEST_DISPOSABLE_NATIVE_DB: 'true', FIT_MYSQL_PORT: port,
      FIT_TEST_ROOT_PASSWORD: password, FIT_TEST_DATADIR: data })
  } finally {
    if (server && server.exitCode === null) {
      const check = sql('SELECT @@datadir')
      if (check.status === 0 && realpathSync(check.stdout.trim()) === realpathSync(data)) sql('SHUTDOWN')
      if (server.exitCode === null && server.signalCode === null) {
        const deadline = setTimeout(() => server.kill(), 15_000)
        try { await once(server, 'exit') } finally { clearTimeout(deadline) }
      }
    }
    if (dirname(realpathSync(root)) !== realpathSync(base)) throw Error('临时目录位置不符')
    rmSync(root, { recursive: true, maxRetries: 5 })
  }
}

if (process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  const [separator, command, ...args] = process.argv.slice(2)
  if (separator !== '--' || !command) throw Error('用法见 db/README.md')
  await disposable(async env => {
    const task = spawn(command, args, { windowsHide: true, stdio: 'inherit', env })
    const [code] = await once(task, 'exit')
    process.exitCode = code ?? 1
  })
}
