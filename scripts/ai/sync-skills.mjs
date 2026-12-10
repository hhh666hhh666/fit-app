#!/usr/bin/env node
/**
 * 将仓库 .agents/skills/ 下的技能同步到 Claude Code 项目级目录 .claude/skills/（该目录不进仓库）。
 * Antigravity 通过 .agents/skills.json 直接读取 .agents/skills/；Codex 按需直接读取 .agents/skills/<名>/SKILL.md。
 *
 * 用法：
 *   node <scriptsDir>/sync-skills.mjs                    同步技能（保留同名未托管本地技能）
 *   node <scriptsDir>/sync-skills.mjs --check            仅校验一致性，有待同步/删除/冲突时返回退出码 1
 *   node <scriptsDir>/sync-skills.mjs --adopt <技能名>   显式接管同名本地技能（可多次指定）
 *   node <scriptsDir>/sync-skills.mjs --root <目录>      非 Git 目录下显式指定仓库根目录
 *
 * 安全约束：
 * - 在计划与执行前均校验源目录、目标目录、清单文件与子技能目录的真实物理路径（realpath），
 *   遇到符号链接 / Windows junction 导致的源与目标重叠或越界时立即中止，绝不删除源技能或目标外文件；
 * - 遇到同名但未登记在 .repo-skills.json 中的本地技能时，记入 clash 并保留本地内容不覆盖。
 */
import { execFileSync } from 'node:child_process';
import { createHash } from 'node:crypto';
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';

export const MANIFEST = '.repo-skills.json';
const SCRIPT_DIR = path.dirname(fileURLToPath(import.meta.url));

/** 优先以 Git 工作树根目录定位（兼容关联 worktree 的 .git 文件，不被 scripts/skills/ 误导）。 */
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
    // 非 Git 目录时回退到脚本上级目录
  }
  return path.resolve(startDir, '..');
}

/** 校验技能名必须是合法的单层目录名，不含路径分隔符、相对跳转或控制字符。 */
export function isSafeSkillName(name) {
  if (typeof name !== 'string' || !name.length) return false;
  if (name === '.' || name === '..' || name === MANIFEST) return false;
  if (/[\\/\0\r\n]/.test(name)) return false;
  if (/[\x00-\x1f]/.test(name)) return false;
  if (path.basename(name) !== name || path.posix.basename(name) !== name) return false;
  return true;
}

/** b 等于 a 或在 a 里面。不同盘符时 path.relative 返回绝对路径，视为不在里面。 */
export function within(a, b, p = path) {
  const normA = p === path && process.platform === 'win32' ? a.toLowerCase() : a;
  const normB = p === path && process.platform === 'win32' ? b.toLowerCase() : b;
  const rel = p.relative(normA, normB);
  return rel === '' || (rel !== '..' && !rel.startsWith(`..${p.sep}`) && !p.isAbsolute(rel));
}

/** 解析路径的真实物理位置：若路径末端尚不存在，沿父级找到最近存在的祖先做 realpathSync 后再拼回。 */
export function resolveRealPath(targetPath) {
  let cur = path.resolve(targetPath);
  const tail = [];
  for (;;) {
    try {
      const real = fs.realpathSync(cur);
      return tail.length ? path.join(real, ...tail.reverse()) : real;
    } catch (err) {
      if (err.code !== 'ENOENT' && err.code !== 'ENOTDIR') throw err;
      const parent = path.dirname(cur);
      if (parent === cur) return path.resolve(targetPath);
      tail.push(path.basename(cur));
      cur = parent;
    }
  }
}

/** 校验目标目录真实路径位于项目真实根目录内，且项目内的目标父目录链不含符号链接或 junction。 */
export function assertTargetWithinRoot(root, target) {
  const realRoot = resolveRealPath(root);
  const realTarget = resolveRealPath(target);
  if (realTarget === realRoot || !within(realRoot, realTarget)) {
    throw new Error(`目标目录真实路径越过项目根目录边界（可能存在父目录符号链接或 junction）：${realTarget} 不在 ${realRoot} 内`);
  }
  const absRoot = path.resolve(root);
  const absTarget = path.resolve(target);
  if (!within(absRoot, absTarget) || absRoot === absTarget) {
    throw new Error(`目标目录词法路径越过项目根目录边界：${absTarget} 不在 ${absRoot} 内`);
  }
  const relSegments = path.relative(absRoot, absTarget).split(path.sep).filter(Boolean);
  let cur = absRoot;
  for (const seg of relSegments) {
    cur = path.join(cur, seg);
    try {
      if (fs.lstatSync(cur).isSymbolicLink()) {
        throw new Error(`项目内目标目录或其父目录为符号链接或 junction，已中止同步：${cur}`);
      }
    } catch (err) {
      if (err.code !== 'ENOENT') throw err;
    }
  }
  return { realRoot, realTarget };
}

