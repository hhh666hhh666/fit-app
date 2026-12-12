#!/usr/bin/env node
/**
 * 配置驱动的文档与密钥检查脚本（零外部依赖，Node >= 22.12）。
 *
 * 用法：
 *   node <scriptsDir>/check-docs.mjs
 *   node <scriptsDir>/check-docs.mjs --config <配置文件>
 *   node <scriptsDir>/check-docs.mjs --diff-base <git-ref>   按相对 ref 的新增改动做增量密钥阻断
 *   node <scriptsDir>/check-docs.mjs --staged                从同一暂存快照检查 Markdown、链接与密钥
 *   node <scriptsDir>/check-docs.mjs --root <仓库根目录>
 */
import { execFileSync } from 'node:child_process';
import { createHash } from 'node:crypto';
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';

const SCRIPT_DIR = path.dirname(fileURLToPath(import.meta.url));
export const MAX_SCAN_BYTES = 2 * 1024 * 1024;
export const TYPES = ['spec', 'plan', 'record', 'snapshot', 'guide'];
export const STATUSES = ['draft', 'active', 'archived'];
const ENTRY_FILES = new Set(['README.md', 'AGENTS.md', 'CLAUDE.md', 'GEMINI.md', 'CODEX.md']);

export const DEFAULT_CONFIG = {
  managedRoots: ['docs'],
  checkLinksScope: 'all',
  stalePhrases: ['本分支', '本轮'],
  hypeWords: ['彻底', '极致', '铁律', '爆款'],
  exempt: {},
  secretScanMode: 'all',
  secretScanSkip: [],
  secretAllowlist: [],
  extraSecretPatterns: [],
};

/** 优先通过 Git 工作树定位仓库根目录（兼容关联 worktree 的 .git 文件）。 */
export function findRepoRoot(startDir = SCRIPT_DIR, explicitRoot = null) {
  if (explicitRoot) return path.resolve(explicitRoot);
  try {
    const out = execFileSync('git', ['rev-parse', '--show-toplevel'], {
      cwd: startDir,
      encoding: 'utf8',
      stdio: ['ignore', 'pipe', 'ignore'],
    }).trim();
    if (out) return path.resolve(out);
  } catch {
    // 非 Git 目录回退
  }
  return path.resolve(startDir, '..');
}

/** 严格执行 Git 命令，失败时抛出带 stderr 的明确错误，不静默吞错。 */
function gitExec(root, args, options = {}) {
  try {
    return execFileSync('git', ['-c', 'core.quotepath=false', ...args], {
      cwd: root,
      input: options.input,
      encoding: options.buffer ? undefined : 'utf8',
      maxBuffer: 64 * 1024 * 1024,
      stdio: [options.input !== undefined ? 'pipe' : 'ignore', 'pipe', 'pipe'],
    });
  } catch (err) {
    const stderr = (err.stderr ? err.stderr.toString('utf8') : err.message).trim();
    throw new Error(`Git 命令失败（git ${args.join(' ')}）：${stderr}`);
  }
}

function gitHasCommit(root, ref) {
  try {
    execFileSync('git', ['rev-parse', '--verify', '--end-of-options', `${ref}^{commit}`], {
      cwd: root,
      stdio: ['ignore', 'pipe', 'pipe'],
    });
    return true;
  } catch {
    return false;
  }
}

/** 解码 Git diff 中可能被 C-style 引号包裹的路径（保留文件名首尾空格，仅去除 Git 末尾 \t 分隔符）。 */
export function unquoteGitPath(raw) {
  let s = raw.replace(/\r$/, '');
  if (s.endsWith('\t')) s = s.slice(0, -1);
  if (!(s.startsWith('"') && s.endsWith('"'))) return s;
  const inner = s.slice(1, -1);
  const bytes = [];
  for (let i = 0; i < inner.length; i++) {
    const ch = inner[i];
    if (ch !== '\\') {
      bytes.push(...Buffer.from(ch, 'utf8'));
      continue;
    }
    const next = inner[++i];
    if (next === undefined) break;
    if (next >= '0' && next <= '7') {
      let oct = next;
      for (let k = 0; k < 2 && i + 1 < inner.length && inner[i + 1] >= '0' && inner[i + 1] <= '7'; k++) {
        oct += inner[++i];
      }
      bytes.push(Number.parseInt(oct, 8));
    } else if (next === 'n') bytes.push(0x0a);
    else if (next === 'r') bytes.push(0x0d);
    else if (next === 't') bytes.push(0x09);
    else if (next === 'b') bytes.push(0x08);
    else if (next === 'f') bytes.push(0x0c);
    else if (next === 'a') bytes.push(0x07);
    else if (next === 'v') bytes.push(0x0b);
    else bytes.push(...Buffer.from(next, 'utf8'));
  }
  return Buffer.from(bytes).toString('utf8');
}

/** 读取指定提交树的条目映射：Map<relPath, { mode, type, oid }>（NUL 分隔原样路径，免疫前导空格与引号转义）。 */
function readTreeMap(root, ref) {
  const out = gitExec(root, ['ls-tree', '-r', '-z', ref]);
  const map = new Map();
  for (const entry of out.split('\0')) {
    if (!entry) continue;
    const tab = entry.indexOf('\t');
    if (tab < 0) continue;
    const [mode, type, oid] = entry.slice(0, tab).split(' ');
    const rel = entry.slice(tab + 1);
    map.set(rel, { mode, type, oid });
  }
  return map;
}

