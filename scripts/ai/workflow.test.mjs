import { test } from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { affected, command } from './preflight.mjs';
import { bash, dependencies, inputKey, plan, reusable, schedule, summarize } from './verify.mjs';
import { validate } from './create-pr.mjs';
import { androidChecks } from './android-scope.mjs';
import { ciJobs } from './ci-fixture.mjs';
import { offlineGradle } from '../native-release/ci-gradle.mjs';
import { builds, checkRun, exempt, inspect, jobs, mandatory, scope, watch } from './watch-ci.mjs';

const all = ['frontend', 'admin', 'backend', 'android-native'];

test('用户可见日志、共享字段和跨模块影响扩大检查范围', () => {
  assert.deepEqual(affected(['README.md']), []);
  assert.deepEqual(affected(['CHANGELOG.md']), ['frontend']);
  assert.deepEqual(affected(['admin/src/App.vue']), ['admin']);
  assert.deepEqual(affected(['backend/pom.xml']), ['backend']);
  assert.deepEqual(affected(['android-native/app/build.gradle.kts']), ['android-native']);
  assert.deepEqual(affected(['android-native/CHANGELOG.md']), ['android-native']);
  assert.deepEqual(affected(['android-native/app/src/Main.kt', 'backend/src/Api.java']), all);
  assert.deepEqual(affected(['frontend/src/utils/food-fields.ts']), ['frontend', 'admin']);
  for (const files of [['frontend/x', 'backend/y'], ['.github/workflows/ci.yml'],
    ['.agents/skills/wrap-up/SKILL.md'], ['scripts/ai/verify.mjs']]) assert.deepEqual(affected(files), all);
  assert.deepEqual(affected(['README.md'], true), all);
  assert.deepEqual(affected(['docs/rfc/0010.md', 'README.md']), []);
  for (const path of ['src/utils/diagnostics.ts', 'src/uni.scss', 'src/static/favicon.svg', 'src/assets/fonts/a.ttf']) {
    assert.deepEqual(affected(['frontend/' + path]), ['frontend', 'admin']);
  }
  for (const file of ['frontend/nginx.conf', 'scripts/native-release/sign/README.md', 'unknown/file.md']) {
    assert.deepEqual(affected([file]), all);
  }
  assert.deepEqual(affected(['backend/src/main/resources/agent/agent-api.md']), ['backend']);
});

test('验证覆盖仓库守卫和各工程，工作流名称与 CI 同步', () => {
  const yaml = fs.readFileSync(new URL('../../.github/workflows/ci.yml', import.meta.url), 'utf8');
  assert.deepEqual([...yaml.matchAll(/^    name: (.+)$/gm)].map(m => m[1]).sort(), [...jobs].sort());
  const groups = plan({ baseSha: 'abc', modules: all }, 'bash');
  const names = groups.flat().map(s => s.name);
  assert.ok(groups.flat().some(s => s.argv.includes('--diff-base') && s.argv.includes('abc')));
  assert.ok(groups.flat().some(s => s.argv.includes('--strict')));
  for (const [, name] of yaml.matchAll(/run: bash scripts\/check-([\w-]+)\.sh/g)) assert.ok(names.includes(name));
  assert.deepEqual(names.filter(n => n.startsWith('frontend/')), ['frontend/ci', 'frontend/typecheck',
    'frontend/test:photo', 'frontend/build:h5']);
  assert.ok(names.includes('backend/test') && names.includes('admin/build'));
  const native = groups.flat().filter(s => s.cwd === 'android-native');
  assert.equal(native.length, 1);
  const tasks = [':app:testDebugUnitTest', ':app:lintDebug', ':app:assembleDebug'];
  const wrapper = process.platform === 'win32' ? ['cmd.exe', '/d', '/c', 'gradlew.bat'] : ['./gradlew'];
  assert.deepEqual(native[0].argv, [...wrapper, ...tasks]);
  assert.ok(yaml.includes('working-directory: android-native'));
  assert.ok(yaml.includes('run: ./gradlew --no-daemon ' + tasks.join(' ')));
  assert.equal(dependencies(['android-native']), null);
});

