import fs from 'node:fs';
import { cli, command, git, preflight } from './preflight.mjs';
import { verify, verifyOptions } from './verify.mjs';
import { watch, watchOptions } from './watch-ci.mjs';

export function validate(state, options) {
  if (state.base !== 'origin/master' || !state.branch || state.branch === 'master') {
    throw Error('仅支持从任务分支向 origin/master 提交普通 PR');
  }
  if (!state.tree || state.tree !== options.tree) throw Error('暂存树与核对结果不符，请重新预检');
  if (!state.baseUpToDate) throw Error('目标分支已有新提交，请复核基线');
  if (state.staged.length && !options.message?.trim()) throw Error('暂存区有变更，请提供 --message');
  if (!state.staged.length && state.head === state.baseSha) throw Error('没有可提交的差异');
}

export async function create(options) {
  const { apply, tree, message, title, 'body-file': file } = options;
  if (!title?.trim() || !file) throw Error('需要 --title 和 --body-file（可用 - 从标准输入读取）');
  const body = fs.readFileSync(file === '-' ? 0 : file, 'utf8').replace(/^\uFEFF/, '').trim();
  if (!body) throw Error('PR 正文为空');
  if (apply) git('fetch', 'origin', 'master');
  const state = preflight(options);
  validate(state, options);
  const { branch, baseSha } = state;
  if (!apply) return { dryRun: true, branch, baseSha, tree, modules: state.modules, title };
  const verified = await verify(options);
  const checked = preflight(options);
  validate(checked, options);
  if (verified.tree !== tree || verified.baseSha !== baseSha || checked.baseSha !== baseSha ||
      checked.branch !== branch || checked.head !== state.head) throw Error('检查期间分支或基线已变化');
  if (state.staged.length) git('commit', '-m', message);
  const head = git('rev-parse', 'HEAD');
  if (git('rev-parse', 'HEAD^{tree}') !== tree || git('status', '--porcelain') ||
      git('branch', '--show-current') !== branch) throw Error('提交后内容或分支变化，已停止推送');
  if (!git('diff', '--name-only', baseSha, head, '--')) throw Error('目标分支与当前提交无差异');
  // 推送已验证的对象，重试时只复用当前分支指向 master 的同一张 PR。
  git('push', 'origin', head + ':refs/heads/' + branch);
  const list = JSON.parse(command('gh', ['pr', 'list', '--head', branch, '--base', 'master',
    '--state', 'open', '--json', 'url,isCrossRepository'])).filter(p => !p.isCrossRepository);
  if (list.length > 1) throw Error('匹配多张 PR，请手动核对');
  const url = list[0]?.url || command('gh', ['pr', 'create', '--draft', '--head', branch,
    '--base', 'master', '--title', title, '--body-file', '-'], { input: body.replaceAll('{{HEAD}}', head) });
  const pr = JSON.parse(command('gh', ['pr', 'view', url, '--json',
    'number,headRefOid,headRefName,baseRefOid,baseRefName,state,isDraft,url']));
  console.error(`PR #${pr.number} ${pr.url} ${head}`);
  if (pr.headRefOid !== head || pr.headRefName !== branch || pr.baseRefName !== 'master' ||
      pr.baseRefOid !== baseSha || pr.state !== 'OPEN') throw Error('远端 PR 与本地提交或基线不一致');
  const ci = options.watch ? await watch({ ...options, pr: pr.number, head }) : undefined;
  return { pr, existing: !!list.length, verified, ci };
}

cli(import.meta.url, {
  ...verifyOptions, ...watchOptions,
  tree: { type: 'string' }, message: { type: 'string' }, title: { type: 'string' },
  'body-file': { type: 'string' }, apply: { type: 'boolean' }, watch: { type: 'boolean' },
}, create);
