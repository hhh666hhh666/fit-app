"""由发布客户端通过 SSH 标准输入运行，只读本站状态，输出白名单字段。"""
import datetime
import hashlib
import json
from pathlib import Path
import re
import stat
import subprocess
import sys
import time

ROOT = Path('/srv/fit-app')
STATUS = ROOT / 'log-status'
VERSION = r'[0-9]+\.[0-9]+\.[0-9]+'
BACKUP = r'fit_app-[0-9]{8}-[0-9]{6}\.sql\.gz'


def run(*args):
    return subprocess.check_output(args, stderr=subprocess.DEVNULL, timeout=15, text=True).strip()


def require(ok, code):
    if not ok:
        raise ValueError(code)


def read(path, private=False):
    info = path.lstat()
    require(stat.S_ISREG(info.st_mode) and info.st_size <= 256, 'STATUS_FILE')
    if private:
        require(info.st_uid == 0 and stat.S_IMODE(info.st_mode) == 0o600, 'STATUS_PERMISSION')
    return path.read_text(encoding='ascii').strip()


def retention(now):
    raw = read(STATUS / 'retention', True)
    if raw.startswith('auto-v1 '):
        require(re.fullmatch(r'auto-v1( [1-9][0-9]{0,11}){4} OK', raw), 'AUTO_PROOF')
        approved, issued, expires, checked = map(int, raw.split()[1:5])
        require(approved <= now and issued <= checked <= now and now - checked <= 26*3600, 'AUTO_REVIEW')
        mode = 'auto'
    else:
        require(re.fullmatch(r'recovery-v1( [1-9][0-9]{0,11}){2} 2592000( 0){6}', raw), 'MANUAL_PROOF')
        issued, expires = map(int, raw.split()[1:3])
        mode = 'manual'
    require(issued <= now < expires <= issued + 2592000, 'EXPIRED')
    return mode, expires


def image(role, version, running):
    name = 'fit-app-' + role
    ref = 'ghcr.io/hhh666hhh666/' + name + ':' + version
    fmt = '{{.Id}} {{index .RepoDigests 0}} {{index .Config.Labels "io.fit-app.logging"}}'
    if role == 'server':
        fmt += ' {{index .Config.Labels "io.fit-app.audit"}}'
    image_id, digest, *labels = run('docker', 'image', 'inspect', '-f', fmt, ref).split()
    expected = ['server-v1', 'delete-v1'] if role == 'server' else ['web-v1']
    require(labels == expected and re.fullmatch(r'ghcr\.io/hhh666hhh666/' + name + r'@sha256:[a-f0-9]{64}', digest), 'IMAGE')
    if running:
        fmt = '{{.Image}} {{.Config.Image}} {{.State.Status}} {{.RestartCount}} {{.State.StartedAt}}'
        if role == 'server':
            fmt += ' {{.State.Health.Status}}'
        actual, configured, status, count, start, *health = run('docker', 'inspect', '-f', fmt, name).split()
        require(actual == image_id and configured == ref and status == 'running' and count == '0', 'CONTAINER')
        require(role != 'server' or health == ['healthy'], 'BACKEND')
        return digest, int(datetime.datetime.fromisoformat(start.replace('Z', '+00:00')).timestamp()*1000)
    return digest


def backup(filename):
    directory = ROOT / 'backups/db'
    path = directory / filename if filename else max(directory.glob('fit_app-*.sql.gz'), key=lambda p: p.stat().st_mtime)
    require(re.fullmatch(BACKUP, path.name), 'BACKUP_NAME')
    info = path.lstat()
    require(stat.S_ISREG(info.st_mode) and info.st_uid == 0 and info.st_nlink == 1
            and stat.S_IMODE(info.st_mode) == 0o600 and info.st_size > 0, 'BACKUP_PERMISSION')
    run('gzip', '-t', '--', str(path))
    return path.name


def probe(filename):
    require(sys.version_info >= (3, 11), 'PYTHON_RUNTIME')
    now = int(time.time())
    current = read(ROOT / 'compose/.current-version')
    history = (ROOT / 'compose/.version-history').read_text(encoding='ascii').splitlines()
    require(re.fullmatch(VERSION, current) and history[-1] == current, 'VERSION')
    previous = next(v for v in reversed(history) if v != current)
    require(re.fullmatch(VERSION, previous), 'HISTORY')
    images = {role: image(role, current, True) for role in ('web', 'server')}
    fallback = {role: image(role, previous, False) for role in images}
    run('docker', 'exec', 'fit-app-server', 'curl', '-fsS', '--max-time', '5', '-o', '/dev/null',
        'http://127.0.0.1:8080/v3/api-docs')
    for name, offset in [('file', 0), ('db', 300)]:
        kind, plan, end, last, status, count = read(STATUS / name).split()
        require(kind == name and status == 'OK' and end == last and count.isdigit()
                and int(plan) % 3600 == offset and 0 < int(plan) <= int(end) <= now < int(plan)+6900-offset, 'CLEANUP')
    mode, expires = retention(now)
    scripts = {}
    for script in ['backup-mysql', 'backup-system-mysql', 'backup-to-oss', 'backup-uploads', 'backup-monitored']:
        path = ROOT / 'compose/scripts' / (script + '.sh')
        require(stat.S_ISREG(path.lstat().st_mode), 'SCRIPT')
        scripts[script] = hashlib.sha256(path.read_bytes()).hexdigest()
    stamp, generation, version, _, db = read(ROOT / 'log-health/sample').split()
    require(0 <= now-int(stamp) <= 90 and images['server'][1] <= int(generation) <= int(stamp)*1000+999
            and version == current and db == 'OK', 'HEARTBEAT')
    return dict(version=current, rollback=previous, images={k: v[0] for k, v in images.items()},
                rollbackImages=fallback, backup=backup(filename), cleanup='OK', retention=mode,
                expires=expires, scripts=scripts, healthy=True)


if __name__ == '__main__':
    try:
        print(json.dumps(probe(sys.argv[1] if len(sys.argv) > 1 else None)))
    except Exception as error:
        code = str(error)
        print(json.dumps(dict(error=code if re.fullmatch('[A-Z_]+', code) else 'HOST_CHECK')))
