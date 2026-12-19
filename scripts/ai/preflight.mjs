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

// 只根据文件扩大验证范围。无法隔离的变更按全部工程处理。
export function affected(files, all = false) {
  const found = new Set();
  for (const file of files) {
    const dir = file.split('/')[0];
    if (file === 'CHANGELOG.md' || file === 'frontend/src/utils/food-fields.ts') found.add('frontend');
    if (file === 'frontend/src/utils/food-fields.ts') found.add('admin');
    if (modules.includes(dir)) found.add(dir);
    else if (!file.endsWith('.md') || file.startsWith('.agents/skills/')) all = true;
  }
  if (found.has('backend') && found.size > 1) all = true;
  return modules.filter(name => all || found.has(name));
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
