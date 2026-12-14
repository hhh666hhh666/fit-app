"""只在无网络的一次性 MySQL 中验证复核 SQL、文件属性和权限阻断。"""
import importlib.util
import secrets
import subprocess
import time
from pathlib import Path
from unittest.mock import patch

spec = importlib.util.spec_from_file_location("renew", Path(__file__).with_name("server-log-renew.py"))
r = importlib.util.module_from_spec(spec)
spec.loader.exec_module(r)
name = "fit-renew-test-" + secrets.token_hex(6)
command = r.command


def fixture(args, **kwargs):
    if args == ["crontab", "-l"]:
        return []
    assert args[:2] == ["docker", "exec"] and "quizzy-mysql" in args
    args[args.index("quizzy-mysql")] = name
    kwargs.pop("env", None)
    return command(args, **kwargs)


def sql(statement):
    command(["docker", "exec", "-i", name, "mysql", "-uroot"], sql=statement)


subprocess.run(["docker", "run", "--rm", "-d", "--network", "none", "--name", name,
                "-e", "MYSQL_ALLOW_EMPTY_PASSWORD=yes", "mysql:8", "--log-bin=binlog",
                "--binlog-expire-logs-seconds=2592000"], check=True, stdout=subprocess.DEVNULL)
try:
    for _ in range(90):
        if command(["docker", "exec", name, "cat", "/proc/1/comm"]) == ["mysqld"]:
            try:
                sql("SELECT 1;")
                break
            except subprocess.CalledProcessError:
                pass
        time.sleep(1)
    else:
        raise RuntimeError("MySQL startup")
    sql("CREATE USER fit_service@'%',quizzy_service@'%';")
    time.sleep(1)
    with patch.object(r, "command", fixture), patch.object(r, "secure", return_value=b"MYSQL_ROOT_PASSWORD=test"):
        now = int(time.time())
        snapshot = r.inspect(now)
        r.compare(snapshot, None, now)
        sql("GRANT SELECT ON quizzy.* TO quizzy_service@'%';")
        try:
            r.compare(r.inspect(now), snapshot, now)
            raise AssertionError("schema drift")
        except r.Stop as exc:
            assert str(exc) == "ACCESS"
        sql("GRANT REPLICATION SLAVE ON *.* TO quizzy_service@'%';")
        try:
            r.inspect(now)
            raise AssertionError("global privilege")
        except r.Stop as exc:
            assert str(exc) == "ACCESS"
        print("MySQL retention checks OK")
finally:
    subprocess.run(["docker", "rm", "-f", name], check=True, stdout=subprocess.DEVNULL)
