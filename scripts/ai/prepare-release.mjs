import { execFileSync } from 'node:child_process';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { isDeepStrictEqual } from 'node:util';
import { cli, command, git, preflight } from './preflight.mjs';
import { bash, verify, verifyOptions } from './verify.mjs';
import { compare, flag, remoteRefs, text, versionOf } from './release-lib.mjs';
import { pendingNotes } from './release-preflight.mjs';

export const files = ['CHANGELOG.md', 'backend/pom.xml', 'frontend/package.json', 'frontend/package-lock.json'];
export const subject = version => 'chore(release): 发布 v' + version;
const today = () => new Intl.DateTimeFormat('sv-SE', { timeZone: 'Asia/Shanghai' }).format(new Date());
const canonical = s => s.replaceAll('\r\n', '\n');
const fromGit = (ref, file) => execFileSync('git', ['show', ref + ':' + file], { encoding: 'utf8' });

// 只在临时目录让 npm 派生锁文件，逐字段排除版本以外的改动。
function npmFiles(original, version) {
  const cwd = fs.mkdtempSync(path.join(os.tmpdir(), 'fit-version-'));
  try {
    const names = files.slice(2);
    for (const name of names) fs.writeFileSync(path.join(cwd, path.basename(name)), original[name]);
    const args = ['version', version, '--no-git-tag-version', '--ignore-scripts', '--offline'];
    if (process.platform === 'win32') command('cmd.exe', ['/d', '/c', 'npm.cmd', ...args], { cwd });
    else command('npm', args, { cwd });
    const output = {};
    for (const name of names) {
      const expected = JSON.parse(original[name]);
      expected.version = version;
      if (expected.packages) expected.packages[''].version = version;
      const data = fs.readFileSync(path.join(cwd, path.basename(name)), 'utf8');
      if (!isDeepStrictEqual(JSON.parse(data), expected)) throw Error('npm 产生了额外的依赖变更');
      output[name] = canonical(data);
    }
    return output;
  } finally { fs.rmSync(cwd, { recursive: true, force: true }); }
}

