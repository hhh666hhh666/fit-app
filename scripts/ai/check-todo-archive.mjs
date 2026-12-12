#!/usr/bin/env node
// 只核对工作区。文件清单直接读取目录，包含尚未加入 Git 的待办。
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const sections = [
  { title: '索引', directory: '', status: '待办', columns: ['文件', '主题', '状态', '优先级'] },
  { title: '已归档', directory: 'archive/', status: '已解决', columns: ['文件', '主题'] },
];
const priorities = ['高', '中', '低'];
const index = 'README.md';

function read(file) {
  return fs.readFileSync(file, 'utf8').replace(/^\uFEFF/, '').replace(/\r\n?/g, '\n');
}

// 只解析约定的二级标题与表格，忽略围栏中的示例。不把摘要链接当作登记。
function parseIndex(text) {
  const tables = new Map(sections.map(({ title }) => [title, { count: 0, rows: [] }]));
  let table;
  let fence;
  for (const [i, raw] of text.split('\n').entries()) {
    const line = raw.trim();
    if (fence) {
      if (line.startsWith(fence) && [...line].every(c => c === fence[0])) fence = null;
      continue;
    }
    const start = /^(`{3,}|~{3,})/.exec(line);
    if (start) {
      fence = start[1];
      continue;
    }
    if (/^#{1,2}\s/.test(line)) {
      table = tables.get(/^##\s+(.+)$/.exec(line)?.[1]);
      if (table) table.count++;
    } else if (table && line.startsWith('|')) {
      const cells = line.slice(1).replace(/\|$/, '').split(/(?<!\\)\|/).map(c => c.trim());
      table.rows.push({ number: i + 1, cells });
    }
  }
  return tables;
}

function linkTarget(cell) {
  const match = /^\[[^\]]+\]\(\s*(?:<([^>]+)>|([^\s\[\]]+))\s*\)$/.exec(cell);
  if (!match) return null;
  try {
    const target = decodeURIComponent(match[1] ?? match[2]);
    return target.replace(/^\.\//, '');
  } catch {
    return null;
  }
}

function checkHeader(file, status, report) {
  const [heading, blank, meta = ''] = read(file).split('\n', 3);
  if (!/^# 待办：\s*\S/.test(heading) || blank?.trim() !== '') {
    report('文件头', '待办标题及空行', heading);
  }
  const fields = /^创建：(\d{4}-\d{2}-\d{2}) · 状态：([^·]*) · 优先级：([^·]*)$/.exec(meta);
  if (!fields) {
    report('元数据', '创建：YYYY-MM-DD · 状态：' + status + ' · 优先级：高/中/低', meta);
    return;
  }
  const [, date, actual, priority] = fields;
  const day = Date.parse(date);
  if (!Number.isFinite(day) || new Date(day).toISOString().slice(0, 10) !== date) {
    report('创建日期', '有效日期', date);
  }
  if (actual !== status) report('文件头状态', status, actual);
  if (!priorities.includes(priority)) report('文件头优先级', '高/中/低', priority);
  return priority;
}

export function checkTodos(dir) {
  const errors = [];
  const tables = parseIndex(read(path.join(dir, index)));
  for (const { title, directory, status, columns } of sections) {
    function report(file, field, expected, actual) {
      errors.push('[' + title + '] docs/todo/' + file + ' ' + field +
        '：预期 ' + expected + '，实际 ' + (actual === '' ? '空' : actual));
    }
    const files = new Map();
    const folder = path.join(dir, directory);
    if (!fs.existsSync(folder)) {
      report(directory, '目录', '存在', '缺失');
      continue;
    }
    for (const item of fs.readdirSync(folder, { withFileTypes: true })) {
      if (item.name === index || !item.name.endsWith('.md')) continue;
      const rel = directory + item.name;
      if (!item.isFile()) {
        report(rel, '类型', '普通文件', '目录或链接');
        continue;
      }
      const priority = checkHeader(path.join(dir, rel), status, (field, expected, actual) =>
        report(rel, field, expected, actual));
      files.set(rel, { priority, count: 0 });
    }

    const { count, rows } = tables.get(title);
    if (count !== 1) report(index, '区段数量', 1, count);
    const [head, separator, ...data] = rows;
    if (head?.cells.join('|') !== columns.join('|')) {
      report(index, '表头', columns.join('|'), head?.cells.join('|') ?? '缺失');
    }
    if (separator?.cells.length !== columns.length || !separator.cells.every(c => /^:?-+:?$/.test(c))) {
      report(index, '分隔行', columns.length + ' 列', separator?.cells.join('|') ?? '缺失');
    }
    for (const { number, cells } of data) {
      const at = index + ':' + number;
      const [cell, , rowStatus, priority] = cells;
      const target = linkTarget(cell);
      if (cells.length !== columns.length) report(at, '列数', columns.length, cells.length);
      if (!target) {
        report(at, '文件列', '一个 Markdown 链接', cell);
        continue;
      }
      // 只匹配本区枚举出的相对路径，不读取索引指定的任意路径。
      const file = files.get(target);
      if (!file) {
        report(at, '文件列', '本区已有文件 ' + (directory || './') + '*.md', target);
        continue;
      }
      file.count++;
      if (directory) continue;
      if (rowStatus !== status) report(target, at + ' 状态', status, rowStatus ?? '缺失');
      if (!priorities.includes(priority) || priority !== file.priority) {
        report(target, at + ' 优先级', file.priority || '高/中/低', priority ?? '缺失');
      }
    }
    for (const [rel, file] of files) {
      if (file.count !== 1) report(rel, '登记次数', 1, file.count);
    }
  }
  return errors;
}

if (process.argv[1] && path.resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  try {
    const errors = checkTodos(fileURLToPath(new URL('../../docs/todo/', import.meta.url)));
    for (const error of errors) console.error('BROKEN: ' + error);
    if (errors.length) process.exitCode = 1;
    else console.log('待办与归档检查通过');
  } catch (error) {
    console.error('无法检查待办与归档：' + error.message);
    process.exitCode = 1;
  }
}
