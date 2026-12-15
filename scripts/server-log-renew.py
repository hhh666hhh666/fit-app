"""宿主留期复核。只读 MySQL 元数据，应用只读证明，失效后不补录。"""
import hashlib
import json
import os
import re
import stat
import subprocess
import sys
import tempfile
import time
from dataclasses import dataclass, replace
from pathlib import Path

ROOT = Path("/srv/fit-app")
SCRIPTS = Path(__file__).resolve().parent
DAY = 86400
MONTH = 30 * DAY
BLOCKED = {"ACCESS", "COPIES", "INSTANCE", "PURGE", "EVIDENCE", "PAUSED"}
AUTO = re.compile(r"auto-v1 ([1-9][0-9]{0,11}) ([1-9][0-9]{0,11}) ([1-9][0-9]{0,11}) ([1-9][0-9]{0,11}) ([A-Z]+)\n?")
MANUAL = re.compile(r"recovery-v1 ([1-9][0-9]{0,11}) ([1-9][0-9]{0,11}) 2592000 0 0 0 0 0 0\n?")


class Stop(Exception):
    """只带白名单原因码，不转发命令输出。"""


@dataclass(frozen=True)
class Proof:
    approved: int
    issued: int
    expires: int
    checked: int
    code: str

    def line(self):
        return f"auto-v1 {self.approved} {self.issued} {self.expires} {self.checked} {self.code}\n"


def secure(path, limit=256):
    info = path.lstat()
    if (not stat.S_ISREG(info.st_mode) or info.st_uid != os.geteuid()
            or stat.S_IMODE(info.st_mode) != 0o600 or info.st_size > limit):
        raise Stop("EVIDENCE")
    return path.read_bytes()


def publish(path, data):
    with tempfile.NamedTemporaryFile(dir=path.parent, delete=False) as out:
        try:
            out.write(data if isinstance(data, bytes) else data.encode("ascii"))
            out.flush()
            os.fsync(out.fileno())
            os.replace(out.name, path)
        finally:
            Path(out.name).unlink(missing_ok=True)


def command(args, *, env=None, sql=None):
    result = subprocess.run(args, input=sql, env=env, timeout=12, check=True,
                            stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, text=True)
    return result.stdout.splitlines()


# 权限与副本分别取摘要。无论是否临近续期，发现变化均须人工确认。
QUERY = """
SELECT @@server_uuid,@@global.max_binlog_size,@@global.log_bin,@@global.binlog_format,
 @@global.binlog_expire_logs_auto_purge,@@global.binlog_expire_logs_seconds,
 @@global.general_log,@@global.slow_query_log,
 (SELECT COUNT(*) FROM performance_schema.replication_connection_configuration),
 (SELECT COUNT(*) FROM information_schema.processlist WHERE COMMAND LIKE 'Binlog Dump%'),
 (SELECT COUNT(*) FROM information_schema.plugins WHERE plugin_status='ACTIVE'
   AND (plugin_name LIKE '%audit%' OR plugin_name LIKE '%backup%')),
 (SELECT COUNT(*) FROM information_schema.processlist WHERE user='root' AND host NOT LIKE 'localhost%'),
 (SELECT COUNT(*) FROM mysql.user WHERE user IN ('fit_service','quizzy_service')
    AND host='%' AND account_locked='N'),
 (SELECT COUNT(*) FROM information_schema.user_privileges WHERE privilege_type<>'USAGE'
    AND grantee NOT IN (SELECT CONCAT(QUOTE(User),'@',QUOTE(Host)) FROM mysql.user
      WHERE User='root' OR account_locked='Y')),
 (SELECT COUNT(*) FROM mysql.role_edges), @@global.mandatory_roles='', @@global.partial_revokes=0,
 (SELECT VARIABLE_VALUE FROM performance_schema.global_status WHERE VARIABLE_NAME='Uptime');
SELECT User, Host, account_locked FROM mysql.user ORDER BY User,Host;
SELECT * FROM information_schema.user_privileges ORDER BY grantee,privilege_type;
SELECT * FROM information_schema.schema_privileges ORDER BY grantee,table_schema,privilege_type;
SELECT * FROM information_schema.table_privileges ORDER BY grantee,table_schema,table_name,privilege_type;
SELECT * FROM information_schema.column_privileges ORDER BY grantee,table_schema,table_name,column_name,privilege_type;
SELECT * FROM mysql.global_grants ORDER BY user,host,priv;
SELECT 'SHARDS';
SHOW BINARY LOGS;
"""


def digest(data):
    return hashlib.sha256(data).hexdigest()


