import { setTimeout as sleep } from 'node:timers/promises';
import { command, git } from './preflight.mjs';

export const repo = 'hhh666hhh666/fit-app';
export const versionPattern = /^(?:0|[1-9]\d{0,5})\.(?:0|[1-9]\d{0,5})\.(?:0|[1-9]\d{0,5})$/;
export const text = { type: 'string' };
export const flag = { type: 'boolean' };

export function versionOf(value) {
  const version = value?.replace(/^v/, '');
  if (!versionPattern.test(version)) throw Error('需要规范的三段版本号');
  return version;
}

export function sha(value) {
  if (!/^[0-9a-f]{40}$/.test(value)) throw Error('需要完整的 40 位提交号');
  return value;
}

export function compare(a, b) {
  const x = versionOf(a).split('.').map(Number), y = versionOf(b).split('.').map(Number);
  return x[0] - y[0] || x[1] - y[1] || x[2] - y[2];
}

export function gh(...args) {
  return command('gh', [...args, '--repo', repo]);
}

// 只重试幂等查询，绝不重试提交、推送或部署。
export async function readRemote(label, read) {
  for (let attempt = 0; ; attempt++) {
    try { return await read(); }
    catch {
      if (attempt === 2) throw Error(`${label} 查询失败，未确认结果`);
      await sleep(1500 * (attempt + 1));
    }
  }
}

export function parseRefs(output) {
  const refs = new Map(output.split('\n').map(line => line.trim().split(/\s+/)).map(([id, ref]) => [ref, id]));
  const tags = {};
  for (const [ref, id] of refs) {
    if (!ref?.startsWith('refs/tags/v')) continue;
    const version = ref.slice(11);
    if (versionPattern.test(version)) tags[version] = sha(refs.get(ref + '^{}') || id);
  }
  const latest = Object.keys(tags).sort(compare).pop();
  if (!latest) throw Error('无法确定上一版本');
  return { master: sha(refs.get('refs/heads/master')), latest, tags };
}

export function remoteRefs() {
  for (const kind of [[], ['--push']]) {
    const url = git('remote', 'get-url', ...kind, '--all', 'origin');
    if (!['https://github.com/', 'git@github.com:', 'ssh://git@github.com/']
      .some(prefix => url === prefix + repo || url === prefix + repo + '.git')) {
      throw Error('origin 读写地址必须指向本项目');
    }
  }
  return parseRefs(git('ls-remote', 'origin', 'refs/heads/master', 'refs/tags/v*'));
}

export async function noConcurrentRelease() {
  const runs = await readRemote('发布队列', () => JSON.parse(gh('run', 'list', '--workflow', 'release.yml',
    '--limit', '100', '--json', 'status,url')));
  const active = runs.find(r => r.status !== 'completed');
  if (active) throw Error('已有发布任务，请先核对 ' + active.url);
}