test('双层代理按完整差异执行，拉取或探针失败时阻断 CI', t => {
  const yaml = fs.readFileSync(new URL('../../.github/workflows/ci.yml', import.meta.url), 'utf8');
  assert.ok(yaml.includes('run: bash scripts/ci-log-proxy.sh "$BASE_SHA"'));
  const script = fileURLToPath(new URL('../ci-log-proxy.sh', import.meta.url)).replaceAll('\\', '/');
  const cwd = fs.mkdtempSync(path.join(os.tmpdir(), 'fit-proxy-'));
  t.after(() => fs.rmSync(cwd, { recursive: true, force: true }));
  const git = (...args) => command('git', args, { cwd });
  git('init', '-q', '-b', 'topic');
  git('config', 'user.name', 'Test');
  git('config', 'user.email', 'test@example.invalid');
  function commit(file) {
    const full = path.join(cwd, file);
    fs.mkdirSync(path.dirname(full), { recursive: true });
    fs.appendFileSync(full, 'changed\n');
    git('add', '--', file);
    git('commit', '-qm', 'fixture');
    return git('rev-parse', 'HEAD');
  }
  // 只替换外部命令，真实执行脚本中的 Git 比较和失败传递。
  const run = (base, fail = '') => command(bash(), ['-c', `
    docker() { echo "docker $*"; if [[ "$2" == "$FAIL" ]]; then return 8; fi; }
    python3() { echo "python3 $*"; if [[ "$FAIL" == probe ]]; then return 9; fi; }
    source "$1" "$2"
  `, 'test', script, base], { cwd, env: { ...process.env, FAIL: fail } });
  const expected = 'docker pull python:3.12-slim\ndocker pull nginx:1.30-alpine\npython3 -B scripts/test-log-proxy.py';
  const first = commit('README.md');
  let base = commit('README.md');
  assert.doesNotMatch(run(first), /docker|python3/);
  for (const file of ['deploy/nginx/site.conf.example', 'frontend/nginx.conf', 'scripts/test-log-proxy.py',
    'scripts/ci-log-proxy.sh', '.github/workflows/ci.yml']) {
    commit(file);
    const tip = commit('README.md');
    assert.equal(run(base), expected);
    base = tip;
  }
  for (const unknown of ['', '0'.repeat(40), 'f'.repeat(40)]) assert.equal(run(unknown), expected);
  assert.throws(() => run(first, 'python:3.12-slim'), { status: 8 });
  assert.throws(() => run(first, 'nginx:1.30-alpine'), { status: 8 });
  assert.throws(() => run(first, 'probe'), { status: 9 });
});

test('摘要保留测试数量和去重后的警告，忽略测试标题中的提醒', () => {
  const result = summarize('✔ 措辞提醒\n提醒 配置\n[WARNING] 选项\n[WARNING] 选项\n# pass 10\n');
  assert.deepEqual(result, { tests: '# pass 10', warnings: ['提醒 配置', '[WARNING] 选项'], warningCount: 2 });
});

test('独立组最多四路并行，步骤按序，失败不再领取工作', async () => {
  const started = [];
  let active = 0, peak = 0;
  const results = await schedule([[1, 2], [3], [4], [5], [6]], async n => {
    peak = Math.max(peak, ++active);
    await Promise.resolve();
    active--;
    return n;
  });
  assert.equal(peak, 4);
  assert.ok(results.indexOf(2) > results.indexOf(1));
  await assert.rejects(schedule([[1, 2], [3], [4], [5], [6]], async n => {
    started.push(n);
    if (n === 1) throw Error('failed');
  }), /failed/);
  assert.deepEqual(started, [1, 3, 4, 5]);
});

test('基线、暂存树、会话、命令或依赖变化使记录失效，缺项和失败不复用', () => {
  const state = { branch: 'topic', baseSha: 'abc', tree: 'xyz', modules: [] };
  const groups = [[{ name: 'test' }]];
  const key = inputKey(state, 'one', groups);
  const record = { key, dependencies: 'deps', results: [{ name: 'test', code: 0 }] };
  assert.ok(reusable(record, key, groups, 'deps'));
  for (const patch of [{ baseSha: 'new' }, { tree: 'new' }, { branch: 'other' }]) {
    assert.notEqual(inputKey({ ...state, ...patch }, 'one', groups), key);
  }
  assert.notEqual(inputKey(state, 'two', groups), key);
  assert.notEqual(inputKey(state, 'one', []), key);
  assert.ok(!reusable(record, key, groups, 'other'));
  assert.ok(!reusable(record, key, groups, null));
  assert.ok(!reusable(record, key, [...groups, [{ name: 'more' }]], 'deps'));
  record.results[0].code = 1;
  assert.ok(!reusable(record, key, groups, 'deps'));
});

