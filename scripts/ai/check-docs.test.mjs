import { test } from 'node:test';
import assert from 'node:assert/strict';
import { execFileSync, spawnSync } from 'node:child_process';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { checkRuleSizes, run } from './check-docs.mjs';
import { checkTodos } from './check-todo-archive.mjs';

const configFile = 'check-docs.config.json';
const config = JSON.parse(fs.readFileSync(new URL(configFile, import.meta.url), 'utf8'));
const limits = config.ruleByteLimits;

function fixture(t) {
  const root = fs.mkdtempSync(path.join(os.tmpdir(), 'fit-docs-'));
  t.after(() => fs.rmSync(root, { recursive: true, force: true }));
  function git(...args) {
    return execFileSync('git', args, { cwd: root, encoding: 'utf8', stdio: ['ignore', 'pipe', 'pipe'] });
  }
  function write(rel, text) {
    const file = path.join(root, rel);
    fs.mkdirSync(path.dirname(file), { recursive: true });
    fs.writeFileSync(file, text);
  }
  git('init', '-q');
  git('config', 'core.autocrlf', 'false');
  const scriptDir = path.join(root, 'scripts/ai');
  write('scripts/ai/' + configFile, JSON.stringify(config));
  git('add', '.');
  git('-c', 'user.name=Test', '-c', 'user.email=test@example.invalid', 'commit', '-qm', 'fixture');
  return { root, scriptDir, git, write };
}

const snapshot = (root, git) => ({
  status: git('status', '--porcelain=v1', '-uall'),
  staged: git('ls-files', '-s'),
  files: git('ls-files', '-co', '--exclude-standard', '-z').split('\0').filter(Boolean)
    .map(f => [f, fs.readFileSync(path.join(root, f))]),
});

function sizes(items, budget = limits) {
  const errors = [];
  const warnings = [];
  checkRuleSizes(Object.keys(items), { readText: file => items[file] }, budget, errors, warnings);
  return { errors, warnings };
}

test('四个入口分别判断，中文按 UTF-8 计量，只有严格超过阈值才升级', () => {
  const { warn, max } = limits.file;
  const { errors, warnings } = sizes({
    'AGENTS.md': 'a'.repeat(warn),
    'CODEX.md': '中' + 'a'.repeat(warn - 2),
    'CLAUDE.md': 'a'.repeat(max),
    'GEMINI.md': 'a'.repeat(max) + '\n',
    'README.md': 'a'.repeat(max + 1),
    'docs/AGENTS.md': 'a'.repeat(max + 1),
    '.agents/skills/demo/SKILL.md': 'a'.repeat(max + 1),
  });
  assert.equal(warnings.length, 2);
  assert.match(warnings[0], new RegExp('CODEX.md.*' + (warn + 1)));
  assert.match(warnings[1], /CLAUDE.md/);
  assert.equal(errors.length, 1);
  assert.match(errors[0], new RegExp('GEMINI.md.*' + (max + 1) + '.*' + max));
});

test('规则总量跨子目录独立计量，拆成多份小文件仍可超限', () => {
  const { warn, max } = limits.rulesTotal;
  for (const [bytes, expected] of [[warn, 'ok'], [warn + 1, 'warn'], [max, 'warn'], [max + 1, 'fail']]) {
    const files = { 'AGENTS.md': 'a'.repeat(limits.file.target) };
    for (let i = 0; i < 6; i++) {
      const n = Math.floor(bytes / 6) + (i < bytes % 6 ? 1 : 0);
      files['.agents/rules/子目录/' + i + '.md'] = 'x'.repeat(n);
    }
    const { warnings, errors } = sizes(files);
    assert.equal(errors.length, Number(expected === 'fail'));
    assert.equal(warnings.length, Number(expected === 'warn'));
    for (const message of [...warnings, ...errors]) {
      assert.ok(message.includes(String(bytes)));
      assert.match(message, /规则合计.*子目录\/0\.md.*子目录\/5\.md/);
      assert.ok(!message.includes('AGENTS.md'));
    }
  }
});

test('单份与总量可同时报错，配置异常不能静默跳过', () => {
  const files = { '.agents/rules/大文件.md': 'a'.repeat(limits.rulesTotal.max + 1) };
  assert.equal(sizes(files).errors.length, 2);
  assert.throws(() => sizes(files, { ...limits, file: { ...limits.file, warn: limits.file.max } }), /ruleByteLimits/);
});

