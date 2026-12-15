import { createHash } from 'node:crypto';
import { execFileSync } from 'node:child_process';
import { cli, git, preflight } from './preflight.mjs';
import { compare, gh, noConcurrentRelease, readRemote, remoteRefs, text, versionOf } from './release-lib.mjs';
import { hostStatus, publicStatus } from './verify-release.mjs';

export function impact(previous, files, subjects, notes) {
  const changes = { frontend: false, admin: false, backend: false, migrations: [], androidShell: false };
  for (const path of files) {
    for (const app of ['frontend', 'admin', 'backend']) if (path.startsWith(app + '/')) changes[app] = true;
    if (path.startsWith('android-shell/')) changes.androidShell = true;
    if (/^backend\/src\/main\/resources\/db\/.*\.sql$/.test(path)) changes.migrations.push(path);
  }
  const [major, minor, patch] = versionOf(previous).split('.').map(Number);
  const breaking = subjects.some(s => /^\w+(?:\([^)]+\))?!:|^BREAKING CHANGE:/i.test(s));
  const feature = /^### Added\s*$/mi.test(notes) || subjects.some(s => /^feat(?:\([^)]+\))?:/i.test(s));
  const summary = notes.split(/\r?\n/).filter(s => s.startsWith('- '));
  const suggested = breaking || !summary.length ? null :
    (feature ? [major, minor + 1, 0] : [major, minor, patch + 1]).join('.');
  return { ...changes, breaking, suggested, summary };
}

export function pendingNotes(source) {
  const parts = source.split(/^## \[未发布\][ \t]*\r?$/m);
  if (parts.length !== 2) throw Error('需要唯一的未发布章节');
  return parts[1].split(/^## /m)[0].trim();
}

export function checkBackupScripts(host, commit, read = file =>
  execFileSync('git', ['show', commit + ':scripts/' + file + '.sh'])) {
  if (host.retention !== 'auto') return;
  for (const [name, hash] of Object.entries(host.scripts)) {
    if (createHash('sha256').update(read(name)).digest('hex') !== hash) {
      throw Error(`${name}.sh 与自动续期绑定的宿主脚本不一致。按部署手册暂停、核验并重新授权后再发布`);
    }
  }
}

export async function buildFlags() {
  const flags = {};
  for (const key of ['VITE_CLIENT_REPORTS', 'VITE_DIAGNOSTICS_ENABLED']) {
    const value = await readRemote(key, () => gh('variable', 'get', key));
    if (!['true', 'false'].includes(value)) throw Error(key + ' 构建开关值无效');
    flags[key] = value;
  }
  return flags;
}

export async function releasePreflight({ version } = {}) {
  const local = preflight();
  const refs = remoteRefs();
  const base = refs.tags[refs.latest];
  const issues = [];
  if (local.head !== refs.master || local.baseSha !== refs.master) issues.push('请同步主线后在最新提交准备发布');
  if (!local.tree || local.staged.length) issues.push('工作树有变更');
  if (!local.branch || local.branch === 'master') issues.push('写入前请创建独立任务工作树');
  if (version && compare(version, refs.latest) <= 0) issues.push('目标版本必须高于最新远端标签');
  if (version && git('tag', '--list', 'v' + versionOf(version))) issues.push('本地已有同名标签');
  if (git('merge-base', base, refs.master) !== base) issues.push('最新标签不在主线历史内');
  const range = base + '..' + refs.master;
  const files = git('diff', '--name-only', '--no-renames', '-z', range, '--').split('\0').filter(Boolean);
  const commits = git('log', '--format=%s', range).split('\n').filter(Boolean);
  const breaking = git('log', '-1', '--format=%H', '--grep=^BREAKING CHANGE:', range);
  const notes = pendingNotes(git('show', refs.master + ':CHANGELOG.md'));
  const changes = impact(refs.latest, files, breaking ? [...commits, 'BREAKING CHANGE:'] : commits, notes);
  if (changes.breaking) issues.push('存在破坏兼容的变更，须单独评估版本与迁移范围');
  if (!changes.summary.length) issues.push('未发布章节为空，内部维护通常无需发版');
  const flags = await buildFlags();
  const { scripts, ...host } = await hostStatus();
  if (host.version !== refs.latest) issues.push('生产版本与最新标签不同，先核对上次发布');
  const client = await publicStatus(host.version, refs.tags[host.version]);
  for (const check of [noConcurrentRelease, () => checkBackupScripts({ ...host, scripts }, refs.master)]) {
    try { await check(); } catch (e) { issues.push(e.message); }
  }
  return { branch: local.branch, master: refs.master, latest: refs.latest, version, commits, files,
    changes, flags, host, client, issues, ready: !issues.length };
}

cli(import.meta.url, { version: text }, releasePreflight);