test('工作树实测：预检区分未跟踪和未暂存，提交前后复用，配置变化、独立审阅和失败均失效', t => {
  const cwd = fs.mkdtempSync(path.join(os.tmpdir(), 'fit-check-'));
  t.after(() => fs.rmSync(cwd, { recursive: true, force: true }));
  const env = { ...process.env };
  delete env.NODE_TEST_CONTEXT;
  const run = (name, ...args) => command(name, args, { cwd, env });
  const git = (...args) => run('git', ...args);
  const script = (name, ...args) => JSON.parse(run(process.execPath,
    fileURLToPath(new URL('./' + name + '.mjs', import.meta.url)), '--base', 'baseline', ...args));
  const verify = (...args) => script('verify', '--session', 'fixture', ...args);
  const write = (file, data) => fs.writeFileSync(path.join(cwd, file), data);
  git('init', '-q', '-b', 'topic');
  git('config', 'user.name', 'Test');
  git('config', 'user.email', 'test@example.invalid');
  git('config', 'core.autocrlf', 'false');
  fs.mkdirSync(path.join(cwd, 'scripts/ai'), { recursive: true });
  for (const group of plan({ modules: [], baseSha: 'unused' }, 'bash')) {
    for (const file of group.flatMap(s => s.argv).filter(s => s.startsWith('scripts/'))) write(file, '');
  }
  write('.gitignore', '.env\nnode_modules/\n');
  git('add', '.');
  git('commit', '-qm', 'fixture');
  git('branch', 'baseline');
  write('README.md', 'v1\n');
  assert.deepEqual(script('preflight').untracked, ['README.md']);
  git('add', 'README.md');
  write('README.md', 'v2\n');
  assert.deepEqual(script('preflight').unstaged, ['README.md']);
  assert.throws(() => verify(), /未暂存/);
  git('add', 'README.md');
  assert.equal(verify().recorded, true);
  git('commit', '-qm', 'docs: test');
  assert.equal(verify().reused, true);
  write('.env', 'VITE_MODE=test\n');
  assert.equal(verify().reused, false);
  assert.equal(verify('--fresh').recorded, false);
  assert.equal(verify().reused, false);
  write('scripts/check-doc-links.sh', 'exit 9\n');
  assert.throws(() => verify('--fresh'), /未暂存/);
  git('add', 'scripts/check-doc-links.sh');
  // 保持纯文档增量，避免在夹具中触发工程安装。
  git('commit', '-qm', 'fixture update');
  git('branch', '-f', 'baseline', 'HEAD');
  assert.throws(() => verify(), /doc-links 失败 \(9\)/);
  assert.throws(() => verify(), /doc-links 失败 \(9\)/);
  fs.mkdirSync(path.join(cwd, 'node_modules'));
  write('node_modules/dep', 'v1');
  const before = dependencies([cwd]);
  write('node_modules/dep', 'changed');
  assert.notEqual(dependencies([cwd]), before);
});

test('发 PR 必须绑定已核对的任务树、分支、基线及提交信息', () => {
  const state = { branch: 'topic', base: 'origin/master', tree: 'abc', staged: ['a'], baseUpToDate: true };
  const options = { tree: 'abc', message: 'docs: example' };
  validate(state, options);
  for (const patch of [{ branch: 'master' }, { branch: '' }, { baseUpToDate: false }, { tree: null },
    { base: 'origin/other' }, { tree: 'xyz' }]) assert.throws(() => validate({ ...state, ...patch }, options));
  assert.throws(() => validate(state, { tree: 'abc' }));
});

const head = 'a'.repeat(40);
const checks = jobs.map(name => ({ name, status: 'COMPLETED', conclusion: 'SUCCESS',
  workflowName: 'CI', detailsUrl: 'https://example.org/actions/runs/42/job/1' }));
const pr = { headRefOid: head, state: 'OPEN', statusCheckRollup: checks };
const run = { headSha: head, workflowName: 'CI', event: 'pull_request', status: 'completed',
  conclusion: 'success', jobs: ciJobs() };

