"""宿主每分钟执行。邮件和状态都不包含原始探测结果、路径或诊断编号。"""
import datetime as dt
import fcntl
import json
import os
import re
import shutil
import signal
import smtplib
import ssl
import stat
import subprocess
import sys
import tempfile
import time
from email.message import EmailMessage
from pathlib import Path

ROOT = Path(os.getenv("SERVER_ROOT", "/srv/fit-app"))
STATUS = ROOT / "log-status"
CONFIG = ROOT / "log-alerts.json"
STATE = ROOT / "log-alert-state"
VERSION = r"(?:dev|unknown|v?[0-9]+\.[0-9]+\.[0-9]+)"
TITLES = {"service": "后端健康", "monitor": "检测异常", "database": "数据库连接",
          "errors": "系统错误突增", "disk": "日志磁盘空间", "file": "文件巡检",
          "db": "数据库巡检", "backup": "数据库备份"}


def read(path, limit=256, private=False):
    if path.parent.is_symlink():
        raise ValueError()
    with os.fdopen(os.open(path, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK), "rb") as stream:
        info = os.fstat(stream.fileno())
        if not stat.S_ISREG(info.st_mode) or (private and (
                info.st_uid != os.geteuid() or stat.S_IMODE(info.st_mode) != 0o600)):
            raise ValueError()
        data = stream.read(limit + 1)
        if len(data) > limit:
            raise ValueError()
        return data.decode("ascii").strip()


def atomic(path, value):
    with tempfile.NamedTemporaryFile(dir=path.parent, mode="w", delete=False) as stream:
        stream.write(value + "\n")
    os.replace(stream.name, path)


def config():
    try:
        c = json.loads(read(CONFIG, 4096, True))
        if c["enabled"] is not True or c["authorized"] is not True:
            return None
        if not re.fullmatch(r"[a-z0-9-]{1,24}", c["environment"]):
            return None
        for key in ("sender", "recipient"):
            if not re.fullmatch(r"[a-zA-Z0-9_.+-]+@[a-zA-Z0-9.-]+", c[key]):
                return None
        if not c["password"] or not c["host"] or not c["username"]:
            return None
        return c
    except (ValueError, TypeError, OSError, KeyError):
        return None


def notify(c, name, version, start, end, recovered):
    if name not in TITLES or not re.fullmatch(VERSION, version):
        return False
    msg = EmailMessage()
    msg["From"], msg["To"] = c["sender"], c["recipient"]
    msg["Subject"] = f"fit-app {c['environment']} {TITLES[name]} " + ("已恢复" if recovered else "故障")
    msg.set_content(f"版本 {version}\n开始时间 {start} UTC 秒\n本次检测 {end} UTC 秒")
    for delay in (0, 10, 30):
        if delay:
            time.sleep(delay)
        if config() != c:
            return False
        try:
            with smtplib.SMTP_SSL(c["host"], c.get("port", 465), timeout=4,
                                   context=ssl.create_default_context()) as smtp:
                smtp.login(c["username"], c["password"])
                if config() != c:
                    return False
                smtp.send_message(msg)
                return True
        except (OSError, smtplib.SMTPException, ValueError):
            pass
    return False


def recent(now, name):
    if name == "backup":
        local = dt.datetime.fromtimestamp(now)
        due = local.replace(hour=3, minute=35, second=0, microsecond=0)
        if due > local:
            due -= dt.timedelta(days=1)
        return int(due.timestamp()), 900
    offset = 300 if name == "db" else 0
    return now - (now - offset) % 3600, 3300 - offset


def job(now, name):
    due, limit = recent(now, name)
    try:
        kind, stamp, ended, last, result, count = read(STATUS / name).split()
        stamp, ended, last = int(stamp), int(ended), int(last)
        if (kind == name and stamp == due and stamp <= ended <= now and 0 <= last <= ended
                and count.isdigit()):
            if name == "db" and result == "DISABLED" and last == 0 and count == "0":
                try:
                    (STATUS / "db-required").lstat()
                except FileNotFoundError:
                    return None
                # 已要求清理，或标记是失效软链，均不能视为合法停用。
                return True
            if result in ("FAILED", "TIMEOUT"):
                return True
            if result == "OK" and last == ended:
                return False
    except (OSError, ValueError):
        pass
    return True if now >= due + limit else None


def maintenance(now):
    try:
        start, end = map(int, read(STATUS / "maintenance").split())
        return start <= now < end <= start + 120
    except (OSError, ValueError):
        return False


def container():
    fmt = "{{.State.Status}} {{if .State.Health}}{{.State.Health.Status}}{{else}}none{{end}} {{.State.StartedAt}}"
    status, health, started = subprocess.check_output(
        ["docker", "inspect", "-f", fmt, "fit-app-server"], text=True,
        timeout=3, stderr=subprocess.DEVNULL).split()
    return status, health, int(dt.datetime.fromisoformat(started.replace("Z", "+00:00")).timestamp() * 1000)


