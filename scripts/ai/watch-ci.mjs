import { setTimeout as sleep } from 'node:timers/promises';
import { fullAndroid } from './android-scope.mjs';
import { cli, command } from './preflight.mjs';

// 固定名称也用于发布前核对主干。PR 可以免跑构建，不能缺少整个任务。
export const scope = '范围 · 核对合并差异';
export const exempt = '确认本次无相关改动';
export const builds = {
  '后端 · Maven 单测': ['backend', '跑单元测试', '隔离 MySQL 验证日志、访问统计和更新准入',
    '独立迁移、转储恢复与批量同步撤权', '隔离 HTTPS 合成终端与双层代理'],
  '前端 · 类型检查与构建': ['frontend', '前端安装依赖', '前端类型检查', '前端照片测试', '前端构建'],
  '管理端 · 类型检查与构建': ['admin', '管理端安装依赖', '管理端类型检查', '管理端构建'],
  'Android · 客户端与设备测试编译': ['android', '原生客户端检查', '编译设备测试并检查 QA 和未签 Release',
    '记录本次检出版本和各构建类型 Lint 证据'],
  'Android · 两版升级与 HTTPS 互通': ['android_tools', '准备离线互通测试依赖', '校验隔离发布工具与两版演练包',
    '独立回环 HTTPS 与双客户端请求边界'],
  'Android · 三版同签与包名切换': ['android_repair', '准备离线签验依赖', '专用连接策略与三版签后原件',
    '切回原标识的三版修复包、跨代签验与 Kotlin 客户端互通'],
};
export const mandatory = {
  '文档 · 链接与引用自检': ['文档检查器回归测试', '工作流脚本回归测试', '协作文档与新增密钥检查', '链接与路径引用自检',
    '待办归档守卫', '模块测试守卫', '注解 SQL 实体用法守卫', '写死颜色守卫', '主 tab 手写点一致性',
    '技术日志清理、检索及 Linux 句柄回归', '双层代理与原生更新回归'],
  'Android 原生 · 单测、Lint 与 Debug 构建': ['核对三组原生检查'],
};
export const jobs = [...Object.keys(mandatory), scope, ...Object.keys(builds)];

function step(job, name) {
  const matches = job.steps?.filter(s => s.name === name);
  if (matches?.length !== 1 || matches[0].status !== 'completed' ||
    !['success', 'skipped'].includes(matches[0].conclusion)) throw Error('无法核实 CI 步骤 ' + job.name + ' / ' + name);
  return matches[0].conclusion;
}

function coverage(run) {
  const byName = new Map(run.jobs.map(j => [j.name, j]));
  for (const [name, names] of Object.entries(mandatory)) {
    if (names.some(s => step(byName.get(name), s) !== 'success')) throw Error('缺少必跑步骤 ' + name);
  }
  const plan = byName.get(scope);
  if (step(plan, '核定本次构建范围') !== 'success') throw Error('未核定 CI 范围');
  const omitted = new Set();
  for (const [name, [module, ...steps]] of Object.entries(builds)) {
    const job = byName.get(name);
    const skip = step(plan, '免构建 ' + module) === 'success';
    if ((skip && run.event !== 'pull_request') ||
      step(job, exempt) !== (skip ? 'success' : 'skipped') ||
      steps.some(s => step(job, s) !== (skip ? 'skipped' : 'success'))) {
      throw Error('CI 范围与执行结果不一致 ' + name);
    }
    if (skip) omitted.add(module);
  }
  // 合法组合只有不涉及 Android、仅客户端、客户端加两版、三组全跑。
  const androidChecks = fullAndroid.filter(key => !omitted.has(key));
  if (androidChecks.some((key, i) => key !== fullAndroid[i])) throw Error('Android 检查组合不一致');
  const exemptModules = [...omitted].filter(key => !fullAndroid.slice(1).includes(key));
  return { exemptModules, androidChecks };
}

export function inspect(pr, head) {
  if (pr.headRefOid !== head) throw Error('PR 提交已变化，请复核新差异');
  if (pr.state !== 'OPEN') throw Error('PR 已关闭或合并');
  const checks = pr.statusCheckRollup.filter(c => c.workflowName === 'CI');
  const missing = jobs.filter(name => !checks.some(c => c.name === name));
  const failed = checks.filter(c => c.status === 'COMPLETED' && c.conclusion !== 'SUCCESS');
  if (failed.length) throw Error(failed.map(c => `${c.name} ${c.conclusion} ${c.detailsUrl}`).join('\n'));
  const pending = checks.filter(c => c.status !== 'COMPLETED').map(c => c.name);
  if (missing.length || pending.length) return { pending: [...missing, ...pending] };
  if (checks.length !== jobs.length) throw Error('CI 任务重复或工作流已变化');
  const ids = new Set(checks.map(c => c.detailsUrl?.match(/\/actions\/runs\/(\d+)/)?.[1]));
  if (ids.size !== 1 || ids.has(undefined)) throw Error('无法确定唯一的 CI 运行');
  return { id: [...ids][0] };
}

function verifiedCoverage(run, head, event) {
  if (run.headSha !== head || run.event !== event || run.workflowName !== 'CI') {
    throw Error('CI 事件、工作流或提交号不匹配');
  }
  if (run.status !== 'completed') return false;
  const bad = run.jobs.filter(j => j.conclusion !== 'success' || j.status !== 'completed');
  if (run.conclusion !== 'success' || bad.length || run.jobs.length !== jobs.length || jobs.some(name => !run.jobs.some(j => j.name === name))) {
    throw Error(`CI 未完整通过 ${run.url} ${bad.map(j => j.name).join(', ')}`);
  }
  return coverage(run);
}

export function checkRun(run, head, event = 'pull_request') {
  return Boolean(verifiedCoverage(run, head, event));
}

export const watchOptions = { timeout: { type: 'string', default: '1800' } };

export async function watch({ pr, head, timeout = '1800' }, gh = args => JSON.parse(command('gh', args))) {
  if (!/^[1-9]\d*$/.test(pr) || !/^[0-9a-f]{40}$/.test(head) || !/^[1-9]\d{0,4}$/.test(timeout)) {
    throw Error('需要 --pr 编号、--head 完整提交号，--timeout 使用正整数秒');
  }
  const deadline = Date.now() + Number(timeout) * 1000;
  const read = () => inspect(gh(['pr', 'view', String(pr), '--json', 'headRefOid,state,statusCheckRollup']), head);
  let waiting;
  do {
    const state = read();
    waiting = state.pending?.join(', ') || '运行结束';
    if (state.id) {
      const run = gh(['run', 'view', state.id, '--json', 'headSha,event,workflowName,status,conclusion,jobs,url']);
      const checked = verifiedCoverage(run, head, 'pull_request');
      if (checked && read().id === state.id) {
        return { head, url: run.url, ...checked, jobs: run.jobs.map(({ name, conclusion }) => ({ name, conclusion })) };
      }
    }
    await sleep(Math.max(0, Math.min(12000, deadline - Date.now())));
  } while (Date.now() < deadline);
  throw Error('CI 等待超时，仍需核对 ' + waiting);
}

cli(import.meta.url, { ...watchOptions, pr: { type: 'string' }, head: { type: 'string' } }, watch);