export function render(original, target, date) {
  const version = versionOf(target);
  const [log, pom, pkg, lock] = files.map(file => original[file]);
  const old = JSON.parse(pkg).version;
  if (compare(version, old) <= 0 || JSON.parse(lock).version !== old || JSON.parse(lock).packages[''].version !== old ||
      !pom.includes('    <version>' + old + '-SNAPSHOT</version>')) throw Error('版本未递增或原版本不一致');
  if (!/^\d{4}-\d\d-\d\d$/.test(date) || !/^- .+/m.test(pendingNotes(log)) || log.includes('## [' + version + ']')) {
    throw Error('日期不合法、未发布内容为空或版本段已存在');
  }
  return {
    [files[0]]: log.replace(/^## \[未发布\][ \t]*$/m, `## [未发布]\n\n## [${version}] - ${date}`),
    [files[1]]: pom.replace('    <version>' + old + '-SNAPSHOT</version>', '    <version>' + version + '-SNAPSHOT</version>'),
    ...npmFiles(original, version),
  };
}

export function checkVersion(version) {
  command(bash(), ['scripts/check-version.sh', 'v' + version]);
  const check = `
    import { readFileSync } from 'node:fs';
    import { parseChangelog, stripDev } from './frontend/src/utils/changelog.ts';
    const [entry] = parseChangelog(readFileSync('CHANGELOG.md','utf8'));
    const items = entry.sections.flatMap(s => s.items.map(stripDev));
    if (entry.version !== process.argv[1] || !items.length || items.some(s => !s)) process.exit(1);
    console.log(JSON.stringify(items));`;
  return JSON.parse(command(process.execPath, ['--experimental-strip-types', '--input-type=module', '-e', check, version]));
}

export function releaseState(version, resume = false, refs = remoteRefs()) {
  version = versionOf(version);
  const state = preflight({ base: refs.master });
  const { head, branch, staged, unstaged, untracked } = state;
  if (!branch || branch === 'master' || untracked.length ||
      [...staged, ...unstaged].some(file => !files.includes(file))) throw Error('请在独立任务分支处理发布，先核对无关改动');
  if (refs.tags[version] || compare(version, refs.latest) <= 0) throw Error('版本号已占用或未递增');
  const committed = git('log', '-1', '--format=%s') === subject(version);
  const localTag = 'refs/tags/v' + version;
  if (git('tag', '--list', 'v' + version) && (!committed || git('cat-file', '-t', localTag) !== 'tag' ||
      git('rev-parse', localTag + '^{commit}') !== head)) throw Error('本地存在冲突的版本标签');
  if (!resume && (committed || staged.length || unstaged.length)) throw Error('存在未完成操作，请核对后使用 --resume');
  const base = committed ? git('rev-parse', 'HEAD^') : head;
  if (refs.master !== base && refs.master !== head) throw Error('远端主线与本次发布基线不一致');
  if (committed && (staged.length || unstaged.length ||
      git('rev-list', '--parents', '-1', head) !== head + ' ' + base ||
      git('diff', '--name-only', '--no-renames', base, head).split('\n').some(file => !files.includes(file)))) {
    throw Error('发布提交包含其他内容');
  }
  const original = Object.fromEntries(files.map(file => [file, canonical(fromGit(base, file))]));
  if (JSON.parse(original[files[2]]).version !== refs.latest || git('merge-base', refs.tags[refs.latest], base) !== refs.tags[refs.latest]) {
    throw Error('原版本与远端最新标签或主线历史不一致');
  }
  const current = {};
  for (const file of files) {
    if (!fs.lstatSync(file).isFile()) throw Error('发布文件必须为普通文件');
    current[file] = canonical(fs.readFileSync(file, 'utf8'));
  }
  const date = current[files[0]] === original[files[0]] ? today() :
    current[files[0]].split('## [' + version + '] - ')[1]?.slice(0, 10);
  const expected = render(original, version, date);
  for (const file of files) {
    if (current[file] !== expected[file] && (committed || current[file] !== original[file])) {
      throw Error('发布文件包含计划外改动 ' + file);
    }
    if (staged.includes(file) && canonical(fromGit('', file)) !== expected[file]) throw Error('暂存区内容已变化 ' + file);
  }
  return { base, branch, head, version, date, committed, original, expected };
}

export async function prepare(options, state = releaseState(options.version, options.resume), validate = verify) {
  const { version, date, base, head, branch, committed, original, expected } = state;
  const summary = { version, date, base, head, branch, committed, files, notes: pendingNotes(original[files[0]]) };
  if (!options.apply) return { ...summary, dryRun: true };
  if (!committed) {
    for (const file of files) {
      const content = canonical(fs.readFileSync(file, 'utf8'));
      if (content === expected[file]) continue;
      if (content !== original[file]) throw Error('写入前文件发生变化 ' + file);
      fs.writeFileSync(file, expected[file]);
    }
    git('add', '--', ...files);
  }
  const items = checkVersion(version);
  const verified = await validate({ ...options, base, all: true });
  if (git('rev-parse', 'HEAD') !== head || git('branch', '--show-current') !== branch ||
      git('write-tree') !== verified.tree || git('diff', '--name-only') || git('ls-files', '--others', '--exclude-standard')) {
    throw Error('验证期间工作树发生变化');
  }
  const diff = git('diff', '--cached', '--no-color', base, '--');
  for (const file of files) {
    if (canonical(fromGit('', file)) !== expected[file]) throw Error('暂存内容与版本计划不符 ' + file);
  }
  if (git('diff', '--cached', '--name-only', '--no-renames', base, '--').split('\n').some(f => !files.includes(f))) {
    throw Error('暂存区出现其他文件');
  }
  return { ...summary, items, diff, verified };
}

export const prepareOptions = { version: text, apply: flag, fresh: flag, session: verifyOptions.session };
cli(import.meta.url, prepareOptions, prepare);