def inspect(now):
    tasks = command(["crontab", "-l"])
    backup = hashlib.sha256()
    for task in sorted(t for t in tasks if "backup" in t and not t.startswith("#")):
        backup.update(task.encode())
    scripts = ["backup-mysql.sh", "backup-system-mysql.sh", "backup-to-oss.sh", "backup-uploads.sh"]
    if any("backup-monitored.sh" in task and not task.startswith("#") for task in tasks):
        scripts.append("backup-monitored.sh")
    for name in scripts:
        script = SCRIPTS / name
        if not script.is_file() or script.is_symlink():
            raise Stop("COPIES")
        backup.update(script.read_bytes())
    keys = [line.split(b"=", 1)[1] for line in secure(ROOT / ".env", 65536).splitlines()
            if line.startswith(b"MYSQL_ROOT_PASSWORD=")]
    if len(keys) != 1 or not keys[0]:
        raise Stop("ACCESS")
    rows = command(["docker", "exec", "-i", "-e", "MYSQL_PWD", "quizzy-mysql",
                    "mysql", "--no-defaults", "-BN", "--connect-timeout=3", "-uroot"],
                   env={**os.environ, "MYSQL_PWD": os.fsdecode(keys[0])}, sql=QUERY)
    fields = rows[0].split("\t")
    if len(fields) != 18 or not fields[0] or int(fields[-1]) <= 0:
        raise Stop("EVIDENCE")
    if fields[2:11] != ["1", "ROW", "1", str(MONTH), "0", "0", "0", "0", "0"]:
        raise Stop("COPIES")
    if fields[11:17] != ["0", "2", "0", "0", "1", "1"]:
        raise Stop("ACCESS")
    sep = rows.index("SHARDS")
    files = [row.split("\t")[0] for row in rows[sep+1:]]
    if not files or not all(re.fullmatch(r"binlog\.[0-9]+", f) for f in files):
        raise Stop("EVIDENCE")
    meta = command(["docker", "exec", "quizzy-mysql", "stat", "-c", "%W %Y %s",
                    *["/var/lib/mysql/" + f for f in files]])
    # 文件名、创建时间、最后修改、字节数。只读属性，不读恢复日志内容。
    shards = {name: list(map(int, line.split())) for name, line in zip(files, meta, strict=True)}
    if any(not 0 < born <= modified <= now + 30 or size < 0
           for born, modified, size in shards.values()):
        raise Stop("EVIDENCE")
    return dict(instance=digest(fields[0].encode()), limit=int(fields[1]),
                access=digest("\n".join(rows[1:sep]).encode()), copies=backup.hexdigest(),
                started=now - int(fields[-1]), active=files[-1], shards=shards)


def compare(current, previous, now):
    if previous:
        if not previous["shards"] or previous["active"] not in previous["shards"]:
            raise Stop("EVIDENCE")
        for key, reason in (("instance", "INSTANCE"), ("limit", "INSTANCE"),
                            ("access", "ACCESS"), ("copies", "COPIES")):
            if current[key] != previous[key]:
                raise Stop(reason)
        old = previous["shards"]
        if int(current["active"].split(".")[1]) < int(previous["active"].split(".")[1]):
            raise Stop("EVIDENCE")
        for name, data in current["shards"].items():
            if name in old and (data[0] != old[name][0] or data[2] < old[name][2]
                                or (name != previous["active"] and data != old[name])):
                raise Stop("EVIDENCE")
    active_since = current["shards"][current["active"]][0]
    for name, (_, modified, _) in current["shards"].items():
        if name == current["active"] or modified + MONTH > now:
            continue
        # 到期后已有自然轮转或启动机会仍未消失。不得用本次复核时间重置等待。
        if (not previous or name not in previous["shards"]
                or max(active_since, current["started"]) >= modified + MONTH):
            raise Stop("PURGE")


def clean(directory, now):
    if not stat.S_ISREG((directory / "db-required").lstat().st_mode):
        return False
    for name, offset in (("file", 0), ("db", 300)):
        task, plan, end, success, code, count = secure(directory / name).decode("ascii").split()
        if (task != name or code != "OK" or end != success or int(count) < 0
                or int(plan) % 3600 != offset or not 0 < int(plan) <= int(end) <= now
                or now >= int(plan) + 6900 - offset):
            return False
    return True