def disk_signal(free):
    return True if free < 2 << 30 else False if free >= 2304 << 20 else None


def collect(now, state):
    signals = {key: None for key in TITLES}
    signals["monitor"] = True
    try:
        status, health, started = container()
        if status in ("exited", "dead", "restarting") or health == "unhealthy":
            signals["service"] = True
            signals["monitor"] = None
        elif status == "running":
            sample = read(ROOT / "log-health" / "sample")
            stamp, generation, version, failures, db = sample.split()
            stamp, generation = int(stamp), int(generation)
            if not (0 <= now - stamp <= 90 and started <= generation <= stamp * 1000 + 999
                    and stamp // 60 > state.get("sample", 0) and len(version) <= 32
                    and re.fullmatch(VERSION, version) and db in ("OK", "FAILED")
                    and (failures == "-" or failures.isdigit())):
                raise ValueError()
            state.update(sample=stamp // 60, version=version, generation=generation)
            signals["monitor"] = False
            if health == "healthy":
                signals["service"] = False
            signals["database"] = db == "FAILED"
            if failures != "-" and generation <= (stamp // 60 - 5) * 60000:
                signals["errors"] = int(failures) >= 10
    except (OSError, ValueError, subprocess.SubprocessError):
        # 计划重启时仅退出计数暂停。首次心跳有一个发布周期的宽限。
        if "started" in locals() and 0 <= now - started // 1000 <= 90:
            signals["monitor"] = None
    if maintenance(now):
        signals["service"] = None
    try:
        free = shutil.disk_usage(ROOT / "logs" / "current").free
        signals["disk"] = disk_signal(free)
    except OSError:
        pass
    for name in ("file", "db", "backup"):
        signals[name] = job(now, name)
    return signals


def advance(item, name, bad, now, generation):
    """返回故障、恢复或本轮不通知。未知打断连续性，保留已发事件。"""
    minute = now // 60
    if item.get("minute") == minute:
        return None
    if item.get("minute") != minute - 1 or item.get("generation") != generation:
        item.update(bad=0, good=0, window=0)
    item.update(minute=minute, generation=generation)
    item["bad"] = item["bad"] + 1 if bad is True else 0
    if bad is not False:
        item.update(good=0, window=0)
    elif name != "errors" or minute >= item["window"] + 5:
        item.update(good=item["good"] + 1, window=minute)
    if bad is True:
        if item["bad"] == 1 and not item.get("sent"):
            item["start"] = now
        threshold = 3 if name in ("service", "database") else 1
        if item["bad"] >= threshold and now - item.get("sent", -1800) >= 1800:
            return "fault"
    threshold = 1 if name in ("file", "db", "backup") else 2
    if item.get("sent") and item["good"] >= threshold:
        return "recovery"
    return None


ROUND_SECONDS = 52


class DeliveryTimeout(Exception):
    pass


def expire_delivery(signum, frame):
    raise DeliveryTimeout()


def tick(now, c, state):
    deadline = time.monotonic() + ROUND_SECONDS
    signals = collect(now, state)
    pending = []
    version = state.get("version", "unknown")
    events = state.setdefault("events", {})
    for name, bad in signals.items():
        key = "|".join([c["environment"], "fit-app", name, version])
        item = events.setdefault(key, {})
        generation = state.get("generation") if name in ("database", "errors") else None
        result = advance(item, name, bad, now, generation)
        if result is not None:
            pending.append((name, item, result))
    state["events"] = {key: item for key, item in events.items()
                       if now - item["minute"] * 60 < 7 * 86400}
    # 所有信号先落盘。DNS、TLS 和重试等待共用整轮预算，超时后下轮按新样本重评。
    atomic(STATE, json.dumps(state))
    for name, item, result in pending:
        remaining = deadline - time.monotonic()
        if remaining <= 0:
            break
        previous = signal.signal(signal.SIGALRM, expire_delivery)
        try:
            signal.setitimer(signal.ITIMER_REAL, remaining)
            sent = notify(c, name, version, item["start"], now, result == "recovery")
        except DeliveryTimeout:
            sent = False
        finally:
            signal.setitimer(signal.ITIMER_REAL, 0)
            signal.signal(signal.SIGALRM, previous)
        if not sent:
            state["send_failures"] = state.get("send_failures", 0) + 1
        elif result == "fault":
            item["sent"] = now
        else:
            item.pop("sent")
            item["closed"] = now
        atomic(STATE, json.dumps(state))


def main():
    os.umask(0o077)
    c = config()
    if not c:
        return
    with open(ROOT / "log-alert.lock", "a") as lock:
        try:
            fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except BlockingIOError:
            return
        try:
            state = json.loads(read(STATE, 131072, True))
        except FileNotFoundError:
            state = {}
        now = int(time.time())
        if now // 60 <= state.get("minute", 0):
            return
        state["minute"] = now // 60
        tick(now, c, state)


if __name__ == "__main__":
    try:
        main()
    except Exception:
        sys.exit("fit-app alert check failed")
