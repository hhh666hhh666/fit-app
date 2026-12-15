import { execFileSync } from 'node:child_process';
import { createHash } from 'node:crypto';
import { readFileSync } from 'node:fs';
import { setTimeout as sleep } from 'node:timers/promises';
import { cli, command } from './preflight.mjs';
import { readRemote, remoteRefs, sha, text, versionOf } from './release-lib.mjs';
import { watchRelease } from './watch-release.mjs';

const site = 'https://fit.11-2.cn';

export async function hostStatus(backup, query = command) {
  if (backup && !/^fit_app-\d{8}-\d{6}\.sql\.gz$/.test(backup)) throw Error('备份文件名无效');
  const input = readFileSync(new URL('./release-probe.py', import.meta.url), 'utf8').replaceAll('\r\n', '\n');
  const runtime = 'if [ -e /srv/fit-app/runtime ] || [ -L /srv/fit-app/runtime ]; then ' +
    'py=/srv/fit-app/runtime/python/bin/python3; else py=python3; fi; exec "$py" -IB -';
  // 新后端的第一条心跳可能要等到下一分钟，其他失败立即报告。
  for (let i = 0; ; i++) {
    const host = await readRemote('生产只读探测', () => JSON.parse(query('ssh',
      ['-o', 'BatchMode=yes', '-o', 'ConnectTimeout=12', 'aliyun', runtime, ...(backup ? [backup] : [])],
      { input })));
    if (backup && host.error === 'HEARTBEAT' && i < 4) { await sleep(20000); continue; }
    if (host.error || !host.healthy || (backup && host.backup !== backup)) {
      throw Error('生产验收未通过 ' + (host.error || 'BACKUP'));
    }
    return host;
  }
}

function download(path) {
  return readRemote('公网资源 ' + path, () => execFileSync('curl',
    ['--fail', '--silent', '--max-time', '30', '--proto', '=https', site + path],
    { maxBuffer: 32 * 1024 * 1024, timeout: 35000, windowsHide: true }));
}

export async function publicStatus(version, head, get = download) {
  const expected = versionOf(version) + '-' + sha(head).slice(0, 7);
  for (const prefix of ['/', '/admin/']) {
    const html = (await get(prefix)).toString();
    const entry = html.match(/<script\b[^>]*\bsrc="((?:\/admin)?\/assets\/[\w.-]+\.js)"/)?.[1];
    if (!entry?.startsWith(prefix + 'assets/')) throw Error('网页入口异常 ' + prefix);
    const script = (await get(entry)).toString();
    if (!script.includes('"' + version + '"') && !script.includes("'" + version + "'")) {
      throw Error('网页版本与标签不符 ' + prefix);
    }
  }
  const manifest = JSON.parse(await get('/web/version.json'));
  const path = '/web/web-' + expected + '.zip';
  if (manifest.version !== expected || manifest.url !== path) throw Error('Android 清单版本或路径不符');
  const zip = await get(path);
  const hash = createHash('sha256').update(zip).digest('hex');
  if (hash !== manifest.sha256 || zip.length < 22 || zip.readUInt32LE(0) !== 0x04034b50 ||
      zip.readUInt32LE(zip.length - 22) !== 0x06054b50 || !zip.includes('index.html')) {
    throw Error('Android ZIP 结构或 SHA-256 校验失败');
  }
  return { web: version, admin: version, android: expected, sha256: hash, bytes: zip.length };
}

export async function verifyRelease({ version, head, timeout }, evidence) {
  version = versionOf(version);
  const target = remoteRefs().tags[version];
  if (!target || (head && target !== sha(head))) throw Error('未找到匹配的远端标签');
  const release = evidence || await watchRelease({ tag: 'v' + version, head: target, timeout });
  if (!release.restored || !release.backup || release.head !== target) throw Error('缺少本次发布的恢复证据');
  const { scripts, ...host } = await hostStatus(release.backup);
  if (host.version !== version) throw Error('主机版本不符');
  const client = await publicStatus(version, target);
  return { release, host, client };
}

cli(import.meta.url, { version: text, head: text, timeout: text }, verifyRelease);