/** 读取暂存索引条目映射：Map<relPath, { mode, oid }>。 */
function readIndexMap(root) {
  const out = gitExec(root, ['ls-files', '--stage', '-z']);
  const map = new Map();
  for (const entry of out.split('\0')) {
    if (!entry) continue;
    const tab = entry.indexOf('\t');
    if (tab < 0) continue;
    const meta = entry.slice(0, tab).split(' ');
    const rel = entry.slice(tab + 1);
    const mode = meta[0];
    const oid = meta[1];
    const stage = Number(meta[2] ?? 0);
    if (!map.has(rel) || stage === 0) map.set(rel, { mode, oid });
  }
  return map;
}

/** 批量查询一组 Git 对象 ID 的类型与字节大小（避免先拉取超大二进制对象）。 */
function batchInspectOids(root, oids) {
  const unique = [...new Set(oids.filter(Boolean))];
  const info = new Map();
  if (!unique.length) return info;
  const input = `${unique.join('\n')}\n`;
  const out = gitExec(root, ['cat-file', '--batch-check=%(objecttype) %(objectsize)'], { input });
  const lines = out.split(/\r?\n/);
  unique.forEach((oid, idx) => {
    const line = (lines[idx] ?? '').trim();
    if (!line || line.endsWith('missing')) return;
    const [type, sizeStr] = line.split(' ');
    const size = Number(sizeStr);
    if (type && Number.isFinite(size)) info.set(oid, { type, size });
  });
  return info;
}

function createWorktreeSnapshot(root) {
  return {
    listMarkdown() {
      return listMarkdown(root);
    },
    exists(rel) {
      if (!rel || rel.startsWith('..') || path.isAbsolute(rel)) return false;
      return fs.existsSync(path.join(root, rel));
    },
    readText(rel) {
      return readText(path.join(root, rel));
    },
  };
}

/** 暂存快照访问器：Markdown 列表、内容、链接目标存在性、锚点、文档地图与规则大小均基于同一暂存索引。 */
function createStagedSnapshot(root) {
  const indexMap = readIndexMap(root);
  const dirs = new Set();
  for (const rel of indexMap.keys()) {
    let d = path.posix.dirname(rel);
    while (d && d !== '.') {
      dirs.add(d);
      d = path.posix.dirname(d);
    }
  }
  const textCache = new Map();

  function loadBlobBuffer(rel) {
    const item = indexMap.get(rel);
    if (!item || item.mode === '160000') return null; // 跳过子模块 gitlink
    return gitExec(root, ['cat-file', 'blob', item.oid], { buffer: true });
  }

  return {
    indexMap,
    listMarkdown() {
      return [...indexMap.keys()].filter((rel) => rel.endsWith('.md')).sort();
    },
    exists(rel) {
      const clean = rel.replace(/\/+$/, '');
      if (!clean || clean === '.') return true;
      if (clean.startsWith('..') || path.isAbsolute(clean)) return false;
      return indexMap.has(clean) || dirs.has(clean);
    },
    readText(rel) {
      if (textCache.has(rel)) return textCache.get(rel);
      const buf = loadBlobBuffer(rel);
      if (!buf) return '';
      const text = buf.toString('utf8').replace(/^\uFEFF/, '');
      textCache.set(rel, text);
      return text;
    },
  };
}

/** 仓库里的 Markdown（已跟踪 + 未被忽略的新文件），路径统一用 /。 */
export function listMarkdown(root) {
  const out = gitExec(root, ['ls-files', '-co', '--exclude-standard', '-z', '--', '*.md']);
  return out
    .split('\0')
    .filter((f) => f && fs.existsSync(path.join(root, f)))
    .sort();
}

export function readText(file) {
  return fs.readFileSync(file, 'utf8').replace(/^\uFEFF/, '');
}