test('CI 缺项、运行中、跳过、取消、失败、混合运行及过期提交都不能通过', () => {
  const inspectChecks = list => inspect({ ...pr, statusCheckRollup: list }, head);
  assert.deepEqual(inspectChecks([]).pending, jobs);
  assert.equal(inspectChecks(checks.slice(1)).pending.length, 1);
  const android = 'Android 原生 · 单测、Lint 与 Debug 构建';
  assert.deepEqual(inspectChecks(checks.filter(c => c.name !== android)).pending, [android]);
  assert.throws(() => checkRun({ ...run, jobs: run.jobs.filter(j => j.name !== android) }, head));
  assert.ok(inspectChecks([{ ...checks[0], status: 'IN_PROGRESS' }, ...checks.slice(1)]).pending);
  for (const conclusion of ['FAILURE', 'SKIPPED', 'CANCELLED']) {
    assert.throws(() => inspectChecks([{ ...checks[0], conclusion }, ...checks.slice(1)]));
  }
  assert.throws(() => inspectChecks([{ ...checks[0], detailsUrl: '/actions/runs/1' }, ...checks.slice(1)]));
  assert.throws(() => inspect(pr, 'other'));
  for (const patch of [{ headSha: 'other' }, { event: 'push' }, { jobs: [] }, { conclusion: 'failure' },
    { jobs: [...run.jobs, { status: 'completed', conclusion: 'skipped' }] }]) {
    assert.throws(() => checkRun({ ...run, ...patch }, head));
  }
});

test('等待结束再核对一次 PR，提交变化时停止', async () => {
  const input = { pr: '30', head };
  const responses = [pr, run, pr];
  assert.equal((await watch(input, () => responses.shift())).jobs.length, jobs.length);
  responses.push(pr, run, { ...pr, headRefOid: 'other' });
  await assert.rejects(watch(input, () => responses.shift()), /提交已变化/);
});

test('只在合并检出与 PR 父提交一致时缩小范围，跨目录移动计入旧路径', t => {
  const cwd = fs.mkdtempSync(path.join(os.tmpdir(), 'fit-ci-'));
  t.after(() => fs.rmSync(cwd, { recursive: true, force: true }));
  const git = (...args) => command('git', args, { cwd });
  const script = fileURLToPath(new URL('./ci-scope.mjs', import.meta.url));
  const output = path.join(cwd, 'output');
  git('init', '-q', '-b', 'base');
  git('config', 'user.name', 'Test');
  git('config', 'user.email', 'test@example.invalid');
  for (const dir of ['docs', 'backend']) fs.mkdirSync(path.join(cwd, dir));
  fs.writeFileSync(path.join(cwd, 'backend/API.md'), 'old');
  const src = 'android-native/app/src/main/java/com/fitapp/nativeapp/';
  const theme = src + 'ui/theme/FitTheme.kt', login = src + 'auth/LoginViewModel.kt';
  function edit(file, body) {
    fs.mkdirSync(path.dirname(path.join(cwd, file)), { recursive: true });
    fs.writeFileSync(path.join(cwd, file), 'package com.fitapp.nativeapp\n' + body);
  }
  edit(theme, 'val color = 1');
  edit(login, 'class LoginViewModel');
  git('add', '.');
  git('commit', '-qm', 'base');
  const base = git('rev-parse', 'HEAD');
  git('switch', '-qc', 'pr');
  function merge() {
    git('add', '--', 'docs', 'android-native');
    git('commit', '-qm', 'pr');
    const head = git('rev-parse', 'HEAD');
    git('switch', '-q', 'base');
    git('merge', '-q', '--no-ff', '-m', 'merge', 'pr');
    return { BASE_SHA: git('rev-parse', 'HEAD^1'), HEAD_SHA: head, GITHUB_SHA: git('rev-parse', 'HEAD') };
  }
  function read(vars) {
    fs.writeFileSync(output, '');
    command(process.execPath, [script], { cwd, env: { ...process.env, GITHUB_EVENT_NAME: 'pull_request',
      GITHUB_OUTPUT: output, ...vars } });
    return fs.readFileSync(output, 'utf8').trim().split(/\r?\n/).sort();
  }
  const native = ['android', 'android_tools', 'android_repair'];
  const expected = (...modules) => ['admin', ...native, 'backend', 'frontend'].sort().map(k => k + '=' + modules.includes(k));
  fs.writeFileSync(path.join(cwd, 'docs', '记录 含空格.md'), 'v1');
  const docs = merge();
  assert.deepEqual(read(docs), expected());
  for (const wrong of [{ GITHUB_EVENT_NAME: 'push' }, { GITHUB_SHA: base }, { BASE_SHA: docs.HEAD_SHA },
    { HEAD_SHA: base }, { BASE_SHA: '0'.repeat(40) }, { BASE_SHA: '' }]) {
    assert.deepEqual(read({ ...docs, ...wrong }), expected('admin', ...native, 'backend', 'frontend'));
  }
  git('switch', '-q', 'pr');
  git('mv', 'backend/API.md', 'docs/API.md');
  assert.deepEqual(read(merge()), expected('backend'));
  git('switch', '-q', 'pr');
  edit(theme, 'val color = 2');
  const ui = merge();
  assert.deepEqual(read(ui), expected('android'));
  assert.deepEqual(read({ ...ui, GITHUB_EVENT_NAME: 'push' }), expected('admin', ...native, 'backend', 'frontend'));
  git('switch', '-q', 'pr');
  edit(theme, 'val color = 3');
  edit(login, 'class LoginViewModel()');
  assert.deepEqual(read(merge()), expected('android', 'android_tools'));
  git('switch', '-q', 'pr');
  edit(theme, 'fun show(app: FitApp) = app.get("/account")');
  assert.deepEqual(read(merge()), expected('android', 'android_tools'));
  git('switch', '-q', 'pr');
  edit(theme, 'val color = 1');
  assert.deepEqual(read(merge()), expected('android', 'android_tools'));
  git('switch', '-q', 'pr');
  edit(theme, 'fun check(app: FitApplication) = app.https()?.close()');
  assert.deepEqual(read(merge()), expected(...native));
  git('switch', '-q', 'pr');
  edit(theme, 'val color = 2');
  assert.deepEqual(read(merge()), expected(...native));
  git('switch', '-q', 'pr');
  edit(theme, 'fun onClick(app: FitApp) = app.updates');
  assert.deepEqual(read(merge()), expected(...native));
  git('switch', '-q', 'pr');
  edit(theme, 'val color = 4');
  assert.deepEqual(read(merge()), expected(...native));
  git('switch', '-q', 'pr');
  git('mv', theme, 'docs/previous.md');
  assert.deepEqual(read(merge()), expected(...native));
});

