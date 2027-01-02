/** 一次性、仅回环的 MySQL 8.4 夹具。禁止指定现有实例或数据目录。 */
import { spawn, spawnSync } from 'node:child_process'
import { randomBytes } from 'node:crypto'
import { once } from 'node:events'
import {
  existsSync, lstatSync, mkdtempSync, mkdirSync, readdirSync, readFileSync, realpathSync, rmSync, writeFileSync,
} from 'node:fs'
import { createServer } from 'node:net'
import { tmpdir } from 'node:os'
import { basename, dirname, join, resolve } from 'node:path'
import { setTimeout as delay } from 'node:timers/promises'
import { fileURLToPath } from 'node:url'

const here = dirname(fileURLToPath(import.meta.url))
const target = resolve(here, 'target')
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
  return create(target, env => run(env), process.env)
}

// 仅接受单机入口在本轮私有目录下新建的空 data 子目录。原夹具仍固定使用 db/target。
export async function disposableSingle(base, run) {
  const round = dirname(base)
  if (dirname(round) !== realpathSync(tmpdir()) || !/^fit-s10-[a-zA-Z0-9]{6}$/.test(basename(round)) ||
      base !== join(round, 'data') || realpathSync(base) !== base || readdirSync(base).length) {
    throw Error('单机临时目录不符')
  }
  for (let dir = base; dirname(dir) !== dir; dir = dirname(dir)) {
    if (existsSync(join(dir, '.git'))) throw Error('单机数据库必须位于仓库外')
  }
  for (const dir of [round, base]) {
    const info = lstatSync(dir)
    if (!info.isDirectory() || process.platform !== 'win32' && (info.uid !== process.getuid() || info.mode & 0o077)) {
      throw Error('单机临时目录权限异常')
    }
  }
  return create(base, run, { PATH: process.env.PATH, SystemRoot: process.env.SystemRoot })
}

async function create(base, run, env) {
  const version = spawnSync('mysqld', ['--no-defaults', '--version'], safe)
  if (version.status !== 0 || !/Ver 8\.4\./.test(version.stdout)) throw Error('需要 MySQL 8.4')
  if (base === target) mkdirSync(base, { recursive: true })
  const port = await freePort()
  const root = mkdtempSync(join(base, 'mysql-'))
  const original = lstatSync(root, { bigint: true })
  const data = join(root, 'data')
  const init = join(root, 'init.sql')
  const password = randomBytes(32).toString('hex')
  const log = join(root, 'mysqld.log')
  // 初始化只传路径配置。发行版未编入 X Plugin 时允许忽略该选项，启动后仍核实未启用。
  const paths = ['--no-defaults', '--datadir=' + data, '--log-error=' + log, '--secure-file-priv=NULL']
  if (base !== target) paths.push('--tmpdir=' + root)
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
    ...safe, input, env: { ...env, MYSQL_PWD: password }
  })
  let server
  const running = () => server?.exitCode === null && server.signalCode === null
  const alive = () => running() && !server.killed
  try {
    const setup = spawnSync('mysqld', [...paths, '--initialize-insecure'], { ...safe, cwd: root, env })
    if (setup.status !== 0) throw failure('初始化', setup.status, setup.stderr)
    writeFileSync(init, "ALTER USER 'root'@'localhost' IDENTIFIED BY '" + password + "';\n", { mode: 0o600 })
    const child = spawn('mysqld', [...options, '--init-file=' + init], { windowsHide: true, stdio: 'ignore', cwd: root, env })
    // 启动失败可能只有 error 事件。确认 spawn 后才允许探测端口或等待退出。
    try { await once(child, 'spawn') } catch { throw failure('启动', child.exitCode) }
    server = child
    for (let i = 0; ; ++i) {
      if (!alive() || i > 100) throw failure('启动', server.exitCode)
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
    return await run({ ...env, FIT_TEST_DISPOSABLE_NATIVE_DB: 'true', FIT_MYSQL_PORT: port,
      FIT_TEST_ROOT_PASSWORD: password, FIT_TEST_DATADIR: data }, alive)
  } finally {
    if (running()) {
      const check = sql('SELECT @@datadir')
      if (check.status === 0 && realpathSync(check.stdout.trim()) === realpathSync(data)) sql('SHUTDOWN')
      if (running()) {
        const deadline = setTimeout(() => server.kill(), 15_000)
        try { await once(server, 'exit') } finally { clearTimeout(deadline) }
      }
    }
    const current = lstatSync(root, { bigint: true })
    if (!current.isDirectory() || original.ino !== current.ino || original.dev !== current.dev ||
        dirname(realpathSync(root)) !== realpathSync(base)) throw Error('临时目录位置不符')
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