test('工作区和暂存区独立读取文件及配置，归一化 BOM、CRLF、CR 并保留末尾空白', t => {
  const { root, scriptDir, git, write } = fixture(t);
  const file = '.agents/rules/嵌套/文档.md';
  const normalized = '中\r\nx\ry \n';
  const exact = '\uFEFF' + 'a'.repeat(limits.file.max - 9) + normalized;
  write(file, exact);
  git('add', '.');
  write(file, '短');
  write('.agents/rules/新建.md', 'x'.repeat(limits.file.max + 1));
  const staged = run(root, { scriptDir, stagedOnly: true });
  assert.deepEqual(staged.errors, []);
  assert.equal(staged.warnings.length, 1);
  assert.ok(staged.warnings[0].includes(file + '：' + limits.file.max + ' 字节'));
  const disk = run(root, { scriptDir });
  assert.equal(disk.errors.length, 1);
  assert.match(disk.errors[0], /新建.md/);
  assert.deepEqual(disk.warnings, []);
  write(file, exact + ' ');
  git('add', file);
  write(file, '短');
  write('scripts/ai/' + configFile, '{');
  const result = run(root, { scriptDir, stagedOnly: true });
  assert.equal(result.errors.length, 1);
  assert.ok(result.errors[0].includes(file + '：' + (limits.file.max + 1)));
});

test('正文措辞仅提醒，保留代码、引号、历史、豁免和目录边界', t => {
  const { root, scriptDir, write } = fixture(t);
  const words = [...config.stalePhrases, ...config.hypeWords].join(' ');
  const dir = 'docs/ai-workflow/';
  write('README.md', words);
  write('AGENTS.md', '「本轮」\n`本分支`\n```\n彻底\n```\n');
  write('docs/其他.md', words);
  write('.agents/rules/示例.md', words);
  const pages = [['guide', 'active'], ['guide', 'archived'], ['snapshot', 'active'], ['record', 'active']];
  write(dir + 'README.md', words + '\n' + pages.map((_, i) => '[页面](' + i + '.md)').join('\n'));
  pages.forEach(([type, status], i) => {
    write(dir + i + '.md', '---\ntype: ' + type + '\nstatus: ' + status + '\nupdated: 2026-12-12\n---\n本轮\n');
  });
  const { warnings, errors } = run(root, { scriptDir });
  assert.deepEqual(errors, []);
  assert.equal(warnings.filter(w => w.startsWith('README.md:1:')).length, 6);
  assert.equal(warnings.length, 7);
  assert.ok(warnings.some(w => w.includes(dir + '0.md:6:')));
});

test('措辞提醒不能遮蔽真实断链、缺失锚点和新增密钥', t => {
  const { root, scriptDir, write } = fixture(t);
  const fake = 'sk-' + 'x'.repeat(36);
  write('README.md', '本轮\n[缺失](missing.md)\n[锚点](#missing)\n' + fake);
  const { errors, warnings } = run(root, { scriptDir, diffBase: 'HEAD' });
  assert.equal(warnings.length, 1);
  assert.match(errors.join('\n'), /链接目标不存在/);
  assert.match(errors.join('\n'), /锚点不存在/);
  assert.match(errors.join('\n'), /sk-token/);
  assert.ok(!errors.join('\n').includes(fake));
});

const name = '2026-12-12-TODO-文档.md';
const dir = 'docs/todo/';
const row = '| [当前](./' + name + ') | 说明含 [其他](其他.md) 和归档同名文件 | 待办 | 中 |';
const archived = '| [已完成](./archive/' + name + ') | 结案 [记录](../adr/001.md) |';
const index = [
  '~~~', '## 索引', row, '~~~',
  '## 索引', '', '| 文件 | 主题 | 状态 | 优先级 |', '|---|---|---|---|', row,
  '', '## 已归档', '', '已归档的说明。', '', '| 文件 | 主题 |', '|---|---|', archived, '',
].join('\n');
const header = '# 待办：文档\n\n创建：2026-12-12 · 状态：待办 · 优先级：中\n';
const done = header.replace('状态：待办', '状态：已解决');

function todos(t) {
  const repo = fixture(t);
  const { write, root } = repo;
  write(dir + 'README.md', index);
  write(dir + 'archive/README.md', '说明');
  write(dir + name, header);
  write(dir + 'archive/' + name, done);
  return { ...repo, check: () => checkTodos(path.join(root, dir)) };
}

test('中文同名文件按目录区分，摘要中的链接、代码样例、说明文件不登记', t => {
  const { check, write } = todos(t);
  assert.deepEqual(check(), []);
  write(dir + 'README.md', '\uFEFF' + index.replaceAll('\n', '\r\n').replaceAll(name, encodeURIComponent(name)));
  assert.deepEqual(check(), []);
});