test('只有托管运行器上对应的演练任务复用 Gradle，离线与缓存限制保持不变', () => {
  const common = ['--no-build-cache', '--no-configuration-cache', '--max-workers=2'];
  for (const job of ['android-repair', 'android-tools']) {
    const repair = limit => job === 'android-repair' ? [
      '-Pkotlin.compiler.execution.strategy=in-process',
      `-Dorg.gradle.jvmargs=-Xmx1900m -XX:MaxMetaspaceSize=${limit}m -Dfile.encoding=UTF-8`,
    ] : [];
    const local = ['--offline', '--no-daemon', ...common, ...repair(640)];
    const env = { GITHUB_ACTIONS: 'true', RUNNER_ENVIRONMENT: 'github-hosted',
      GITHUB_JOB: job, RUNNER_TEMP: os.tmpdir() };
    assert.deepEqual(offlineGradle(job, env), ['--offline', '--daemon', '-Dorg.gradle.daemon.idletimeout=120000',
      '-Dorg.gradle.daemon.registry.base=' + path.join(os.tmpdir(), job), ...common, ...repair(1536)]);
    assert.deepEqual(offlineGradle(job, {}), local);
    for (const change of [{ GITHUB_ACTIONS: 'false' }, { RUNNER_ENVIRONMENT: 'self-hosted' },
      { GITHUB_JOB: 'android-client' }, { RUNNER_TEMP: undefined }, { RUNNER_TEMP: 'relative' }]) {
      assert.deepEqual(offlineGradle(job, { ...env, ...change }), local);
    }
  }
});

test('Debug 单测只在客户端执行，两版先构建再离线互通，三版预热后在同一目录切回原标识', () => {
  const yaml = fs.readFileSync(new URL('../../.github/workflows/ci.yml', import.meta.url), 'utf8').replaceAll('\r\n', '\n');
  const job = name => yaml.split('\n  android-' + name + ':\n')[1].split(/\n  [\w-]+:/)[0];
  assert.match(job('client'), /:app:testDebugUnitTest/);
  assert.equal(yaml.match(/:app:testDebugUnitTest/g).length, 1);
  const commands = name => job(name).split('\n').map(line => line.trim().replace(/^run: /, ''))
    .filter(line => /^(node |\.\/gradlew )/.test(line));
  assert.deepEqual(commands('tools'), [
    'node --test scripts/native-release/{build,control,device,repair,sign,single}/*.test.mjs',
    'node scripts/native-release/drill.mjs --build',
    'node --test scripts/native-release/https/*.test.mjs',
    'node scripts/native-release/https/gradle.mjs',
    'node scripts/native-release/https/network.mjs',
  ]);
  assert.deepEqual(commands('repair'), [
    './gradlew --no-daemon -PfitApi=https://updates.test.invalid/api :app:testReleaseUnitTest :app:assembleRelease',
    'node scripts/native-release/repair/drill.mjs --build --https',
    'node scripts/native-release/repair/drill.mjs --build',
  ]);
});

