/** 一次性、仅回环的 MySQL 8.4 夹具。禁止指定现有实例或数据目录。 */
import { spawn, spawnSync } from 'node:child_process'
import { randomBytes } from 'node:crypto'
import { once } from 'node:events'
import { mkdtempSync, mkdirSync, realpathSync, rmSync, writeFileSync } from 'node:fs'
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
  const options = ['--no-defaults', '--datadir=' + data, '--skip-log-bin', '--innodb-buffer-pool-size=32M',
    '--secure-file-priv=NULL', '--mysqlx=OFF', '--performance-schema=OFF', '--max-connections=25', '--bind-address=127.0.0.1',
    '--port=' + port, '--socket=' + join(root, 'mysql.sock'), '--log-error=' + join(root, 'mysqld.log')]
  const client = ['--no-defaults', '--no-login-paths', '--protocol=TCP', '--host=127.0.0.1',
    '--port=' + port, '--user=root', '--connect-timeout=2']
  const sql = input => spawnSync('mysql', [...client, '-BNr'], {
    ...safe, input, env: { ...process.env, MYSQL_PWD: password }
  })
  let server
  try {
    if (spawnSync('mysqld', [...options, '--initialize-insecure'], { ...safe, cwd: root }).status !== 0)
      throw Error('临时实例初始化失败')
    writeFileSync(init, "ALTER USER 'root'@'localhost' IDENTIFIED BY '" + password + "';\n", { mode: 0o600 })
    server = spawn('mysqld', [...options, '--init-file=' + init], { windowsHide: true, stdio: 'ignore', cwd: root })
    for (let i = 0; ; ++i) {
      if (server.exitCode !== null || i > 100) throw Error('临时实例启动失败')
      const identity = sql('SELECT @@datadir, @@port, @@bind_address, @@version')
      if (identity.status === 0) {
        const [path, actualPort, bind, actualVersion] = identity.stdout.trim().split('\t')
        if (realpathSync(path) !== realpathSync(data) || actualPort !== port ||
            bind !== '127.0.0.1' || !actualVersion.startsWith('8.4.')) throw Error('拒绝非本次创建的 MySQL')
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
