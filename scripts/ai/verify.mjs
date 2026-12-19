import { execFile } from 'node:child_process';
import { isUtf8 } from 'node:buffer';
import { createHash } from 'node:crypto';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { promisify } from 'node:util';
import { baseOptions, cli, command, git, preflight } from './preflight.mjs';

const execute = promisify(execFile);
const windows = process.platform === 'win32';
const digest = data => createHash('sha256').update(JSON.stringify(data)).digest('hex');
export const verifyOptions = {
  ...baseOptions, fresh: { type: 'boolean' }, session: { type: 'string' },
};

export function bash() {
  if (!windows) return 'bash';
  // Windows 的 bash.exe 可能指向 WSL，使用当前 Git 随附的 Bash。
  const bin = path.resolve(git('--exec-path'), '../../../bin/bash.exe');
  if (!fs.existsSync(bin)) throw Error('未找到 Git for Windows 的 Bash');
  return bin;
}

function tool(name, args) {
  // cmd 只接收本文件中的固定 npm / Maven 命令，用户参数不经过 shell。
  return windows ? ['cmd.exe', '/d', '/c', name + '.cmd', ...args] : [name, ...args];
}

export function plan({ baseSha, modules }, shell) {
  const groups = [];
  const step = (name, argv, cwd = '.') => ({ name, argv, cwd });
  groups.push([step('docs-tests', [process.execPath, '--test', 'scripts/ai/check-docs.test.mjs',
    'scripts/ai/workflow.test.mjs', 'scripts/ai/release.test.mjs'])]);
  for (const cwd of modules) {
    if (cwd === 'android-native') {
      const wrapper = windows ? ['cmd.exe', '/d', '/c', 'gradlew.bat'] : ['./gradlew'];
      groups.push([step('android-native/debug', [...wrapper,
        ':app:testDebugUnitTest', ':app:lintDebug', ':app:assembleDebug'], cwd)]);
      continue;
    }
    if (cwd === 'backend') {
      groups.push([step('backend/test', tool('mvn', ['-B', '-ntp', 'test']), cwd)]);
      continue;
    }
    const scripts = cwd === 'frontend' ? ['typecheck', 'test:photo', 'build:h5'] : ['typecheck', 'build'];
    groups.push([step(cwd + '/ci', tool('npm', ['ci', '--prefer-offline']), cwd),
      ...scripts.map(script => step(cwd + '/' + script, tool('npm', ['run', script]), cwd))]);
  }
  groups.push([step('diff', ['git', 'diff', '--cached', '--check', baseSha, '--'])],
    [step('docs', [process.execPath, 'scripts/ai/check-docs.mjs', '--diff-base', baseSha])]);
  for (const name of ['doc-links', 'todo-archive', 'module-tests', 'mapper-sql', 'hardcoded-colors', 'tab-config']) {
    const args = name === 'hardcoded-colors' ? ['--strict'] : [];
    groups.push([step(name, [shell, 'scripts/check-' + name + '.sh', ...args])]);
  }
  return groups;
}

// Windows 上 Maven 和测试进程可能分别使用本地编码、UTF-8，逐行解码。
function decode(buffer) {
  if (!buffer) return '';
  if (!windows || isUtf8(buffer)) return buffer.toString('utf8');
  const decoder = new TextDecoder('gb18030');
  return buffer.toString('latin1').split('\n').map(raw => {
    const line = Buffer.from(raw, 'latin1');
    return isUtf8(line) ? line.toString('utf8') : decoder.decode(line);
  }).join('\n');
}