test('六个构建任务逐项执行或按范围免跑，原生三组须并行且在同一汇总任务收齐', () => {
  const yaml = fs.readFileSync(new URL('../../.github/workflows/ci.yml', import.meta.url), 'utf8').replaceAll('\r\n', '\n');
  assert.match(yaml, /needs: \[android-client, android-tools, android-repair\]/);
  for (const [name, [module, ...steps]] of Object.entries(builds)) {
    const body = yaml.split('    name: ' + name)[1].split(/\n  [\w-]+:/)[0];
    assert.ok(body.includes('    needs: scope'));
    assert.ok(yaml.includes(module + ': ${{ steps.plan.outputs.' + module + ' }}'));
    assert.ok(yaml.includes('- name: 免构建 ' + module + '\n        if: steps.plan.outputs.' + module + " == 'false'"));
    assert.equal(body.match(/if: needs\.scope\.outputs\.[\w_]+ != 'false'/g)?.length,
      body.match(/^      - (?:name|uses):/gm).length - 1);
    assert.ok(body.includes('- name: ' + exempt + '\n        if: needs.scope.outputs.' + module + " == 'false'"));
    for (const task of steps) {
      assert.ok(body.includes('- name: ' + task + '\n        if: needs.scope.outputs.' + module + " != 'false'"));
    }
  }
  const omitted = ['frontend', 'admin', 'android', 'android_tools', 'android_repair', 'backend'];
  const docs = { ...run, jobs: ciJobs(omitted) };
  assert.equal(checkRun(docs, head), true);
  assert.throws(() => checkRun({ ...docs, event: 'push' }, head, 'push'));
  assert.equal(checkRun({ ...run, jobs: ciJobs(['android', 'android_tools', 'android_repair', 'backend']) }, head), true);
  for (const name of Object.keys(builds)) {
    for (const task of builds[name].slice(1)) {
      const partial = ciJobs();
      partial.find(j => j.name === name).steps.find(s => s.name === task).conclusion = 'skipped';
      assert.throws(() => checkRun({ ...run, jobs: partial }, head));
    }
    const mismatch = ciJobs(omitted);
    mismatch.find(j => j.name === name).steps.shift();
    assert.throws(() => checkRun({ ...run, jobs: mismatch }, head));
  }
  const bad = ciJobs(omitted);
  bad.find(j => j.name === scope).steps.pop();
  assert.throws(() => checkRun({ ...run, jobs: bad }, head));
});

test('已核对的界面与登录代码分流，未知、安装保护、变体和构建输入保留三组', () => {
  const src = 'android-native/app/src/';
  const main = 'main/java/com/fitapp/nativeapp/';
  function plan(names, regularEdit = true, content) {
    const changes = names.map(name => ({ path: src + name, regularEdit, before: src + name, after: src + name }));
    return androidChecks(changes, () => content ?? 'package com.fitapp.nativeapp\nval example = 1');
  }
  const ui = main + 'ui/theme/FitTheme.kt', auth = main + 'auth/LoginViewModel.kt';
  const full = ['android', 'android_tools', 'android_repair'];
  assert.deepEqual(plan([ui, main + 'training/WorkoutMotion.kt', main + 'ui/components/Trend.kt']), ['android']);
  assert.deepEqual(plan([auth, ui, main + 'core/Protocol.kt']), full.slice(0, 2));
  assert.deepEqual(plan([ui], false), full);
  assert.deepEqual(plan([ui], true, 'package com.fitapp.nativeapp\nfun show() = app.login()'), full.slice(0, 2));
  for (const marker of ['BuildConfig.NATIVE_UPDATES_ENABLED', 'app.installGuard', 'TrackBusinessDialog()', 'a.update.X']) {
    assert.deepEqual(plan([ui], true, 'package com.fitapp.nativeapp\n' + marker), full);
  }
  for (const name of ['ui/components/Common.kt', 'life/Settings.kt', 'life/Draft.kt', 'life/Trash.kt',
    'training/WorkoutStore.kt', 'core/media/Uploads.kt', 'food/CountingPage.kt', 'core/Transport.kt', 'FitApp.kt',
    'MainActivity.kt', 'ui/theme/NewTheme.kt', 'update/UpdateNetwork.kt']) {
    assert.deepEqual(plan([ui, main + name]), full);
  }
  for (const name of ['main/AndroidManifest.xml', 'main/res/xml/backup_rules.xml', 'updateTest/AndroidManifest.xml',
    'testUpdateTest/java/com/fitapp/nativeapp/update/RepairInterop.kt', '../../app/build.gradle.kts']) {
    assert.deepEqual(plan([auth, name]), full);
  }
});

