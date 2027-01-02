import { execFileSync } from 'node:child_process';
import { appendFileSync } from 'node:fs';
import { affected, cli, git } from './preflight.mjs';

const all = affected([], true);
const full = reason => ({ modules: [...all], reason });

function inspect(env) {
  if (env.GITHUB_EVENT_NAME !== 'pull_request') return full('非 PR 事件，检查全部工程');
  try {
    // 默认检出的是 GitHub 生成的合并提交。仅在两个父提交都与事件一致时缩小范围。
    const [checkout, base, head, ...extra] = git('rev-list', '-1', '--parents', 'HEAD').split(' ');
    if (!head || extra.length || checkout !== env.GITHUB_SHA || base !== env.BASE_SHA || head !== env.HEAD_SHA) {
      return full('无法确认 PR 合并提交，检查全部工程');
    }
    // 按原始字节读取。重命名保留新旧路径，文件名中的空白、换行和 BOM 均不剥离。
    const bytes = execFileSync('git', ['diff', '--name-only', '-z', '--no-renames', base, 'HEAD', '--'], {
      stdio: 'pipe', timeout: 60000, maxBuffer: 16 * 1024 * 1024,
    });
    const text = new TextDecoder('utf-8', { fatal: true, ignoreBOM: true }).decode(bytes);
    if (!text.endsWith('\0')) return full('差异为空或不完整，检查全部工程');
    const files = text.slice(0, -1).split('\0');
    if (files.includes('')) return full('差异包含空路径，检查全部工程');
    const modules = affected(files);
    if (modules.length === all.length) return full('跨工程或无法隔离的改动，检查全部工程');
    return { modules, reason: modules.length ? '按 PR 合并差异检查相关工程' : '仅修改文档' };
  } catch {
    return full('无法完整读取 PR 差异，检查全部工程');
  }
}

export function ciScope(env = process.env) {
  return inspect(env).modules;
}

cli(import.meta.url, {}, () => {
  const result = inspect(process.env);
  const output = all.map(name => {
    const key = name === 'android-native' ? 'android' : name;
    return `${key}=${result.modules.includes(name)}\n`;
  });
  if (process.env.GITHUB_OUTPUT) appendFileSync(process.env.GITHUB_OUTPUT, output.join(''));
  return result;
});