test('登记仅按文件列链接计数，识别漏登、重复、错区、坏链接和表格异常', t => {
  const { check, write } = todos(t);
  const main = (value) => index.replace('\n' + row + '\n\n## 已归档', '\n' + value + '\n\n## 已归档');
  for (const [text, expected] of [
    [main(''), /索引.*文档.md.*登记次数.*实际 0/],
    [main(row + '\n' + row.replace('当前', '另一个名称')), /登记次数.*实际 2/],
    [main(row.replace('./', './archive/')), /索引.*文件列.*archive/],
    [main(row.replace(name, '不存在.md')), /文件列.*不存在.md/],
    [main(row.replace('[当前](./' + name + ')', name)), /文件列.*Markdown/],
    [main(row.replace(' | 说明', ' [重复](其他.md) | 说明')), /文件列.*Markdown/],
    [main(row.replace(name, '%ZZ')), /文件列.*Markdown/],
    [main(row.replace('待办 | 中', '已解决 | 高')), /状态.*待办.*已解决/],
    [main(row.replace('待办 | 中', '待办 | 高')), /优先级.*中.*高/],
    [main(row.replace('待办 | 中', '待办 | ')), /优先级.*空/],
    [main(row.replace('待办 | 中', '待办')), /列数.*4.*3/],
    [index.replace(archived, ''), /已归档.*登记次数.*实际 0/],
    [index.replace(archived, archived + '\n' + archived), /已归档.*登记次数.*实际 2/],
    [index.replace(archived, row), /已归档.*文件列/],
    [index.replace('## 已归档', '## 其他'), /已归档.*区段数量/],
    [index.replace('文件 | 主题 | 状态', '标题 | 文件 | 状态'), /表头/],
  ]) {
    write(dir + 'README.md', text);
    assert.match(check().join('\n'), expected);
  }
});

test('两区文件头必须符合目录状态，缺失、错误日期和无效优先级会失败', t => {
  const { write, check } = todos(t);
  for (const [text, expected] of [
    [done, /文件头状态.*待办.*已解决/],
    [header.replace('中', '紧急'), /文件头优先级.*紧急/],
    [header.replace(' · 优先级：中', ''), /元数据/],
    [header.replace('12-12', '02-30'), /创建日期/],
    [header.replace('# 待办', '# 其他'), /文件头/],
    [header.replace('状态：待办', '状态：待办中'), /文件头状态/],
  ]) {
    write(dir + name, text);
    assert.match(check().join('\n'), expected);
  }
  write(dir + name, header);
  write(dir + 'archive/' + name, header);
  assert.match(check().join('\n'), /已归档.*文件头状态.*已解决.*待办/);
});

test('命令行成功与失败均保留已暂存、未暂存和未跟踪内容', t => {
  const { write, root, scriptDir, git } = todos(t);
  const script = 'check-todo-archive.mjs';
  fs.copyFileSync(new URL(script, import.meta.url), path.join(scriptDir, script));
  git('add', '.');
  write(dir + name, header + '\n保留未提交正文\n');
  for (const status of [0, 1]) {
    if (status) write(dir + '2026-12-12-TODO-未跟踪.md', header);
    const before = snapshot(root, git);
    const result = spawnSync(process.execPath, [path.join(scriptDir, script)], { cwd: root, encoding: 'utf8' });
    assert.equal(result.status, status, result.stderr);
    if (status) assert.match(result.stderr, /未跟踪.md.*登记次数.*实际 0/);
    assert.deepEqual(snapshot(root, git), before);
  }
});

test('命令行的部分配置沿用项目限制，单独命中措辞成功，超限失败且不改文件', t => {
  const { root, scriptDir, git, write } = fixture(t);
  const script = path.join(scriptDir, 'check-docs.mjs');
  fs.copyFileSync(new URL('./check-docs.mjs', import.meta.url), script);
  const override = path.join(root, 'override.json');
  write('override.json', JSON.stringify({ secretScanMode: 'changed' }));
  write('AGENTS.md', '本轮');
  git('add', 'AGENTS.md');
  write('AGENTS.md', 'x'.repeat(limits.file.max + 1));
  for (const [args, status, message] of [[['--staged'], 0, /提醒.*本轮/], [[], 1, /AGENTS.md.*超过上限/]]) {
    const before = snapshot(root, git);
    const result = spawnSync(process.execPath, [script, '--config', override, ...args], { cwd: root, encoding: 'utf8' });
    assert.equal(result.status, status, result.stderr);
    assert.match(result.stderr, message);
    assert.deepEqual(snapshot(root, git), before);
  }
});