/** 校验源目录与目标目录在词法路径与真实物理路径（穿透 symlink / junction）上均不重叠。 */
export function assertPathsDisjoint(source, target, root = null) {
  if (root) assertTargetWithinRoot(root, target);
  const absSource = path.resolve(source);
  const absTarget = path.resolve(target);
  if (within(absSource, absTarget) || within(absTarget, absSource)) {
    throw new Error(`目标目录与源目录重叠：${absTarget} <-> ${absSource}`);
  }
  const realSource = resolveRealPath(absSource);
  const realTarget = resolveRealPath(absTarget);
  if (within(realSource, realTarget) || within(realTarget, realSource)) {
    throw new Error(`目标目录与源目录真实路径重叠（可能存在符号链接或 junction）：${realTarget} <-> ${realSource}`);
  }
  return { absSource, absTarget, realSource, realTarget };
}

/** 校验目标技能路径在词法与真实物理边界上均严格位于 target 直接子目录内，且不指向外部或源目录。 */
export function resolveSafeSkillPath(target, name, source = null) {
  if (!isSafeSkillName(name)) {
    throw new Error(`非法技能名（仅允许单层目录名）：${JSON.stringify(name)}`);
  }
  const base = path.resolve(target);
  const dest = path.resolve(base, name);
  if (dest === base || !within(base, dest) || path.dirname(dest) !== base) {
    throw new Error(`技能目标路径越界：${name} -> ${dest}`);
  }
  const realBase = resolveRealPath(base);
  const realDest = resolveRealPath(dest);
  if (realDest === realBase || !within(realBase, realDest) || path.dirname(realDest) !== realBase) {
    throw new Error(`技能真实路径越过目标目录边界：${name} -> ${realDest}`);
  }
  if (source) {
    const realSource = resolveRealPath(source);
    if (within(realSource, realDest) || within(realDest, realSource)) {
      throw new Error(`技能目标真实路径与源目录重叠：${name} -> ${realDest}`);
    }
  }
  try {
    if (fs.lstatSync(dest).isSymbolicLink()) {
      throw new Error(`目标技能路径为符号链接或 junction，已中止同步：${dest}`);
    }
  } catch (err) {
    if (err.code !== 'ENOENT') throw err;
  }
  return dest;
}

/** 校验清单文件路径严格位于目标目录内且本身不是符号链接。 */
function resolveSafeManifestPath(target, source = null) {
  const manifestPath = path.resolve(target, MANIFEST);
  const realTarget = resolveRealPath(target);
  try {
    const st = fs.lstatSync(manifestPath);
    if (st.isSymbolicLink()) {
      throw new Error(`清单文件 ${MANIFEST} 为符号链接，已中止同步：${manifestPath}`);
    }
  } catch (err) {
    if (err.code !== 'ENOENT') throw err;
    return manifestPath;
  }
  const realManifest = resolveRealPath(manifestPath);
  if (path.dirname(realManifest) !== realTarget) {
    throw new Error(`清单文件真实路径越过目标目录边界：${realManifest}`);
  }
  if (source) {
    const realSource = resolveRealPath(source);
    if (within(realSource, realManifest)) {
      throw new Error(`清单文件真实路径落入源目录内：${realManifest}`);
    }
  }
  return manifestPath;
}

/** 源目录下含 SKILL.md 的子目录；按小写查重（兼容大小写不敏感文件系统）。 */
export function listSkills(source) {
  if (!fs.existsSync(source)) return [];
  const names = fs
    .readdirSync(source, { withFileTypes: true })
    .filter((d) => d.isDirectory() && fs.existsSync(path.join(source, d.name, 'SKILL.md')))
    .map((d) => d.name)
    .sort();
  const seen = new Map();
  for (const n of names) {
    if (!isSafeSkillName(n)) throw new Error(`源目录包含非法技能名：${JSON.stringify(n)}`);
    const key = n.toLowerCase();
    if (seen.has(key)) throw new Error(`技能名仅差大小写：${seen.get(key)}、${n}`);
    seen.set(key, n);
  }
  return names;
}

function filesOf(dir, base = dir) {
  const out = [];
  for (const d of fs.readdirSync(dir, { withFileTypes: true })) {
    const p = path.join(dir, d.name);
    if (d.isDirectory()) out.push(...filesOf(p, base));
    else if (d.isFile()) out.push(path.relative(base, p).split(path.sep).join('/'));
  }
  return out.sort();
}