export function summarize(output) {
  const lines = output.split(/\r?\n/);
  const warnings = [...new Set(lines.filter(s => /^(提醒 |警告)|未配置|\bwarn(?:ing)?\b/i.test(s)))];
  const tests = lines.findLast(s => /^(?:ℹ|#) (?:tests|pass) \d+/.test(s) || /Tests run: .*Failures:/.test(s));
  return { tests, ...(warnings.length && { warningCount: warnings.length,
    warnings: warnings.slice(0, 3).map(s => s.slice(0, 200)) }) };
}

async function runStep({ name, argv: [file, ...args], cwd }) {
  const start = Date.now();
  try {
    const { stdout, stderr } = await execute(file, args, {
      cwd, encoding: 'buffer', timeout: cwd === 'android-native' ? 1500000 : 900000, maxBuffer: 16 * 1024 * 1024, windowsHide: true,
    });
    return { name, code: 0, ms: Date.now() - start, ...summarize(decode(stdout) + '\n' + decode(stderr)) };
  } catch (e) {
    const tail = [e.stdout, e.stderr].filter(Boolean).map(decode).join('\n').slice(-2400);
    throw Error(`${name} 失败 (${e.signal || e.code || 'unknown'})\n${tail || e.message}`);
  }
}

// 每个工程内按安装、测试、构建顺序执行。出错后等待在途任务结束，不再领取新任务。
export async function schedule(groups, run = runStep) {
  const queue = groups.slice();
  const results = [], errors = [];
  async function worker() {
    while (!errors.length && queue.length) {
      for (const step of queue.shift()) {
        if (errors.length) return;
        try { results.push(await run(step)); }
        catch (e) { errors.push(e.message); }
      }
    }
  }
  await Promise.all(Array.from({ length: 4 }, worker));
  if (errors.length) throw Error(errors.join('\n'));
  return results;
}

function snapshot(options) {
  const state = preflight(options);
  if (!state.tree) throw Error('有未暂存或未跟踪文件，请核对并按路径暂存任务文件后再验证');
  return state;
}

// Git 树涵盖全部受控文件。额外核对构建环境和本地覆盖配置，只保存摘要。
export function inputKey(state, session, groups) {
  const env = Object.keys(process.env).filter(k =>
    /^(PATH$|HOME$|USERPROFILE$|ANDROID_|GRADLE_|JAVA|JDK|M2|MAVEN|NODE|NPM|VITE|UNI_|SPRING|CI$|LANG|LC_|TZ$|GIT_)/i.test(k)
  ).sort().map(k => [k, process.env[k]]);
  const configs = [path.join(os.homedir(), '.npmrc'), path.join(os.homedir(), '.m2', 'settings.xml'),
    'frontend/CHANGELOG.md'];
  if (state.modules.includes('android-native')) {
    configs.push('android-native/local.properties',
      path.join(process.env.GRADLE_USER_HOME || path.join(os.homedir(), '.gradle'), 'gradle.properties'));
  }
  for (const dir of ['.', ...state.modules]) {
    for (const name of fs.readdirSync(dir)) {
      if (/^(?:\.env(?:\.|$)|\.npmrc$)/.test(name)) configs.push(path.join(dir, name));
    }
  }
  const files = configs.filter(f => fs.existsSync(f) && fs.statSync(f).isFile()).map(f => [f, digest(fs.readFileSync(f, 'utf8'))]);
  return digest([session, process.cwd(), state.branch, state.baseSha, state.tree, groups,
    process.version, process.platform, process.arch, env, files]);
}

// 记录已安装依赖的文件清单和元数据，识别工作树外的依赖变化及本地重装。
export function dependencies(modules) {
  // Android SDK 和本机 Gradle 插件不在依赖清单内，交由 Gradle 自行判断任务是否仍是最新。
  if (modules.includes('android-native')) return null;
  const hash = createHash('sha256');
  for (const mod of modules) {
    const dir = mod === 'backend' ? path.join(os.homedir(), '.m2/repository') : mod + '/node_modules';
    if (!fs.existsSync(dir) || fs.lstatSync(dir).isSymbolicLink()) return null;
    for (const entry of fs.readdirSync(dir, { recursive: true, withFileTypes: true })) {
      if (entry.isDirectory()) continue;
      const file = path.join(entry.parentPath, entry.name);
      if (entry.isSymbolicLink() && !fs.realpathSync(file).startsWith(path.resolve(dir) + path.sep)) return null;
      if (mod === 'backend' && !/\.(jar|pom)$/.test(file)) continue;
      const info = fs.lstatSync(file);
      hash.update(JSON.stringify([file, info.size, info.ctimeMs, info.mtimeMs, info.mode]));
    }
  }
  return hash.digest('hex');
}

export function reusable(record, key, groups, deps) {
  const names = groups.flat().map(step => step.name).sort();
  return !!deps && record?.key === key && record.dependencies === deps &&
    Array.isArray(record.results) && record.results.length === names.length &&
    record.results.every(r => r?.code === 0) &&
    record.results.map(r => r.name).sort().every((name, i) => name === names[i]);
}

function installed(modules) {
  try {
    const versions = [git('--version'), command(bash(), ['--version'])];
    if (modules.some(m => m === 'frontend' || m === 'admin')) versions.push(command(...toolCommand('npm', '--version')));
    if (modules.includes('backend')) {
      if (process.env.MAVEN_OPTS?.includes('maven.repo.local') ||
          fs.existsSync(path.join(os.homedir(), '.m2/settings.xml'))) return null;
      versions.push(command(...toolCommand('mvn', '-v')), command('java', ['--version']));
    }
    const stamp = dependencies(modules);
    return stamp && digest([versions, stamp]);
  } catch { return null; } // 无法确认依赖或版本时仍允许完整验证
}

function toolCommand(name, flag) {
  const [file, ...args] = tool(name, [flag]);
  return [file, args];
}

export async function verify(options = {}) {
  const state = snapshot(options);
  const groups = plan(state, bash());
  const session = options.session || process.env.CODEX_THREAD_ID;
  const cache = session && path.join(git('rev-parse', '--absolute-git-dir'),
    'fit-verify-' + digest(session) + '.json');
  const key = inputKey(state, session, groups);
  const summary = { baseSha: state.baseSha, tree: state.tree, modules: state.modules };
  if (cache && fs.existsSync(cache)) {
    let record;
    try { record = JSON.parse(fs.readFileSync(cache, 'utf8')); } catch { /* 记录损坏时重跑 */ }
    if (!options.fresh && record?.key === key && reusable(record, key, groups, installed(state.modules))) {
      if (inputKey(snapshot(options), session, groups) !== key) throw Error('复用期间输入发生变化');
      return { ...summary, reused: true, results: record.results };
    }
    fs.unlinkSync(cache);
  }
  const results = await schedule(groups);
  const deps = cache && !options.fresh && installed(state.modules);
  if (inputKey(snapshot(options), session, groups) !== key) throw Error('验证期间输入发生变化，请重新检查');
  if (deps) {
    const summaryRows = results.map(({ name, code, ms, warningCount }) => ({ name, code, ms, warningCount }));
    fs.writeFileSync(cache, JSON.stringify({ key, dependencies: deps, results: summaryRows }), { mode: 0o600 });
  }
  return { ...summary, reused: false, recorded: !!deps, results };
}

cli(import.meta.url, verifyOptions, verify);
