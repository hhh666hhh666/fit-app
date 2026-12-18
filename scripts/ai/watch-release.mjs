import { setTimeout as sleep } from 'node:timers/promises';
import { cli } from './preflight.mjs';
import { checkRun } from './watch-ci.mjs';
import { gh, readRemote, remoteRefs, sha, text, versionOf } from './release-lib.mjs';

export const releaseJobs = ['版本 · tag 与两处对齐', '迁移 · 临时库重放', '镜像 · 构建并推送', '部署 · SSH 到服务器'];
const stages = ['跑 scripts/check-version.sh', '按顺序重放迁移脚本', '构建并推后端镜像',
  '构建并推前端镜像', '送 compose 与脚本', '执行部署'];

// gh 有时把整个任务的步骤都标成 UNKNOWN STEP。只用目标命令所在分组的输出，
// 不把命令回显、其他任务或后续清理步骤中的文字当作验收证据。
function evidenceSteps(log, version) {
  const rows = [];
  for (const line of log.split(/\r?\n/)) {
    const fields = /^\uFEFF?([^\t]+)\t([^\t]+)\t(.*)$/.exec(line);
    if (!fields || fields[1] !== releaseJobs[3]) continue;
    const text = fields[3].replace(/^\uFEFF?(?:\d{4}-\d\d-\d\dT[\d:.]+Z )?/, '');
    rows.push({ step: fields[2], text });
  }

  const deploy = '执行部署', restore = '验证备份可恢复';
  const groups = [];
  for (const row of rows) {
    if (row.text.startsWith('##[group]')) groups.push([]);
    groups.at(-1)?.push(row);
  }
  if (!groups.length) {
    const named = name => rows.filter(row => row.step === name).map(row => row.text);
    return [named(deploy), named(restore)];
  }

  const command = `"bash /srv/fit-app/compose/scripts/server-deploy.sh '${version}'"`;
  const outputs = [];
  for (const group of groups) {
    const header = group[0].text;
    const end = group.findIndex(row => row.text === '##[endgroup]');
    let step;
    if (header.startsWith('##[group]Run ssh ')) {
      // 命令续行可能带原始 ANSI 颜色码或 gh 转义后的 ^[[。
      const matches = group.slice(1, end).some(({ text }) =>
        [command, command + ' | tee "$RUNNER_TEMP/fit-deploy.log"'].includes(text.replace(/(?:\^\[|\x1b)\[[\d;]*m/g, '').trim()));
      if (!matches) continue;
      step = deploy;
    } else if (header.startsWith('##[group]Run bash scripts/ci-verify-restore.sh ')) {
      step = restore;
    } else continue;
    if (end < 0 || step !== [deploy, restore][outputs.length] ||
        group.some(row => row.step !== step && row.step !== 'UNKNOWN STEP')) {
      throw Error('部署与恢复演练步骤重复、顺序异常或名称不匹配');
    }
    outputs.push(group.slice(end + 1).map(row => row.text));
  }
  if (outputs.length !== 2) throw Error('无法定位本次部署与恢复演练的完整日志分组');
  return outputs;
}

// continue-on-error 可能把演练失败的步骤也标为 success。仅认本次部署任务的实际输出。
export function restoreEvidence(log, version) {
  const [deployed, restored] = evidenceSteps(log, version);
  const dumps = deployed.map(s => s.match(/^部署前备份完成：\/srv\/fit-app\/backups\/db\/(fit_app-\d{8}-\d{6}\.sql\.gz)$/)?.[1]).filter(Boolean);
  if (dumps.length !== 1 || !deployed.includes(`已上线：${version}（范围：all）`)) {
    throw Error('缺少唯一的部署前备份或整套上线证据');
  }
  const objects = restored.filter(s => s.startsWith('==> 演练对象：'));
  const tables = restored.find(s => /^✅ 表数量一致：[1-9]\d* 张$/.test(s));
  if (restored.some(s => /跳过恢复演练|演练未通过|已跳过恢复演练/.test(s)) ||
      objects.length !== 1 || !objects[0].startsWith('==> 演练对象：/srv/fit-app/backups/db/' + dumps[0] + '（') ||
      !tables || !restored.includes('✅ 恢复演练通过：这份备份可以恢复成可用的库')) {
    throw Error('已部署，恢复演练失败、跳过或备份不匹配，需单独核验，禁止重复发版');
  }
  return { backup: dumps[0], tables: Number(tables.match(/\d+/)[0]), restored: true };
}

export function checkRelease(run, head, tag) {
  if (run.headSha !== head || run.headBranch !== tag || run.event !== 'push' || run.workflowName !== 'Release') {
    throw Error('发布流水线、标签或提交不匹配');
  }
  if (run.status !== 'completed') return false;
  const failed = run.jobs.filter(j => j.status !== 'completed' || j.conclusion !== 'success');
  const steps = run.jobs.flatMap(j => j.steps ?? []);
  if (run.conclusion !== 'success' || failed.length || releaseJobs.some(n => !run.jobs.some(j => j.name === n)) ||
      stages.some(n => !steps.some(s => s.name === n && s.conclusion === 'success'))) {
    throw Error(`发布任务缺失或未通过 ${failed.map(j => j.name).join(', ')} ${run.url}`);
  }
  const deploy = run.jobs.find(j => j.name === releaseJobs[3]);
  if (!deploy.steps?.some(s => s.name === '验证备份可恢复' && s.conclusion === 'success')) {
    throw Error('已部署，未确认恢复演练通过 ' + run.url);
  }
  return deploy;
}

export async function watchPush({ head, tag, timeout = '4800' }, query = gh) {
  sha(head);
  if (!/^[1-9]\d{0,4}$/.test(timeout)) throw Error('超时应为正整数秒');
  const branch = tag ? 'v' + versionOf(tag) : 'master';
  const workflow = tag ? 'release.yml' : 'ci.yml';
  const deadline = Date.now() + Number(timeout) * 1000;
  let last = '', id;
  do {
    if (!id) {
      const runs = await readRemote('工作流列表', () => JSON.parse(query('run', 'list', '--workflow', workflow,
        '--event', 'push', '--branch', branch, '--commit', head, '--json', 'databaseId', '--limit', '2')));
      if (runs.length > 1) throw Error('同一提交匹配多次推送，请人工核对运行记录');
      id = runs[0]?.databaseId;
    }
    let interval = 5;
    if (id) {
      const run = await readRemote('任务状态', () => JSON.parse(query('run', 'view', String(id), '--json',
        'headSha,headBranch,event,workflowName,status,conclusion,jobs,url,attempt')));
      if (run.headBranch !== branch || run.headSha !== head || run.event !== 'push') throw Error('运行对象已变化');
      const current = run.jobs.find(j => j.status === 'in_progress');
      const step = current?.steps?.find(s => s.status === 'in_progress')?.name;
      const stage = [current?.name, step].filter(Boolean).join(' / ') || run.status;
      if (stage !== last) console.error(`${run.url} ${stage}`);
      last = stage;
      if (run.status === 'completed') {
        const result = { head, branch, url: run.url, jobs: run.jobs.map(j => j.name) };
        if (!tag) {
          checkRun(run, head, 'push');
          return result;
        }
        const deploy = checkRelease(run, head, branch);
        const log = await readRemote('部署与演练证据', () =>
          query('run', 'view', '--job', String(deploy.databaseId), '--log'));
        return { ...result, ...restoreEvidence(log, versionOf(tag)) };
      }
      interval = current?.name === releaseJobs[2] ? 30 : current?.name === releaseJobs[3] ? 20 : 12;
    }
    await sleep(Math.min(interval * 1000, Math.max(0, deadline - Date.now())));
  } while (Date.now() < deadline);
  throw Error(`等待 ${workflow} 超时，运行号 ${id || '尚未分配'}，请核对远端状态再继续`);
}

export async function watchRelease({ tag, head, timeout }) {
  const version = versionOf(tag);
  const assertTag = () => {
    if (remoteRefs().tags[version] !== sha(head)) throw Error('远端标签与指定提交不一致');
  };
  assertTag();
  const result = await watchPush({ tag: 'v' + version, head, timeout });
  assertTag();
  return result;
}

cli(import.meta.url, { tag: text, head: text, timeout: text }, watchRelease);