def verify(root, proof, now, enable):
    snapshot = root / "log-renewal.json"
    previous = None
    if not enable:
        try:
            previous = json.loads(secure(snapshot, 1048576))
            if previous["approved"] != proof.approved or previous["checked"] != proof.checked:
                raise Stop("EVIDENCE")
        except (OSError, ValueError, KeyError, TypeError):
            raise Stop("EVIDENCE") from None
    current = inspect(now)
    compare(current, previous, now)
    try:
        if not clean(root / "log-status", now):
            raise Stop("CLEANUP")
    except (OSError, ValueError):
        raise Stop("CLEANUP") from None
    renewed = proof.expires - now < 7 * DAY
    updated = replace(proof, checked=now, code="OK")
    if renewed:
        updated = replace(updated, issued=now, expires=now + MONTH)
    current.update(checked=now, approved=proof.approved)
    return updated, current


def commit(root, path, raw, updated, inventory):
    # 锁内先确认扫描所依据的证明未撤销或替换，再发布清单。只写状态码时不动清单。
    if secure(path) != raw:
        raise Stop("EVIDENCE")
    if inventory is None:
        publish(path, updated.line())
        return

    snapshot = root / "log-renewal.json"
    previous = secure(snapshot, 1048576) if os.path.lexists(snapshot) else None
    publish(snapshot, json.dumps(inventory, sort_keys=True))
    try:
        if secure(path) != raw:
            raise Stop("EVIDENCE")
        publish(path, updated.line())
    except Exception:
        # 保留上一次成功记录。若宿主中途崩溃，下一次复核仍会拒绝不匹配的清单。
        if previous is None:
            snapshot.unlink()
        else:
            publish(snapshot, previous)
        raise


def run(root, mode, now):
    path = root / "log-status" / "retention"
    enable = mode == "--enable"
    if mode == "--cron" and not os.path.lexists(path):
        return "OFF"
    raw = secure(path)
    if enable:
        match = MANUAL.fullmatch(raw.decode("ascii"))
        if not match:
            raise Stop("EVIDENCE")
        issued, expires = map(int, match.groups())
        if not issued <= now < expires <= issued + MONTH:
            raise Stop("EVIDENCE")
        proof = Proof(now, issued, expires, issued, "OK")
    else:
        if mode == "--cron" and not raw.startswith(b"auto-v1"):
            return "OFF"
        match = AUTO.fullmatch(raw.decode("ascii"))
        if not match:
            raise Stop("EVIDENCE")
        proof = Proof(*map(int, match.groups()[:4]), match[5])
        if proof.code in BLOCKED:
            return proof.code
        if (proof.code not in ("OK", "CLEANUP", "RETRY")
                or not proof.issued < proof.expires <= proof.issued + MONTH
                or max(proof.issued, proof.approved) > proof.checked):
            raise Stop("EVIDENCE")
        if mode == "--cron" and proof.code == "OK" and 0 <= now - proof.checked < DAY:
            return "SKIP"
    inventory = None
    try:
        if mode == "--pause":
            raise Stop("PAUSED")
        if now < proof.checked:
            raise Stop("EVIDENCE")
        updated, inventory = verify(root, proof, now, enable)
    except Stop as error:
        updated = replace(proof, code=str(error))
    except (subprocess.SubprocessError, OSError):
        updated = proof if proof.code == "CLEANUP" else replace(proof, code="RETRY")
    except (ValueError, IndexError, TypeError, KeyError):
        updated = replace(proof, code="EVIDENCE")
    if enable and updated.code in ("CLEANUP", "RETRY"):
        raise Stop(updated.code)
    if enable and updated.code != "OK":
        updated = replace(updated, approved=updated.issued)
    commit(root, path, raw, updated, inventory)
    return updated.code


def main():
    import fcntl
    os.umask(0o077)
    if len(sys.argv) != 2 or sys.argv[1] not in ("--cron", "--enable", "--pause", "--check"):
        return 2
    try:
        with open("/run/fit-app-log-renew.lock", "a") as lock:
            fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
            directory = ROOT / "log-status"
            if sys.argv[1] == "--cron" and not os.path.lexists(directory):
                return 0
            info = directory.lstat()
            if not stat.S_ISDIR(info.st_mode) or stat.S_IMODE(info.st_mode) != 0o700 or info.st_uid != os.geteuid():
                raise Stop("EVIDENCE")
            result = run(ROOT, sys.argv[1], int(time.time()))
            if result in ("SKIP", "OFF"):
                return 0
            print("fit-app retention", int(time.time()), sys.argv[1], result)
            return 0 if result == "OK" or (sys.argv[1] == "--pause" and result == "PAUSED") else 1
    except (OSError, ValueError, Stop):
        print("fit-app retention check failed", file=sys.stderr)
        return 1


if __name__ == "__main__":
    sys.exit(main())