/** 目录内容哈希：路径统一用 /，文本换行统一成 \n；含 NUL 字节按二进制原样计算。 */
export function hashDir(dir) {
  const h = createHash('sha256');
  for (const rel of filesOf(dir)) {
    const buf = fs.readFileSync(path.join(dir, rel));
    const data = buf.includes(0) ? buf : buf.toString('utf8').replace(/\r\n/g, '\n');
    h.update(rel).update('\0').update(data).update('\0');
  }
  return h.digest('hex');
}

/**
 * 严格读取并验证 .repo-skills.json 清单：
 * - 文件不存在时返回空无原型字典（Object.create(null)）；
 * - JSON 损坏、结构非法、清单为符号链接、包含不安全技能名或越界路径时抛出明确错误并中止同步。
 */
export function readManifest(target, source = null) {
  const manifestPath = resolveSafeManifestPath(target, source);
  if (!fs.existsSync(manifestPath)) return Object.create(null);

  let parsed;
  try {
    parsed = JSON.parse(fs.readFileSync(manifestPath, 'utf8'));
  } catch (err) {
    throw new Error(`清单 ${MANIFEST} JSON 解析失败：${err.message}`);
  }
  if (!parsed || typeof parsed !== 'object' || Array.isArray(parsed)) {
    throw new Error(`清单 ${MANIFEST} 格式无效：根节点必须是对象`);
  }
  const rawSkills = parsed.skills;
  if (!rawSkills || typeof rawSkills !== 'object' || Array.isArray(rawSkills)) {
    throw new Error(`清单 ${MANIFEST} 格式无效：skills 字段必须是对象`);
  }

  const clean = Object.create(null);
  for (const [name, hash] of Object.entries(rawSkills)) {
    resolveSafeSkillPath(target, name, source);
    if (typeof hash !== 'string' || !hash.length) {
      throw new Error(`清单 ${MANIFEST} 记录无效：技能 ${JSON.stringify(name)} 缺少合法哈希`);
    }
    clean[name] = hash;
  }
  return clean;
}

/** 删除目录；Windows 文件锁或只读属性时自动重试。 */
function removeDir(dir) {
  try {
    fs.rmSync(dir, { recursive: true, force: true, maxRetries: 5, retryDelay: 100 });
  } catch (err) {
    if (err.code !== 'EPERM' && err.code !== 'EACCES') throw err;
    for (const rel of filesOf(dir)) fs.chmodSync(path.join(dir, rel), 0o666);
    fs.rmSync(dir, { recursive: true, force: true, maxRetries: 5, retryDelay: 100 });
  }
}

function pathCompareKey(p) {
  return process.platform === 'win32' ? p.toLowerCase() : p;
}

/**
 * 计算同步计划（校验词法与真实物理路径，清单与哈希均用无原型对象 + Object.hasOwn）：
 * - copy：需要新建、更新、大小写重命名或显式接管（adopt）的技能；
 * - remove：仓库已移除或仅改名大小写前的旧托管技能；
 * - clash：与仓库技能同名、但未登记在清单中的本地技能（保留本地内容，不自动覆盖）；
 * - adopted：本次通过 options.adopt 显式接管的同名本地技能。
 */
export function planSync(source, target, options = {}) {
  const root = options.root ?? null;
  assertPathsDisjoint(source, target, root);
  const adoptList = options.adopt ?? [];
  for (const name of adoptList) resolveSafeSkillPath(target, name, source);
  const adoptSet = new Set(adoptList);

  const manifest = readManifest(target, source);
  const skills = listSkills(source);
  const hashes = Object.create(null);
  for (const n of skills) {
    resolveSafeSkillPath(target, n, source);
    hashes[n] = hashDir(path.join(source, n));
  }

  // 用实际物理路径索引已托管的现有目录，兼容 Windows 等大小写不敏感文件系统上的纯大小写重命名（如 notes -> Notes）
  const manifestByRealPath = new Map();
  for (const oldName of Object.keys(manifest)) {
    const oldDest = path.resolve(target, oldName);
    if (fs.existsSync(oldDest)) {
      manifestByRealPath.set(pathCompareKey(resolveRealPath(oldDest)), oldName);
    }
  }
  const diskNames = fs.existsSync(target) ? new Set(fs.readdirSync(target)) : new Set();

  const copy = [];
  const clash = [];
  const adopted = [];
  for (const n of skills) {
    const dest = resolveSafeSkillPath(target, n, source);
    if (!fs.existsSync(dest)) {
      copy.push(n);
    } else if (Object.hasOwn(manifest, n)) {
      if (!diskNames.has(n) || manifest[n] !== hashes[n] || hashDir(dest) !== hashes[n]) {
        copy.push(n);
      }
    } else {
      const prevManaged = manifestByRealPath.get(pathCompareKey(resolveRealPath(dest)));
      if (prevManaged) {
        // 磁盘上的现有目录属于本脚本先前托管的旧大小写名：直接归入 copy（旧名将进 remove，先删后拷一次收敛）
        copy.push(n);
      } else if (adoptSet.has(n)) {
        adopted.push(n);
        copy.push(n);
      } else {
        clash.push(n);
      }
    }
  }
  const remove = Object.keys(manifest).filter((n) => !Object.hasOwn(hashes, n));
  return { copy, remove, clash, adopted, hashes };
}

