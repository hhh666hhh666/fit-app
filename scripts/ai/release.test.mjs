import { test } from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { createHash } from 'node:crypto';
import { git } from './preflight.mjs';
import { compare, parseRefs, versionOf } from './release-lib.mjs';
import { impact, pendingNotes, checkBackupScripts } from './release-preflight.mjs';
import { checkVersion, prepare, releaseState } from './prepare-release.mjs';
import { assertCheckout, pushTag, release } from './release.mjs';
import { jobs } from './watch-ci.mjs';
import { checkRelease, releaseJobs, restoreEvidence, watchPush } from './watch-release.mjs';
import { hostStatus, publicStatus } from './verify-release.mjs';

const head = 'a'.repeat(40), tag = 'v1.2.3', version = '1.2.3';
const backup = 'fit_app-20261215-000000.sql.gz';
const evidence = [
  ['执行部署', '部署前备份完成：/srv/fit-app/backups/db/' + backup],
  ['执行部署', '已上线：1.2.3（范围：all）'],
  ['验证备份可恢复', '==> 演练对象：/srv/fit-app/backups/db/' + backup + '（1M）'],
  ['验证备份可恢复', '✅ 表数量一致：34 张'],
  ['验证备份可恢复', '✅ 恢复演练通过：这份备份可以恢复成可用的库'],
];
const job = '部署 · SSH 到服务器';
const row = (step, text) => job + '\t' + step + '\t\uFEFF2026-12-15T13:28:19.3931914Z ' + text;
const log = evidence.map(([step, text]) => row(step, text)).join('\n');
const deployHeader = ['##[group]Run ssh "user@host" \\',
  '^[[36;1m  "bash /srv/fit-app/compose/scripts/server-deploy.sh \'1.2.3\'"^[[0m', '##[endgroup]'];
const restoreHeader = ['##[group]Run bash scripts/ci-verify-restore.sh "user@host"', '##[endgroup]'];
const cleanup = ['##[group]Run rm -f key', '##[endgroup]'];
const [dump, online, object, count, passed] = evidence.map(([, text]) => text);
const unknown = (...lines) => lines.map(text => row('UNKNOWN STEP', text)).join('\r\n');
const grouped = unknown(...deployHeader, dump, online, ...restoreHeader, object, count, passed, ...cleanup);
const steps = [['跑 scripts/check-version.sh'], ['按顺序重放迁移脚本'],
  ['构建并推后端镜像', '构建并推前端镜像'], ['送 compose 与脚本', '执行部署', '验证备份可恢复']];
const run = { status: 'completed', conclusion: 'success', event: 'push', workflowName: 'Release',
  headBranch: tag, headSha: head, url: 'fixture', jobs: releaseJobs.map((name, i) => ({
    name, databaseId: i + 1, status: 'completed', conclusion: 'success',
    steps: steps[i].map(name => ({ name, conclusion: 'success' })),
  })) };

test('数字版本比较、附注标签解引用、无发布内容及破坏兼容的提示', () => {
  const refs = parseRefs(`${head}\trefs/heads/master\n${head}\trefs/tags/v1.9.0\n${'b'.repeat(40)}\trefs/tags/v1.10.0\n${head}\trefs/tags/v1.10.0^{}`);
  assert.equal(refs.latest, '1.10.0');
  assert.equal(refs.tags[refs.latest], head);
  for (const bad of ['0.1', '01.2.3', '1.2.3-rc', '1.2.3 x', '--help']) assert.throws(() => versionOf(bad));
  assert.ok(compare('v1.10.0', '1.9.9') > 0);
  const notes = pendingNotes('## [未发布]\r\n### Added\r\n- 新功能\r\n## [1.2.3]\r\n- 旧功能');
  const result = impact(version, ['android-shell/x', 'backend/src/main/resources/db/migration/V1.sql'], [], notes);
  assert.equal(result.suggested, '1.3.0');
  assert.ok(result.androidShell && result.backend && result.migrations.length === 1);
  assert.equal(impact(version, [], ['docs: 更新'], '').suggested, null);
  assert.equal(impact(version, [], ['feat!: 变更'], notes).suggested, null);
  assert.equal(impact(version, [], ['fix: 修复'], '- 修复').suggested, '1.2.4');
});

test('自动续期绑定的备份脚本变更不能静默部署', () => {
  const host = { retention: 'auto', scripts: { 'backup-mysql': createHash('sha256').update('ok').digest('hex') } };
  checkBackupScripts(host, head, () => 'ok');
  assert.throws(() => checkBackupScripts(host, head, () => 'change'), /重新授权/);
});

test('部署成功也须证明相同备份已恢复，拒绝跳过、错对象及缺表证据', () => {
  assert.deepEqual(restoreEvidence(log, version), { backup, tables: 34, restored: true });
  for (const broken of [log.replace(backup, 'fit_app-20261215-111111.sql.gz'), log.replace('34 张', '0 张'),
    log.replace('恢复演练通过', '跳过恢复演练'), log.replace('范围：all', '范围：web'), log + '\n' + log]) {
    assert.throws(() => restoreEvidence(broken, version));
  }
});

