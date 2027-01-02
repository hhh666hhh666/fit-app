import { execFileSync } from 'node:child_process';
import { appendFileSync } from 'node:fs';
import { affected, cli, git } from './preflight.mjs';
import { androidChecks, fullAndroid } from './android-scope.mjs';

const all = affected([], true);
const full = reason => ({ modules: [...all], android: fullAndroid, reason });

function gitText(...args) {
  const bytes = execFileSync('git', args, { stdio: 'pipe', timeout: 60000, maxBuffer: 16 * 1024 * 1024 });
  return new TextDecoder('utf-8', { fatal: true, ignoreBOM: true }).decode(bytes);
}

// --raw 同时提供两端的模式和对象。禁用重命名折叠，保留 NUL 分隔的原始路径。
function changesSince(base) {
  const fields = gitText('diff', '--raw', '--no-abbrev', '-z', '--no-renames', base, 'HEAD', '--').split('\0');
  if (fields.pop() !== '' || !fields.length || fields.length % 2) throw Error('差异为空或不完整');
  const changes = [];
  for (let i = 0; i < fields.length; i += 2) {
    const match = /^:(\d{6}) (\d{6}) ([0-9a-f]{40}) ([0-9a-f]{40}) ([ADMT])$/.exec(fields[i]);
    const path = fields[i + 1];
    if (!match || !path) throw Error('无法核实文件变化');
    const [, oldMode, newMode, before, after, status] = match;
    const regularEdit = status === 'M' && oldMode === '100644' && newMode === oldMode;
    changes.push({ path, regularEdit, before, after });
  }
  return changes;
}

function inspect(env) {
  if (env.GITHUB_EVENT_NAME !== 'pull_request') return full('非 PR 事件，检查全部工程');
  try {
    // 默认检出的是 GitHub 生成的合并提交。仅在两个父提交都与事件一致时缩小范围。
    const [checkout, base, head, ...extra] = git('rev-list', '-1', '--parents', 'HEAD').split(' ');
    if (!head || extra.length || checkout !== env.GITHUB_SHA || base !== env.BASE_SHA || head !== env.HEAD_SHA) {
      return full('无法确认 PR 合并提交，检查全部工程');
    }
    const changes = changesSince(base);
    const modules = affected(changes.map(c => c.path));
    if (modules.length === all.length) return full('跨工程或无法隔离的改动，检查全部工程');
    const native = changes.filter(c => c.path.startsWith('android-native/'));
    const android = native.length ? androidChecks(native, id => gitText('cat-file', 'blob', id)) : [];
    return { modules, android, reason: modules.length ? '按 PR 合并差异检查相关工程' : '仅修改文档' };
  } catch {
    return full('无法完整读取 PR 差异，检查全部工程');
  }
}

export function ciScope(env = process.env) {
  return inspect(env).modules;
}

cli(import.meta.url, {}, () => {
  const result = inspect(process.env);
  const output = [
    ...all.filter(name => name !== 'android-native').map(key => key + '=' + result.modules.includes(key)),
    ...fullAndroid.map(key => key + '=' + result.android.includes(key)),
  ];
  if (process.env.GITHUB_OUTPUT) appendFileSync(process.env.GITHUB_OUTPUT, output.join('\n') + '\n');
  return result;
});