export function applySync(source, target, plan, options = {}) {
  const root = options.root ?? null;
  // 执行任何写入或删除前再次校验真实物理路径重叠与项目内边界
  assertPathsDisjoint(source, target, root);
  const manifestPath = resolveSafeManifestPath(target, source);
  // 先删 remove 再删 copy（保证纯大小写重命名先清除旧名再写入准确大小写的新名）
  const targetsToRemove = [...plan.remove, ...plan.copy].map((n) => resolveSafeSkillPath(target, n, source));
  const copyPairs = plan.copy.map((n) => [path.join(source, n), resolveSafeSkillPath(target, n, source)]);

  fs.mkdirSync(target, { recursive: true });
  // 创建目录后再复核一次真实路径边界与不重叠
  assertPathsDisjoint(source, target, root);
  for (const dest of targetsToRemove) removeDir(dest);
  for (const [srcDir, destDir] of copyPairs) fs.cpSync(srcDir, destDir, { recursive: true });

  const clashSet = new Set(plan.clash);
  const managed = Object.create(null);
  for (const n of Object.keys(plan.hashes)) {
    if (!clashSet.has(n)) managed[n] = plan.hashes[n];
  }
  fs.writeFileSync(manifestPath, `${JSON.stringify({ skills: managed }, null, 2)}\n`);
}

function parseArgs(argv) {
  const args = { check: false, adopt: [], root: null, skillsDir: '.agents/skills' };
  for (let i = 0; i < argv.length; i++) {
    const a = argv[i];
    if (a === '--check') args.check = true;
    else if (a === '--adopt' && argv[i + 1]) args.adopt.push(argv[++i]);
    else if (a === '--root' && argv[i + 1]) args.root = argv[++i];
    else if (a === '--skills-dir' && argv[i + 1]) args.skillsDir = argv[++i];
  }
  return args;
}

export function runCli(argv, startDir = SCRIPT_DIR) {
  try {
    const args = parseArgs(argv);
    const root = findRepoRoot(startDir, args.root);
    const source = path.resolve(root, args.skillsDir);
    const target = path.join(root, '.claude', 'skills');
    const plan = planSync(source, target, { adopt: args.adopt, root });
    const shown = path.relative(root, target).split(path.sep).join('/');

    for (const n of plan.adopted) console.warn(`已按 --adopt 显式接管同名本地技能：${shown}/${n}`);
    for (const n of plan.clash) {
      console.warn(`发现同名未托管本地技能，已保留本地内容不覆盖：${shown}/${n}（如需接管请运行 --adopt ${n}）`);
    }

    if (args.check) {
      if (!plan.copy.length && !plan.remove.length && !plan.clash.length) {
        console.log(`${shown} 与 ${args.skillsDir}/ 一致（${Object.keys(plan.hashes).length} 个技能）`);
        return 0;
      }
      console.error(
        `${shown} 未对齐：待更新 ${plan.copy.join('、') || '无'}；待删除 ${plan.remove.join('、') || '无'}；本地冲突 ${plan.clash.join('、') || '无'}。`,
      );
      return 1;
    }

    applySync(source, target, plan, { root });
    const managedCount = Object.keys(plan.hashes).length - plan.clash.length;
    console.log(
      `已同步到 ${shown}：更新 ${plan.copy.length} 个，删除 ${plan.remove.length} 个，冲突保留 ${plan.clash.length} 个，已托管 ${managedCount} 个技能`,
    );
    return 0;
  } catch (err) {
    console.error(`✗ 技能同步中止：${err.message}`);
    return 1;
  }
}

if (process.argv[1] && import.meta.url === pathToFileURL(path.resolve(process.argv[1])).href) {
  process.exitCode = runCli(process.argv.slice(2));
}