test('步骤名缺失时按目标版本和执行分组分别识别部署与演练', () => {
  for (const sample of [grouped, grouped.replaceAll('^[[', '\x1b['),
    unknown(...cleanup, dump, ...deployHeader, dump, online, ...restoreHeader, object, count, passed, ...cleanup, count)]) {
    assert.deepEqual(restoreEvidence(sample, version), { backup, tables: 34, restored: true });
  }
});

test('拒绝跨步骤、跨任务、重复、截断及错版本的日志证据', () => {
  for (const bad of [unknown(dump, online, object, count, passed),
    grouped.replace('UNKNOWN STEP', '清理私钥'), grouped.replaceAll(job, '其他任务'), grouped.replace("'1.2.3'", "'1.2.4'"),
    grouped.replace('##[endgroup]', '缺失'), grouped.replace('Run ssh ', 'Run echo '),
    grouped.replace('ci-verify-restore.sh', 'other.sh'), grouped.replace(backup, 'fit_app-20261215-111111.sql.gz'),
    grouped.replace(passed, '恢复演练未通过'), grouped.replace(count, count + '\t额外内容'),
    unknown(...deployHeader, dump, online, ...restoreHeader, object, count, ...cleanup, passed),
    unknown(...deployHeader, dump, ...cleanup, online, ...restoreHeader, object, count, passed),
    unknown(...deployHeader, dump, online, ...restoreHeader, object, count, passed, '已跳过恢复演练'),
    unknown(...deployHeader, dump, online, ...restoreHeader, object, ...restoreHeader, count, passed),
    unknown(...restoreHeader, object, count, passed, ...deployHeader, dump, online),
    grouped + '\n' + grouped]) assert.throws(() => restoreEvidence(bad, version));
});

test('监控绑定标签、提交、事件和全部步骤，主线 CI 按 push 核验', async () => {
  const yaml = fs.readFileSync(new URL('../../.github/workflows/release.yml', import.meta.url), 'utf8');
  assert.deepEqual([...yaml.matchAll(/^    name: (.+)$/gm)].map(m => m[1]), releaseJobs);
  for (const step of steps.flat()) assert.ok(yaml.includes('name: ' + step));
  for (const patch of [{ headSha: 'other' }, { headBranch: 'v1.2.4' }, { event: 'pull_request' },
    { jobs: run.jobs.slice(1) }, { conclusion: 'cancelled' }]) {
    assert.throws(() => checkRelease({ ...run, ...patch }, head, tag));
  }
  const noSteps = structuredClone(run);
  delete noSteps.jobs.at(-1).steps;
  assert.throws(() => checkRelease(noSteps, head, tag), /发布任务缺失/);
  const skipped = structuredClone(run);
  skipped.jobs.at(-1).steps.at(-1).conclusion = 'skipped';
  assert.throws(() => checkRelease(skipped, head, tag));
  const outputs = ['[{"databaseId":11}]', JSON.stringify(run), grouped];
  assert.ok((await watchPush({ tag, head }, () => outputs.shift())).restored);
  const ci = { ...run, workflowName: 'CI', headBranch: 'master',
    jobs: jobs.map(name => ({ name, status: 'completed', conclusion: 'success' })) };
  const query = (...args) => args[1] === 'list' ? '[{"databaseId":1}]' : JSON.stringify(ci);
  assert.equal((await watchPush({ head }, query)).jobs.length, 4);
  ci.jobs.pop();
  await assert.rejects(watchPush({ head }, query), /未完整通过/);
});

test('验证两端入口、同源更新清单、包摘要和主机返回，不访问真实服务', async () => {
  const zip = Buffer.concat([Buffer.from('PK\x03\x04index.htmlPK\x05\x06'), Buffer.alloc(18)]);
  const manifest = { version: '1.2.3-aaaaaaa', url: '/web/web-1.2.3-aaaaaaa.zip',
    sha256: createHash('sha256').update(zip).digest('hex') };
  const get = async url => {
    if (url.endsWith('/')) return '<script src="' + url + 'assets/index.js"></script>';
    if (url.endsWith('.js')) return '"1.2.3"';
    if (url.endsWith('.json')) return JSON.stringify(manifest);
    return zip;
  };
  assert.equal((await publicStatus(version, head, get)).android, manifest.version);
  manifest.sha256 = 'wrong';
  await assert.rejects(publicStatus(version, head, get), /SHA-256/);
  manifest.url = 'https://example.org/download';
  await assert.rejects(publicStatus(version, head, get), /路径/);
  await assert.rejects(hostStatus(backup, () => '{"healthy":true,"backup":"other"}'), /BACKUP/);
  await assert.rejects(hostStatus('../x'), /文件名/);
});

