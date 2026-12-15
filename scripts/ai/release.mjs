import { cli, git } from './preflight.mjs';
import { flag, noConcurrentRelease, remoteRefs, text, versionOf } from './release-lib.mjs';
import { buildFlags, checkBackupScripts, releasePreflight } from './release-preflight.mjs';
import { checkVersion, prepare, prepareOptions, releaseState, subject } from './prepare-release.mjs';
import { watchPush, watchRelease } from './watch-release.mjs';
import { hostStatus, publicStatus, verifyRelease } from './verify-release.mjs';

async function guard(commit, previous, target, version) {
  const host = await hostStatus();
  if (host.version !== previous) throw Error('生产环境已变化，请先核对版本');
  checkBackupScripts(host, commit);
  await publicStatus(previous, target);
  const flags = await buildFlags();
  await noConcurrentRelease();
  const refs = remoteRefs();
  if (refs.latest !== previous || refs.tags[previous] !== target || refs.tags[version]) {
    throw Error('远端版本已变化，停止写入');
  }
  return { master: refs.master, flags };
}

export function assertCheckout(branch, head, tree) {
  if (git('branch', '--show-current') !== branch || git('rev-parse', 'HEAD') !== head ||
      git('rev-parse', 'HEAD^{tree}') !== tree || git('status', '--porcelain')) {
    throw Error('发布分支、提交或已验证内容已变化');
  }
}

export function pushTag(version, head) {
  const tag = 'v' + version, ref = 'refs/tags/' + tag;
  if (!git('tag', '--list', tag)) git('tag', '-a', tag, head, '-m', subject(version));
  if (git('cat-file', '-t', ref) !== 'tag' || git('rev-parse', ref + '^{commit}') !== head) {
    throw Error('本地同名标签指向不同对象，请人工核对');
  }
  git('push', '--no-follow-tags', 'origin', git('rev-parse', ref) + ':' + ref);
}

// 恢复依据是实际文件树、主线提交和远端标签。任何网络写入结果不明均退出，不重放。
const live = { refs: remoteRefs, guard, prepare, state: releaseState, assertCheckout, pushTag,
  git, checkVersion, ci: watchPush, monitor: watchRelease, accept: verifyRelease, plan: releasePreflight };

export async function release(options, io = live) {
  const { apply, resume, plan, verify, timeout } = options;
  if ([plan, resume, verify].filter(Boolean).length > 1 || (apply && (verify || plan)) ||
      ((resume || verify) && options.version) || (timeout && !/^[1-9]\d{0,4}$/.test(timeout))) {
    throw Error('发布参数冲突或超时无效');
  }
  if (verify) return io.accept({ version: versionOf(verify), timeout });
  if (!apply && !resume) return io.plan({ version: options.version && versionOf(options.version) });
  const version = versionOf(resume || options.version);
  const refs = io.refs();
  if (refs.tags[version]) {
    if (!resume) throw Error('标签已存在，请使用 --verify 或 --resume');
    // 即使带 --apply，已有远端标签也只监控、验收。
    return io.accept({ version, head: refs.tags[version], timeout });
  }
  const state = io.state(version, !!resume, refs);
  const { branch, base, head, committed } = state;
  if (!apply) return { version, branch, head, base, dryRun: true, committed, pushed: committed && head === refs.master };
  const precheck = () => io.guard(head, refs.latest, refs.tags[refs.latest], version);
  const start = await precheck();
  if (start.master !== refs.master) throw Error('发布前主线已变化');
  const env = Object.fromEntries(Object.keys(start.flags).map(key => [key, process.env[key]]));
  let result;
  try {
    Object.assign(process.env, start.flags);
    result = await io.prepare({ ...options, version }, state);
  } finally {
    for (const key of Object.keys(start.flags)) {
      if (env[key] === undefined) delete process.env[key];
      else process.env[key] = env[key];
    }
  }
  const tree = result.verified.tree;
  if (!committed) io.git('commit', '-m', subject(version));
  const commit = io.git('rev-parse', 'HEAD');
  io.assertCheckout(branch, commit, tree);
  if (io.git('rev-list', '--parents', '-1', commit) !== commit + ' ' + base) throw Error('发布提交父版本不符');
  const prePush = io.refs();
  if (prePush.latest !== refs.latest || prePush.tags[version]) throw Error('发布期间标签发生变化');
  if (prePush.master !== commit) {
    if (prePush.master !== base) throw Error('主线发生变化');
    io.git('push', '--no-follow-tags', 'origin', commit + ':refs/heads/master');
  }
  console.error(`主线提交 ${commit}，等待 CI`);
  const ci = await io.ci({ head: commit, timeout });
  io.checkVersion(version);
  const final = await precheck();
  if (final.master !== commit || JSON.stringify(start.flags) !== JSON.stringify(final.flags)) {
    throw Error('主线或构建开关已变化，不推送标签');
  }
  io.assertCheckout(branch, commit, tree);
  io.pushTag(version, commit);
  console.error(`已推送 v${version}，中断后用 --resume v${version} 查询`);
  const evidence = await io.monitor({ tag: 'v' + version, head: commit, timeout });
  const accepted = await io.accept({ version, head: commit }, evidence);
  return { version, commit, ci, checks: result.verified.results.length, ...accepted };
}

cli(import.meta.url, { ...prepareOptions, plan: flag, resume: text, verify: text, timeout: text }, release);