/** 解析开头的 YAML 头（只认 key: value 一行一项）；没有时返回 null。 */
export function frontMatter(text) {
  const m = /^---\r?\n([\s\S]*?)\r?\n---\r?\n/.exec(text);
  if (!m) return null;
  const fields = {};
  for (const line of m[1].split(/\r?\n/)) {
    const kv = /^([A-Za-z_][\w-]*):\s*(.*?)\s*(#.*)?$/.exec(line);
    if (kv) fields[kv[1]] = kv[2];
  }
  return fields;
}

/** 把代码块和行内代码换成空格（保留行号）。 */
export function stripCode(text) {
  const blanks = (s) => s.replace(/[^\n]/g, ' ');
  return text.replace(/^(```|~~~)[^\n]*\n[\s\S]*?^\1[^\n]*$/gm, blanks).replace(/`[^`\n]*`/g, blanks);
}

/** GitHub 标题锚点规则：小写、去标点符号、空格变连字符、重名依次加 -1、-2。 */
export function slugify(heading) {
  return heading
    .replace(/!?\[([^\]]*)\]\([^)]*\)/g, '$1')
    .replace(/[`*_~]/g, '')
    .trim()
    .toLowerCase()
    .replace(/[^\p{L}\p{M}\p{N}\p{Pc} -]/gu, '')
    .replace(/ /g, '-');
}

export function headingSlugs(text) {
  const seen = new Map();
  const slugs = new Set();
  const plain = text.replace(/^(```|~~~)[^\n]*\n[\s\S]*?^\1[^\n]*$/gm, '');
  for (const m of plain.matchAll(/^#{1,6}\s+(.+?)\s*#*\s*$/gm)) {
    const base = slugify(m[1]);
    const n = seen.get(base) ?? 0;
    seen.set(base, n + 1);
    slugs.add(n ? `${base}-${n}` : base);
  }
  return slugs;
}

/** 行内链接与图片：[文字](目标) 和 ![替代文字](目标)。 */
export function links(text) {
  const out = [];
  const lines = stripCode(text).split('\n');
  lines.forEach((line, i) => {
    for (const m of line.matchAll(/!?\[[^\]]*\]\(\s*(<[^>]*>|[^)\s]+)(?:\s+"[^"]*")?\s*\)/g)) {
      out.push({ target: m[1].replace(/^<|>$/g, ''), line: i + 1 });
    }
  });
  return out;
}

function isExternal(target) {
  return /^[a-z][a-z0-9+.-]*:/i.test(target) || target.startsWith('//');
}

function safeDecode(s) {
  try {
    return decodeURIComponent(s);
  } catch {
    return s;
  }
}

function escapeRegex(s) {
  return s.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
}

export function compileManagedRoots(managedRoots = ['docs']) {
  return managedRoots
    .map((raw) => raw.replace(/^\/+|\/+$/g, ''))
    .filter(Boolean)
    .map((spec) => {
      const hasWildcard = spec.includes('*');
      const parts = spec.split('/').map((seg) => (seg === '*' ? '([^/]+)' : escapeRegex(seg)));
      const regex = new RegExp(`^(${parts.join('/')})/`);
      return { spec, hasWildcard, regex };
    });
}

export function matchManaged(rel, compiledRoots) {
  for (const r of compiledRoots) {
    const m = r.regex.exec(rel);
    if (!m) continue;
    const matchedRoot = m[1];
    if (!r.hasWildcard) {
      if (rel === `${matchedRoot}/README.md`) return null;
      return { top: matchedRoot };
    }
    const top = path.posix.dirname(matchedRoot);
    return { top };
  }
  return null;
}

export function isManaged(rel, managedRoots = ['docs']) {
  return matchManaged(rel, compileManagedRoots(managedRoots)) !== null;
}

function isManagedTopIndex(rel, compiledRoots) {
  for (const r of compiledRoots) {
    if (!r.hasWildcard && rel === `${r.spec}/README.md`) return true;
    if (r.hasWildcard) {
      const topSpec = path.posix.dirname(r.spec);
      const parts = topSpec.split('/').map((seg) => (seg === '*' ? '[^/]+' : escapeRegex(seg)));
      if (new RegExp(`^${parts.join('/')}/README\\.md$`).test(rel)) return true;
    }
  }
  return false;
}

export function indexCandidates(rel, managedRoots = ['docs']) {
  const hit = matchManaged(rel, compileManagedRoots(managedRoots));
  if (!hit) return [];
  const out = [];
  let dir = path.posix.dirname(rel);
  for (;;) {
    const index = `${dir}/README.md`;
    if (index !== rel) out.push(index);
    if (dir === hit.top || dir === '.') break;
    dir = path.posix.dirname(dir);
  }
  return out;
}

export function shouldCheckLinks(rel, config, compiledRoots) {
  if ((config.checkLinksScope ?? 'all') !== 'managed') return true;
  if (!rel.includes('/') && ENTRY_FILES.has(rel)) return true;
  if (isManagedTopIndex(rel, compiledRoots)) return true;
  return matchManaged(rel, compiledRoots) !== null;
}

export function checkFile(
  root,
  rel,
  text,
  cache,
  config = DEFAULT_CONFIG,
  compiledRoots = compileManagedRoots(config.managedRoots),
  snapshot = null,
) {
  const snap = snapshot ?? createWorktreeSnapshot(root);
  const errors = [];
  const name = path.posix.basename(rel);
  const fm = frontMatter(text);
  const managed = matchManaged(rel, compiledRoots) !== null;

  const isEntryChecked =
    (config.checkLinksScope ?? 'all') === 'all'
      ? ENTRY_FILES.has(name)
      : (!rel.includes('/') && ENTRY_FILES.has(name)) || isManagedTopIndex(rel, compiledRoots) || (managed && name === 'README.md');

  if (isEntryChecked && /^---\r?\n/.test(text)) errors.push(`${rel}: 入口文件不写 YAML 头`);
  if (managed && name !== 'README.md') {
    if (!fm) errors.push(`${rel}: 缺 YAML 头（type、status、updated）`);
    else {
      if (!TYPES.includes(fm.type)) errors.push(`${rel}: type 应为 ${TYPES.join(' / ')}，实际为「${fm.type ?? ''}」`);
      if (!STATUSES.includes(fm.status)) errors.push(`${rel}: status 应为 ${STATUSES.join(' / ')}，实际为「${fm.status ?? ''}」`);
      if (!/^\d{4}-\d{2}-\d{2}$/.test(fm.updated ?? '')) errors.push(`${rel}: updated 应为 YYYY-MM-DD`);
    }
  }

  if (shouldCheckLinks(rel, config, compiledRoots)) {
    for (const { target, line } of links(text)) {
      if (isExternal(target)) continue;
      const [rawPath, anchor] = target.split('#');
      const decoded = safeDecode(rawPath);
      const targetRel = decoded ? path.posix.normalize(path.posix.join(path.posix.dirname(rel), decoded)) : rel;
      if (!snap.exists(targetRel)) {
        errors.push(`${rel}:${line}: 链接目标不存在：${target}`);
        continue;
      }
      if (anchor && targetRel.endsWith('.md')) {
        if (!cache.has(targetRel)) cache.set(targetRel, headingSlugs(snap.readText(targetRel)));
        if (!cache.get(targetRel).has(safeDecode(anchor).toLowerCase())) {
          errors.push(`${rel}:${line}: 锚点不存在：${target}`);
        }
      }
    }
  }
  return errors;
}

/** 每个受管文档都必须被某一级文档地图收录。 */
export function checkDocMap(root, files, managedRoots = ['docs'], snapshot = null) {
  const snap = snapshot ?? createWorktreeSnapshot(root);
  const errors = [];
  const listed = new Map();
  const linksOf = (index) => {
    if (!listed.has(index)) {
      const set = new Set();
      if (snap.exists(index)) {
        for (const { target } of links(snap.readText(index))) {
          if (isExternal(target)) continue;
          const p = safeDecode(target.split('#')[0]);
          if (p) set.add(path.posix.normalize(path.posix.join(path.posix.dirname(index), p)));
        }
      }
      listed.set(index, set);
    }
    return listed.get(index);
  };
  for (const rel of files) {
    const candidates = indexCandidates(rel, managedRoots);
    if (!candidates.length) continue;
    if (!candidates.some((index) => linksOf(index).has(rel))) {
      errors.push(`${rel}: 没有出现在文档地图里（${candidates.join('、')}）`);
    }
  }
  return errors;
}

export function loadConfig(root, scriptDir = SCRIPT_DIR, explicitConfig = null, snapshot = null) {
  if (explicitConfig) {
    const abs = path.resolve(explicitConfig);
    if (!fs.existsSync(abs)) throw new Error(`指定的配置文件不存在：${abs}`);
    return { ...DEFAULT_CONFIG, ...JSON.parse(fs.readFileSync(abs, 'utf8')) };
  }

  const relCandidates = [];
  if (scriptDir) {
    const relFromRoot = path.relative(root, path.join(scriptDir, 'check-docs.config.json')).split(path.sep).join('/');
    if (relFromRoot && !relFromRoot.startsWith('..') && !path.isAbsolute(relFromRoot)) {
      relCandidates.push(relFromRoot);
    }
  }
  if (!relCandidates.includes('scripts/check-docs.config.json')) {
    relCandidates.push('scripts/check-docs.config.json');
  }

  if (snapshot) {
    for (const rel of relCandidates) {
      if (snapshot.exists(rel)) {
        return { ...DEFAULT_CONFIG, ...JSON.parse(snapshot.readText(rel)) };
      }
    }
    return { ...DEFAULT_CONFIG };
  }

  const diskCandidates = [];
  if (scriptDir) diskCandidates.push(path.join(scriptDir, 'check-docs.config.json'));
  diskCandidates.push(path.join(root, 'scripts', 'check-docs.config.json'));
  for (const p of diskCandidates) {
    if (fs.existsSync(p)) {
      return { ...DEFAULT_CONFIG, ...JSON.parse(fs.readFileSync(p, 'utf8')) };
    }
  }
  return { ...DEFAULT_CONFIG };
}

/** 去掉代码和「」里的内容：那里的词算举例，不触发措辞提醒。 */
export function proseOnly(text) {
  return stripCode(text).replace(/「[^」\n]*」/g, (s) => ' '.repeat(s.length));
}

export function phraseHits(text, words) {
  const out = [];
  proseOnly(text)
    .split('\n')
    .forEach((line, i) => {
      for (const w of words) if (w && line.includes(w)) out.push({ word: w, line: i + 1 });
    });
  return out;
}

function isHistorical(text) {
  const fm = frontMatter(text);
  return !!fm && (fm.type === 'snapshot' || fm.type === 'record' || fm.status === 'archived');
}

/**
 * 内置密钥规则（避免在源码中写出可自触发的完整字面量，使默认 secretScanSkip: [] 时本脚本自身也可通过扫描）。
 */
export const SECRET_RULES = [
  { name: 'ark-key', pattern: /\bark-[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}/ },
  { name: 'private-key', pattern: new RegExp('-----BEGIN [A-Z ]*' + 'PRIVATE KEY-----') },
  { name: 'github-token', pattern: /\bgh[pousr]_[A-Za-z0-9]{36,}\b/ },
  { name: 'github-pat', pattern: /\bgithub_pat_[A-Za-z0-9_]{20,}/ },
  { name: 'sk-token', pattern: /\bsk-[A-Za-z0-9_-]{32,}/ },
  { name: 'aws-access-key', pattern: /\bAKIA[0-9A-Z]{16}\b/ },
  {
    name: 'conn-string-password',
    pattern:
      /(?:jdbc:[^\s'"]*[?&;]password=(?!\$\{|\{\{|<|ENV|PLACEHOLDER)[^\s'"&;]{6,}|(?:postgres(?:ql)?|mysql|mongodb(?:\+srv)?|redis|amqp):\/\/[^/\s:'"]*:(?!\$\{|\{\{|<|ENV|PLACEHOLDER)[^\s@'"]{6,}@)/i,
  },
];

export const SECRET_PATTERNS = SECRET_RULES.map((r) => r.pattern);

export function secretFingerprint(matchText) {
  return createHash('sha256').update(matchText).digest('hex').slice(0, 12);
}

/** 统一编译为带 g（去 y）的正则，供 String.prototype.matchAll 按 Unicode 正确推进迭代。 */
function toGlobalRegex(source, rawFlags = '') {
  const cleaned = [...new Set(`${rawFlags.replace(/y/g, '')}g`)].join('');
  return new RegExp(source, cleaned);
}

function compileRules(extraPatterns = []) {
  const rules = SECRET_RULES.map((r) => ({ name: r.name, pattern: toGlobalRegex(r.pattern.source, r.pattern.flags) }));
  extraPatterns.forEach((entry, idx) => {
    if (typeof entry === 'string') {
      rules.push({ name: `custom-${idx + 1}`, pattern: toGlobalRegex(entry, '') });
    } else if (entry && entry.pattern) {
      rules.push({
        name: entry.name || `custom-${idx + 1}`,
        pattern: toGlobalRegex(entry.pattern, entry.flags || ''),
      });
    }
  });
  return rules;
}

function isAllowlisted(allowlist, ruleName, relPath, fp) {
  return (allowlist ?? []).some(
    (item) => item && item.rule === ruleName && item.path === relPath && item.fingerprint === fp,
  );
}

/**
 * 按标准 unified diff 状态机解析新增行，返回 Map<relPath, Set<lineNumber>>：
 * - 仅在 diff --git 后的文件头阶段识别 +++ 目标路径；
 * - 进入 @@ hunk 后严格按 old/new 剩余行数消耗正文，免疫正文中出现 +++ / @@ / diff --git 行。
 */
export function parseAddedLinesFromDiff(diffText, options = {}) {
  const hasPrefix = options.hasPrefix ?? true;
  const added = new Map();
  let inHeader = false;
  let currentFile = null;
  let oldRem = 0;
  let newRem = 0;

  for (const line of diffText.split(/\r?\n/)) {
    if (oldRem > 0 || newRem > 0) {
      if (line.startsWith(' ')) {
        oldRem--;
        newRem--;
      } else if (line.startsWith('-')) {
        oldRem--;
      } else if (line.startsWith('+')) {
        newRem--;
      } else if (line.startsWith('\\')) {
        // "\ No newline at end of file" 不计入行数
      } else {
        oldRem = 0;
        newRem = 0;
      }
      continue;
    }

    if (line.startsWith('diff --git ')) {
      inHeader = true;
      currentFile = null;
      continue;
    }

    if (inHeader && line.startsWith('+++ ')) {
      const rawTarget = line.slice(4);
      if (rawTarget === '/dev/null' || rawTarget === '/dev/null\t') {
        currentFile = null;
        continue;
      }
      const unquoted = unquoteGitPath(rawTarget);
      currentFile = hasPrefix && unquoted.startsWith('b/') ? unquoted.slice(2) : unquoted;
      if (!added.has(currentFile)) added.set(currentFile, new Set());
      continue;
    }

    const hunk = /^@@ -(\d+)(?:,(\d+))? \+(\d+)(?:,(\d+))? @@/.exec(line);
    if (hunk) {
      inHeader = false;
      oldRem = hunk[2] === undefined ? 1 : Number(hunk[2]);
      const newStart = Number(hunk[3]);
      newRem = hunk[4] === undefined ? 1 : Number(hunk[4]);
      if (currentFile && newRem > 0) {
        const set = added.get(currentFile);
        for (let ln = newStart; ln < newStart + newRem; ln++) set.add(ln);
      }
    }
  }
  return added;
}

function isRegularFileMode(mode) {
  return mode === '100644' || mode === '100755';
}

/** 列出当前暂存区中有新增、修改或类型变化（ACMRT）的文件相对路径；stagedOnly 且 all 模式返回全部暂存文件。 */
function listStagedFiles(root, hasHead, diffBase = null, includeAllCached = false) {
  if (includeAllCached) {
    return gitExec(root, ['ls-files', '--cached', '-z']).split('\0').filter(Boolean);
  }
  const args = diffBase
    ? ['diff', '--cached', '--name-only', '-z', '--diff-filter=ACMRT', '--no-renames', diffBase, '--']
    : hasHead
      ? ['diff', '--cached', '--name-only', '-z', '--diff-filter=ACMRT', '--no-renames', 'HEAD', '--']
      : ['ls-files', '--cached', '-z'];
  return gitExec(root, args).split('\0').filter(Boolean);
}

/** 计算暂存区与工作区的增量新增行集合；任何 Git 基准或 diff 失败均直接抛出错误。 */
export function collectChangedLines(root, diffBase = null) {
  const hasHead = gitHasCommit(root, 'HEAD');
  if (diffBase && !gitHasCommit(root, diffBase)) {
    throw new Error(`无效的 --diff-base 基准引用：${diffBase}`);
  }

  const untracked = new Set(gitExec(root, ['ls-files', '-o', '--exclude-standard', '-z']).split('\0').filter(Boolean));

  if (!hasHead && !diffBase) {
    return {
      hasHead: false,
      untracked,
      stagedAdded: new Map(),
      worktreeAdded: new Map(),
      treatAllStagedAsNew: true,
      treatAllWorktreeAsNew: true,
    };
  }

  const ref = diffBase ?? 'HEAD';
  // 显式关闭 diff.mnemonicPrefix / diff.noprefix 并固定 --no-prefix，使 +++ 行直接输出相对仓库根的路径
  const diffPrefixFlags = ['-c', 'diff.mnemonicPrefix=false', '-c', 'diff.noprefix=false', 'diff', '--no-prefix', '-U0', '--no-color', '--no-renames'];
  const stagedDiff = gitExec(root, [...diffPrefixFlags, '--cached', ref, '--']);
  const stagedAdded = parseAddedLinesFromDiff(stagedDiff, { hasPrefix: false });

  let worktreeDiff = gitExec(root, [...diffPrefixFlags, ref, '--']);
  if (!diffBase && !worktreeDiff && !stagedDiff && untracked.size === 0 && gitHasCommit(root, 'HEAD~1')) {
    worktreeDiff = gitExec(root, [...diffPrefixFlags, 'HEAD~1', 'HEAD', '--']);
  }
  const worktreeAdded = parseAddedLinesFromDiff(worktreeDiff, { hasPrefix: false });

  return {
    hasHead,
    untracked,
    stagedAdded,
    worktreeAdded,
    treatAllStagedAsNew: false,
    treatAllWorktreeAsNew: false,
  };
}

/** 收集暂存区与工作区的变动文件路径集合（全量使用 NUL 分隔 --name-only -z，免疫前缀配置、前导空格与 -diff 属性）。 */
function collectChangedFileSets(root, diffBase = null) {
  const hasHead = gitHasCommit(root, 'HEAD');
  if (diffBase && !gitHasCommit(root, diffBase)) {
    throw new Error(`无效的 --diff-base 基准引用：${diffBase}`);
  }

  const untracked = new Set(gitExec(root, ['ls-files', '-o', '--exclude-standard', '-z']).split('\0').filter(Boolean));

  if (!hasHead && !diffBase) {
    return {
      hasHead: false,
      baseRef: null,
      untracked,
      stagedChanged: new Set(),
      worktreeChanged: new Set(),
      treatAllAsNew: true,
    };
  }

  const ref = diffBase ?? 'HEAD';
  const stagedChanged = new Set(
    gitExec(root, ['diff', '--cached', '--name-only', '-z', '--diff-filter=ACMRT', '--no-renames', ref, '--'])
      .split('\0')
      .filter(Boolean),
  );
  let worktreeChanged = new Set(
    gitExec(root, ['diff', '--name-only', '-z', '--diff-filter=ACMRT', '--no-renames', ref, '--'])
      .split('\0')
      .filter(Boolean),
  );
  let baseRef = ref;

  if (!diffBase && stagedChanged.size === 0 && worktreeChanged.size === 0 && untracked.size === 0 && gitHasCommit(root, 'HEAD~1')) {
    baseRef = 'HEAD~1';
    worktreeChanged = new Set(
      gitExec(root, ['diff', '--name-only', '-z', '--diff-filter=ACMRT', '--no-renames', 'HEAD~1', 'HEAD', '--'])
        .split('\0')
        .filter(Boolean),
    );
  }

  return {
    hasHead,
    baseRef,
    untracked,
    stagedChanged,
    worktreeChanged,
    treatAllAsNew: false,
  };
}

/** 统计一份文本 buffer 中每个 (rule, fingerprint) 的命中次数（用于基准 vs 当前内容的多重集增量比对）。 */
function countSecretHits(rel, buf, rules, allowlist, maxBytes) {
  const counts = new Map();
  if (!buf || buf.length > maxBytes || buf.includes(0)) return counts;
  const lines = buf.toString('utf8').split('\n');
  for (const line of lines) {
    for (const rule of rules) {
      for (const m of line.matchAll(rule.pattern)) {
        const fp = secretFingerprint(m[0]);
        if (isAllowlisted(allowlist, rule.name, rel, fp)) continue;
        const key = `${rule.name}|${fp}`;
        counts.set(key, (counts.get(key) ?? 0) + 1);
      }
    }
  }
  return counts;
}

function scanBufferLines(rel, buf, rules, allowlist, baseCounts, isChangedFile, mode, sourceTag, seenKeys, blocking, legacy, maxBytes) {
  if (buf.length > maxBytes || buf.includes(0)) return;
  const remaining = baseCounts ? new Map(baseCounts) : null;
  const lines = buf.toString('utf8').split('\n');
  lines.forEach((line, i) => {
    const lineNo = i + 1;
    for (const rule of rules) {
      // 使用原生 String.prototype.matchAll：自动按 Unicode code point 推进零宽匹配，免疫代理对死循环
      for (const m of line.matchAll(rule.pattern)) {
        const fp = secretFingerprint(m[0]);
        if (isAllowlisted(allowlist, rule.name, rel, fp)) continue;
        let isBlocking;
        if (mode === 'all') {
          isBlocking = true;
        } else if (!isChangedFile) {
          isBlocking = false;
        } else {
          const hitKey = `${rule.name}|${fp}`;
          const rem = remaining?.get(hitKey) ?? 0;
          if (rem > 0) {
            remaining.set(hitKey, rem - 1);
            isBlocking = false;
          } else {
            isBlocking = true;
          }
        }
        const dedupeKey = `${rel}|${lineNo}|${rule.name}|${fp}|${isBlocking ? 'B' : 'L'}`;
        if (seenKeys.has(dedupeKey)) continue;
        seenKeys.add(dedupeKey);
        const tag = sourceTag ? ` (${sourceTag})` : '';
        const msg = `${rel}:${lineNo}${tag}: 疑似密钥 [${rule.name}]（指纹 ${fp}），改用环境变量`;
        if (isBlocking) blocking.push(msg);
        else legacy.push(msg);
      }
    }
  });
}

/**
 * 扫描仓库暂存区与工作区文本文件：
 * - 读取暂存对象与基准对象前均先通过 git cat-file --batch-check 校验类型与大小，跳过非 blob 或超限对象；
 * - changed 模式以 NUL 分隔的变动路径列表 + 基准对象内容多重集比对区分历史存量与新增命中，
 *   天然免疫 diff 前缀配置、文件名前导空格、正文 +++ 行与 .gitattributes 的 -diff 属性；
 * - 除 options.stagedOnly 为 true 外，再扫描工作区已跟踪及未跟踪文件。
 */
export function scanSecrets(root, config = DEFAULT_CONFIG, options = {}) {
  const maxBytes = options.maxScanBytes ?? MAX_SCAN_BYTES;
  const skip = config.secretScanSkip ?? [];
  const allowlist = config.secretAllowlist ?? [];
  const rules = compileRules(config.extraSecretPatterns);
  const mode = options.diffBase ? 'changed' : config.secretScanMode ?? 'all';
  const hasHead = gitHasCommit(root, 'HEAD');
  if (options.diffBase && !gitHasCommit(root, options.diffBase)) {
    throw new Error(`无效的 --diff-base 基准引用：${options.diffBase}`);
  }
  const changed = mode === 'changed' ? collectChangedFileSets(root, options.diffBase ?? null) : null;

  // 预计算本次变动文件的基准提交命中计数（仅对实际改动且 <= maxBytes 的基准 blob 读取内容）
  const baseCountsMap = new Map();
  if (changed && !changed.treatAllAsNew && changed.baseRef) {
    const allChangedPaths = new Set([...changed.stagedChanged, ...(options.stagedOnly ? [] : changed.worktreeChanged)]);
    if (allChangedPaths.size > 0) {
      const baseTree = readTreeMap(root, changed.baseRef);
      const baseOids = [];
      for (const rel of allChangedPaths) {
        if (skip.includes(rel)) continue;
        const entry = baseTree.get(rel);
        if (entry && entry.type === 'blob' && isRegularFileMode(entry.mode)) baseOids.push(entry.oid);
      }
      const baseOidInfo = batchInspectOids(root, baseOids);
      for (const rel of allChangedPaths) {
        if (skip.includes(rel)) continue;
        const entry = baseTree.get(rel);
        if (!entry || entry.type !== 'blob' || !isRegularFileMode(entry.mode)) continue;
        const meta = baseOidInfo.get(entry.oid);
        if (!meta || meta.type !== 'blob' || meta.size > maxBytes) continue;
        const baseBuf = gitExec(root, ['cat-file', 'blob', entry.oid], { buffer: true });
        baseCountsMap.set(rel, countSecretHits(rel, baseBuf, rules, allowlist, maxBytes));
      }
    }
  }

  const blocking = [];
  const legacy = [];
  const seenKeys = new Set();

  // 1. 扫描暂存区对象：仅扫描普通文件 blob，先批量查类型与字节大小，过滤超限对象后再读取内容
  const indexMap = options.indexMap ?? readIndexMap(root);
  const includeAllCached = Boolean(options.stagedOnly && mode === 'all');
  const stagedFiles = listStagedFiles(root, hasHead, options.diffBase ?? null, includeAllCached).filter(
    (rel) => rel && !skip.includes(rel),
  );
  const oidsToCheck = stagedFiles
    .map((rel) => indexMap.get(rel))
    .filter((item) => item && isRegularFileMode(item.mode))
    .map((item) => item.oid);
  const oidInfo = batchInspectOids(root, oidsToCheck);

  for (const rel of stagedFiles) {
    const item = indexMap.get(rel);
    if (!item || !isRegularFileMode(item.mode)) continue;
    const meta = oidInfo.get(item.oid);
    if (!meta || meta.type !== 'blob' || meta.size > maxBytes) continue;
    const buf = gitExec(root, ['cat-file', 'blob', item.oid], { buffer: true });
    const isChangedStaged = changed ? changed.treatAllAsNew || changed.stagedChanged.has(rel) : true;
    const baseCounts = changed && !changed.treatAllAsNew ? baseCountsMap.get(rel) ?? null : null;
    scanBufferLines(rel, buf, rules, allowlist, baseCounts, isChangedStaged, mode, 'staged', seenKeys, blocking, legacy, maxBytes);
  }

  if (options.stagedOnly) {
    return { blocking, legacy };
  }

  // 2. 扫描工作区已跟踪及未跟踪文件
  const worktreeFiles = gitExec(root, ['ls-files', '-co', '--exclude-standard', '-z']).split('\0').filter(Boolean);
  for (const rel of worktreeFiles) {
    if (!rel || skip.includes(rel)) continue;
    const abs = path.join(root, rel);
    let st;
    try {
      st = fs.lstatSync(abs);
    } catch {
      continue;
    }
    if (!st.isFile() || st.size > maxBytes) continue;
    const buf = fs.readFileSync(abs);
    const isChangedWorktree = changed
      ? changed.treatAllAsNew || changed.untracked.has(rel) || changed.worktreeChanged.has(rel)
      : true;
    const baseCounts = changed && !changed.treatAllAsNew && !changed.untracked.has(rel) ? baseCountsMap.get(rel) ?? null : null;
    scanBufferLines(rel, buf, rules, allowlist, baseCounts, isChangedWorktree, mode, '', seenKeys, blocking, legacy, maxBytes);
  }

  return { blocking, legacy };
}

// 两种快照的 readText 均已去掉文件开头的一个 BOM，保留其他空白。
export function checkRuleSizes(files, snapshot, limits, errors, warnings) {
  for (const key of ['file', 'rulesTotal']) {
    const { target, warn, max } = limits?.[key] ?? {};
    if (![target, warn, max].every(Number.isSafeInteger) || !(0 < target && target <= warn && warn < max)) {
      throw new Error(`ruleByteLimits.${key} 应满足 0 < target <= warn < max（整数字节）`);
    }
  }

  function check(label, bytes, { warn, max }) {
    if (bytes > max) errors.push(`${label}：${bytes} 字节，超过上限 ${max} 字节`);
    else if (bytes > warn) warnings.push(`${label}：${bytes} 字节，超过提醒值 ${warn} 字节，上限 ${max} 字节`);
  }

  let total = 0;
  const rules = [];
  for (const rel of files) {
    const rule = rel.startsWith('.agents/rules/');
    if (!rule && !(ENTRY_FILES.has(rel) && rel !== 'README.md')) continue;
    const bytes = Buffer.byteLength(snapshot.readText(rel).replace(/\r\n?/g, '\n'), 'utf8');
    check(rel, bytes, limits.file);
    if (rule) {
      rules.push(`${rel} (${bytes})`);
      total += bytes;
    }
  }
  check(`常驻规则合计 [${rules.join('、')}]`, total, limits.rulesTotal);
}

export function run(root, options = {}) {
  const stagedOnly = options.stagedOnly ?? false;
  const snapshot = stagedOnly ? createStagedSnapshot(root) : createWorktreeSnapshot(root);
  const config =
    options.config ??
    loadConfig(root, options.scriptDir ?? SCRIPT_DIR, options.configPath ?? null, stagedOnly ? snapshot : null);
  const compiledRoots = compileManagedRoots(config.managedRoots);
  const files = snapshot.listMarkdown();
  const cache = new Map();
  const errors = [];
  const warnings = [];

  for (const rel of files) {
    const text = snapshot.readText(rel);
    errors.push(...checkFile(root, rel, text, cache, config, compiledRoots, snapshot));
    const managed = matchManaged(rel, compiledRoots) !== null || (!rel.includes('/') && ENTRY_FILES.has(rel));
    if (!managed || isHistorical(text)) continue;
    const exempt = config.exempt?.[rel] ?? [];
    if (!exempt.includes('stale')) {
      for (const { word, line } of phraseHits(text, config.stalePhrases ?? [])) {
        warnings.push(`${rel}:${line}: 时效性措辞「${word}」，请核对日期或适用版本`);
      }
    }
    if (!exempt.includes('hype')) {
      for (const { word, line } of phraseHits(text, config.hypeWords ?? [])) {
        warnings.push(`${rel}:${line}: 夸张词「${word}」，换成具体事实或数字`);
      }
    }
  }

  errors.push(...checkDocMap(root, files, config.managedRoots, snapshot));

  const secrets = scanSecrets(root, config, {
    diffBase: options.diffBase ?? null,
    stagedOnly,
    maxScanBytes: options.maxScanBytes,
    indexMap: stagedOnly ? snapshot.indexMap : undefined,
  });
  errors.push(...secrets.blocking);
  for (const leg of secrets.legacy) warnings.push(`历史存量 ${leg}`);

  // 旧的局部覆盖配置可能只指定密钥扫描方式。缺省时仍从同一快照读取项目限制。
  const limits = config.ruleByteLimits === undefined && (options.config || options.configPath)
    ? loadConfig(root, options.scriptDir ?? SCRIPT_DIR, null, stagedOnly ? snapshot : null).ruleByteLimits
    : config.ruleByteLimits;
  checkRuleSizes(files, snapshot, limits, errors, warnings);
  return { files: files.length, errors, warnings, legacySecrets: secrets.legacy };
}

function parseArgs(argv) {
  const args = { root: null, configPath: null, diffBase: null, stagedOnly: false };
  for (let i = 0; i < argv.length; i++) {
    const a = argv[i];
    if (a === '--root' && argv[i + 1]) args.root = argv[++i];
    else if (a === '--config' && argv[i + 1]) args.configPath = argv[++i];
    else if (a === '--diff-base' && argv[i + 1]) args.diffBase = argv[++i];
    else if (a === '--staged') args.stagedOnly = true;
  }
  return args;
}

export function runCli(argv, startDir = SCRIPT_DIR) {
  const args = parseArgs(argv);
  const root = findRepoRoot(startDir, args.root);
  try {
    const { files, errors, warnings } = run(root, {
      scriptDir: startDir,
      configPath: args.configPath,
      diffBase: args.diffBase,
      stagedOnly: args.stagedOnly,
    });
    for (const w of warnings) console.warn(`提醒 ${w}`);
    for (const e of errors) console.error(`✗ ${e}`);
    const tail = warnings.length ? `，${warnings.length} 条提醒` : '';
    console.log(
      errors.length ? `文档检查：${files} 个文件，${errors.length} 处问题${tail}` : `文档检查通过：${files} 个文件${tail}`,
    );
    return errors.length ? 1 : 0;
  } catch (err) {
    console.error(`✗ 文档检查中止：${err.message}`);
    return 1;
  }
}

if (process.argv[1] && import.meta.url === pathToFileURL(path.resolve(process.argv[1])).href) {
  process.exitCode = runCli(process.argv.slice(2));
}
