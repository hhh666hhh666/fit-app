import { execFileSync } from 'node:child_process';
import { parseArgs } from 'node:util';
import { pathToFileURL } from 'node:url';

export function cli(url, options, action) {
  if (!process.argv[1] || url !== pathToFileURL(process.argv[1]).href) return;
  const start = Date.now();
  Promise.resolve().then(async () => {
    const { values } = parseArgs({ options });
    const result = await action(values);
    console.log(JSON.stringify({ ...result, ms: Date.now() - start }));
  }).catch(error => {
    console.error(error.message);
    process.exitCode = 1;
  });
}

export const baseOptions = { base: { type: 'string', default: 'origin/master' }, all: { type: 'boolean' } };

export function command(file, args, options = {}) {
  return execFileSync(file, args, {
    encoding: 'utf8', stdio: ['pipe', 'pipe', 'pipe'], timeout: 60000,
    maxBuffer: 16 * 1024 * 1024, ...options,
  }).trimEnd();
}

export const git = (...args) => command('git', args);
const paths = text => text.split('\0').filter(Boolean);
const modules = ['frontend', 'admin', 'backend', 'android-native'];
const rootDocs = new Set(['README.md', 'AGENTS.md', 'CLAUDE.md', 'CODEX.md', 'GEMINI.md',
  'CONTEXT.md', 'DESIGN.md', 'PRODUCT.md']);
const sharedWithAdmin = new Set(['frontend/src/utils/food-fields.ts', 'frontend/src/utils/diagnostics.ts',
  'frontend/src/uni.scss', 'frontend/src/static/favicon.svg']);

// 本地和 CI 使用同一规则。先核对改动所属工程，再补上使用共享文件的管理端。
export function affected(files, all = false) {
  if (all) return [...modules];
  let owner;
  let shared = false;
  for (const file of files) {
    if (rootDocs.has(file) || (file.startsWith('docs/') && file.endsWith('.md'))) continue;
    // 根更新日志注入 H5，前端反代配置也供后端的双层代理测试读取。
    const dir = file === 'CHANGELOG.md' ? 'frontend' : modules.find(name => file.startsWith(name + '/'));
    if (!dir || file === 'frontend/nginx.conf' || (owner && owner !== dir)) return [...modules];
    owner = dir;
    shared ||= sharedWithAdmin.has(file) || file.startsWith('frontend/src/assets/fonts/');
  }
  return modules.filter(name => name === owner || (shared && name === 'admin'));
}

export function preflight({ base = 'origin/master', all } = {}) {
  if (git('rev-parse', '--show-prefix')) throw Error('请在当前工作树根目录运行');
  const branch = git('branch', '--show-current');
  const head = git('rev-parse', 'HEAD');
  const baseSha = git('rev-parse', '--verify', '--end-of-options', base + '^{commit}');
  const fork = git('merge-base', baseSha, head);
  const changed = (...args) => paths(git('diff', '--name-only', '-z', '--no-renames', ...args, '--'));
  const staged = changed('--cached', head);
  const unstaged = changed();
  const untracked = paths(git('ls-files', '-o', '--exclude-standard', '-z'));
  const files = [...new Set([...changed(fork, head), ...staged, ...unstaged, ...untracked])].sort();
  const tree = unstaged.length || untracked.length ? null : git('write-tree');
  return { branch, head, base, baseSha, fork, baseUpToDate: fork === baseSha,
    tree, staged, unstaged, untracked, files, modules: affected(files, all) };
}

cli(import.meta.url, baseOptions, preflight);