test('默认只读，远端已有标签时恢复绝不写入，停在主线 CI 失败处', async () => {
  const io = { plan: () => 'plan', refs: () => ({ tags: { [version]: head } }), accept: ({ head }) => head };
  assert.equal(await release({}, io), 'plan');
  assert.equal(await release({ resume: tag, apply: true }, io), head);
  await assert.rejects(release({ version, apply: true }, io), /标签已存在/);
  await assert.rejects(release({ verify: tag, apply: true }, io), /冲突/);
  const state = { head, branch: 'task', base: 'b'.repeat(40), committed: true };
  let writes = 0;
  const fail = { refs: () => ({ tags: {}, latest: '1.2.2', master: head }), state: () => state,
    guard: () => ({ flags: {}, master: head }), prepare: () => ({ verified: { tree: 'tree' } }),
    git: cmd => cmd === 'rev-parse' ? head : head + ' ' + state.base, assertCheckout() {},
    ci: () => { throw Error('CI failed'); }, pushTag: () => { writes++; } };
  await assert.rejects(release({ resume: version, apply: true }, fail), /CI failed/);
  assert.equal(writes, 0);
});

test('隔离仓库模拟版本准备、主线推送后中断、继续打标签和重复恢复', async t => {
  const cwd = process.cwd();
  const root = fs.mkdtempSync(path.join(os.tmpdir(), 'fit-release-'));
  t.after(() => { process.chdir(cwd); fs.rmSync(root, { recursive: true, force: true }); });
  process.chdir(root);
  git('init', '--bare', '-q', 'remote.git');
  fs.mkdirSync('task');
  process.chdir('task');
  git('init', '-q', '-b', 'topic');
  git('config', 'user.name', 'Test');
  git('config', 'user.email', 'test@example.invalid');
  git('config', 'core.autocrlf', 'false');
  git('remote', 'add', 'origin', path.join(root, 'remote.git'));
  for (const file of ['scripts/check-version.sh', 'frontend/src/utils/changelog.ts', 'docker-compose.prod.yml']) {
    fs.mkdirSync(path.dirname(file), { recursive: true });
    fs.copyFileSync(path.join(cwd, file), file);
  }
  fs.mkdirSync('backend');
  fs.writeFileSync('backend/pom.xml', '    <version>1.2.2-SNAPSHOT</version>\n');
  const pkg = { name: 'fixture', version: '1.2.2', type: 'module' };
  fs.writeFileSync('frontend/package.json', JSON.stringify(pkg, null, 2) + '\n');
  fs.writeFileSync('frontend/package-lock.json', JSON.stringify({ name: pkg.name, version: pkg.version,
    lockfileVersion: 3, requires: true, packages: { '': { name: pkg.name, version: pkg.version } } }, null, 2) + '\n');
  fs.writeFileSync('CHANGELOG.md', '## [未发布]\n\n### Fixed\n\n- 修复测试\n\n## [1.2.2] - 2026-01-01\n');
  git('add', '.');
  git('commit', '-qm', 'fixture');
  git('tag', 'v1.2.2');
  git('push', 'origin', 'HEAD:master', 'refs/tags/v1.2.2');
  const refs = () => parseRefs(git('ls-remote', 'origin'));
  const start = refs().master;
  const io = { refs, state: releaseState, git, checkVersion, assertCheckout, pushTag,
    guard: () => ({ flags: {}, master: refs().master }),
    prepare: (opts, state) => prepare(opts, state, () => ({ tree: git('write-tree'), results: [] })),
    ci: () => { throw Error('interrupted'); }, monitor: () => ({}), accept: ({ head }) => ({ head }) };
  const state = releaseState(version, false, refs());
  assert.equal((await prepare({ version }, state)).dryRun, true);
  assert.equal(git('status', '--porcelain'), '');
  fs.writeFileSync('other', 'unrelated');
  assert.throws(() => releaseState(version, true, refs()), /无关改动/);
  fs.unlinkSync('other');
  git('tag', tag);
  assert.throws(() => releaseState(version, true, refs()), /冲突的版本标签/);
  git('tag', '-d', tag);
  fs.writeFileSync('CHANGELOG.md', state.expected['CHANGELOG.md']);
  assert.equal(releaseState(version, true, refs()).date, state.date);
  await assert.rejects(release({ resume: tag, apply: true }, io), /interrupted/);
  const pushed = refs().master;
  assert.notEqual(pushed, start);
  assert.equal(refs().tags[version], undefined);
  assert.equal((await release({ resume: tag }, io)).pushed, true);
  io.ci = () => ({ ok: true });
  assert.equal((await release({ resume: tag, apply: true }, io)).head, pushed);
  assert.equal(refs().tags[version], pushed);
  assert.equal((await release({ resume: tag, apply: true }, io)).head, pushed);
  assert.equal(git('rev-list', '--count', 'HEAD'), '2');
  assert.equal(git('status', '--porcelain'), '');
});