test('界面文件新增或移除共享连接、登录和业务请求都要扩大范围', () => {
  const path = 'android-native/app/src/main/java/com/fitapp/nativeapp/home/Dashboard.kt';
  const code = body => 'package com.fitapp.nativeapp\n' + body;
  function both(body, expected) {
    for (const [before, after] of [['', body], [body, '']]) {
      const checks = androidChecks([{ path, regularEdit: true, before, after }], code);
      assert.deepEqual(checks, expected, body);
    }
  }
  for (const body of ['(app.context.applicationContext as FitApplication).https()?.close()',
    'fun stop() = https ()?.close()', 'val policy = FitApplication::https', 'installedHttps()']) {
    both(body, ['android', 'android_tools', 'android_repair']);
  }
  for (const body of ['fun auth(vm: LoginViewModel) = vm.submit(app, password)', 'vm.submit(app, password)',
    'app.get("/account")', 'app.post(path, body)', 'app.put(path)', 'app.delete(path)', 'app.picture(path)',
    'app.text(path)', 'app.request(method, path)', 'app.refreshFromPull()', 'val get = FitApp::get',
    'suspend fun read(client: FitApp) = client.get(path)']) {
    both(body, ['android', 'android_tools']);
  }
  both('val count get() = items.size', ['android']);
});

test('样式 XML 仅允许既有主题颜色的字面量替换，不能夹带资源或模式修改', () => {
  const change = { path: 'android-native/app/src/main/res/values/style.xml', regularEdit: true,
    before: '<item name="android:windowBackground">#123ABC</item>',
    after: '<item name="android:windowBackground">#12345678</item>' };
  const choose = c => androidChecks([c], value => value);
  assert.deepEqual(choose(change), ['android']);
  for (const patch of [{ regularEdit: false }, { after: change.after + '<string name="other">x</string>' },
    { after: change.after.replace('windowBackground', 'different') }, { after: '#123' }]) {
    assert.equal(choose({ ...change, ...patch }).length, 3);
  }
});

test('仅四种原生组合合法，主干只接受全量；报告区分工程免跑与专项免跑', async () => {
  const native = ['android', 'android_tools', 'android_repair'];
  for (let mask = 0; mask < 8; mask++) {
    const omit = native.filter((key, i) => mask & (1 << i));
    const current = { ...run, jobs: ciJobs(omit) };
    if (mask) assert.throws(() => checkRun({ ...current, event: 'push' }, head, 'push'));
    if (![0, 4, 6, 7].includes(mask)) {
      assert.throws(() => checkRun(current, head));
      continue;
    }
    const responses = [pr, current, pr];
    const result = await watch({ pr: '30', head }, () => responses.shift());
    assert.deepEqual(result.androidChecks, native.filter(k => !omit.includes(k)));
    assert.deepEqual(result.exemptModules, mask === 7 ? ['android'] : []);
  }
  const invalid = ciJobs(['android_tools', 'android_repair']);
  invalid.find(job => job.name === scope).steps.find(s => s.name === '免构建 android_tools').conclusion = 'skipped';
  assert.throws(() => checkRun({ ...run, jobs: invalid }, head));
});

test('文档守卫和原生汇总必须有成功步骤，任务成功不能替代执行记录', () => {
  for (const [name, steps] of Object.entries(mandatory)) {
    for (const step of steps) {
      const partial = ciJobs();
      partial.find(j => j.name === name).steps.find(s => s.name === step).conclusion = 'skipped';
      assert.throws(() => checkRun({ ...run, jobs: partial }, head), /缺少必跑步骤/);
    }
  }
});
