#!/usr/bin/env python3
"""本机运维工具。路径固定，查询只读，不把主体或原始行写到终端。"""
import argparse
import getpass
import gzip
import shutil
import zlib
import json
import os
import re
import stat
import sys
import time
from datetime import datetime, timedelta, timezone
from pathlib import Path

ROOT = Path("/srv/fit-app/logs")
UTC = timezone.utc
BEIJING = timezone(timedelta(hours=8))
DAY = timedelta(days=1)
NAME = re.compile(r"(access|error|running|perf)-(\d{4}-\d\d-\d\d)\.(\d+)\.log(\.gz|\.\d+\.tmp)?")
ID = re.compile(r"[a-f0-9]{32}")
FIELDS = {"time", "requestStartedAt", "schemaVersion", "type", "level", "traceId", "operationId",
          "errorId", "jobRunId", "clientType", "clientVersion", "serverVersion", "method", "route",
          "httpStatus", "bizCode", "durationMs", "outcome", "slow", "retries", "reason", "component",
          "frames", "count"}


def now():
    return datetime.now(UTC)


def instant(value):
    value = datetime.fromisoformat(value.replace("Z", "+00:00"))
    return (value if value.tzinfo else value.replace(tzinfo=BEIJING)).astimezone(UTC)


def window(start, end):
    end = instant(end) if end else now()
    start = instant(start) if start else end - timedelta(hours=1)
    if not timedelta() < end - start <= DAY:
        raise ValueError("range")
    return start, end


def bucket(match):
    return datetime.strptime(match[2], "%Y-%m-%d").replace(tzinfo=UTC)


def directory(path):
    if path.resolve(strict=True) != path or not path.is_dir():
        raise OSError("invalid directory")


def inventory(path):
    directory(path)
    for entry in sorted(path.iterdir()):
        match = NAME.fullmatch(entry.name)
        if not match and re.fullmatch(r"probe-\d+\.tmp", entry.name):
            continue
        info = entry.lstat()
        if not match or not stat.S_ISREG(info.st_mode) or info.st_nlink != 1:
            raise OSError("unmanaged file")
        yield entry, match, info


def check_handles(expired):
    # 需以宿主 root 运行，包含容器及已 unlink 的文件。不可核实时按失败处理。
    if not Path("/proc/1/fd").is_dir():
        raise OSError("proc unavailable")
    for proc in Path("/proc").iterdir():
        if not proc.name.isdigit():
            continue
        try:
            for fd in (proc / "fd").iterdir():
                try:
                    info = fd.stat()
                    if (info.st_dev, info.st_ino) in expired:
                        raise OSError("busy")
                    if not info.st_nlink:
                        name = Path(os.readlink(fd).removesuffix(" (deleted)")).name
                        match = NAME.fullmatch(name)
                        if match and bucket(match) + 13 * DAY <= now():
                            raise OSError("deleted but open")
                except FileNotFoundError:
                    continue
        except (FileNotFoundError, ProcessLookupError):
            continue


def archive_idle(folder):
    # 写线程已经关掉旧桶，停机后也可能遗留未压缩的最后一片。
    # 只处理未到期且已过日切的普通文件。原件被占用或压缩未完成则留待复核。
    for path, match, info in inventory(folder):
        if match[4] or not bucket(match) + DAY <= now() < bucket(match) + 13 * DAY:
            continue
        key = info.st_dev, info.st_ino
        check_handles({key})
        target = path.with_suffix(".log.gz")
        temp = path.with_suffix(".log.0.tmp")
        if target.exists():
            raise OSError("duplicate")
        with open_regular(path) as source, temp.open("xb") as output:
            with gzip.GzipFile(filename="", mode="wb", fileobj=output) as archive:
                shutil.copyfileobj(source, archive)
            output.flush()
            os.fsync(output.fileno())
        latest = path.lstat()
        if (latest.st_dev, latest.st_ino, latest.st_size) != (*key, info.st_size):
            raise OSError("changed")
        temp.rename(target)
        path.unlink()


def clean():
    directory(ROOT)
    directory(ROOT / "current")
    expired = {}
    for folder in ROOT.iterdir():
        if folder.name != "current" and not re.fullmatch(r"isolated-\d{14}", folder.name):
            raise OSError("unexpected directory")
        for path, match, info in inventory(folder):
            if bucket(match) > now():
                raise OSError("future bucket")
            if bucket(match) + 13 * DAY <= now():
                expired[info.st_dev, info.st_ino] = path
    check_handles(expired)
    remaining = {}
    for key, path in expired.items():
        remaining[path.parent] = remaining.get(path.parent, 0) + path.stat().st_blocks
    baseline = {folder: sum(entry.lstat().st_blocks for entry in folder.iterdir()) for folder in remaining}
    for key, path in expired.items():
        with open_regular(path) as stream:
            info = os.fstat(stream.fileno())
            if (info.st_dev, info.st_ino) != key:
                raise OSError("changed")
            path.unlink()
            if os.fstat(stream.fileno()).st_nlink != 0:
                raise OSError("linked")
            os.fsync(stream.fileno())
        if path.exists():
            raise OSError("reappeared")
    check_handles(expired)
    for folder, released in remaining.items():
        after = sum(entry.lstat().st_blocks for entry in folder.iterdir())
        if baseline[folder] - after < released:
            raise OSError("space reclamation unconfirmed")
    archive_idle(ROOT / "current")
    print("已核验到期文件与打开句柄，清理", len(expired), "份")


def open_regular(path):
    stream = os.fdopen(os.open(path, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK), "rb")
    info = os.fstat(stream.fileno())
    if not stat.S_ISREG(info.st_mode) or info.st_nlink != 1:
        stream.close()
        raise OSError("unsafe")
    return stream


def scan(args, start, end, user):
    deadline = time.monotonic() + 5
    remaining = 64 * 1024 * 1024
    hits, traces, subjects = [], set(), set()
    interrupted = None
    resume = start
    link = user is not None or args.operation is not None
    directory(ROOT)
    files = list(inventory(ROOT / "current"))
    # 先扫描所有相交的访问桶，完成主体核验后才能拼接错误详情。
    for path, match, _ in files:
        kind, date = match[1], bucket(match)
        if date >= end or date + DAY <= start:
            continue
        if kind != args.category and not (link and kind == "access"):
            continue
        if (match[4] or "").endswith(".tmp"):
            interrupted = "存在临时分片"
            continue
        if date + 13 * DAY <= now():
            return [], "已过期"
        with open_regular(path) as raw:
            with (gzip.GzipFile(fileobj=raw) if match[4] else raw) as stream:
                while True:
                    if date + 13 * DAY <= now():
                        return [], "已过期"
                    if time.monotonic() >= deadline or remaining <= 0 or len(hits) >= 100:
                        interrupted = "扫描截断"
                        break
                    line = stream.readline(min(remaining, 32769))
                    if not line:
                        break
                    remaining -= len(line)
                    try:
                        if not line.endswith(b"\n") or len(line) > 32768:
                            raise ValueError()
                        row = json.loads(line)
                        if not isinstance(row, dict) or row.get("type") != kind or row.get("schemaVersion") != 1:
                            raise ValueError()
                        stamp = instant(row["time"])
                        if not date <= stamp < date + DAY:
                            raise ValueError()
                    except (ValueError, TypeError, KeyError, AttributeError):
                        interrupted = "损坏或截断"
                        continue
                    if not start <= stamp < end:
                        continue
                    resume = stamp
                    trace = row.get("traceId")
                    if args.trace and trace != args.trace:
                        continue
                    if link and kind == "access":
                        if args.operation and row.get("operationId") != args.operation:
                            continue
                        subject = row.get("userId")
                        if args.operation:
                            subjects.add(subject if type(subject) is int and subject > 0 else None)
                        if user is not None and (type(subject) is not int or subject != user):
                            continue
                        if not isinstance(trace, str) or not ID.fullmatch(trace):
                            interrupted = "编号缺失"
                            continue
                        traces.add(trace)
                    if link and trace not in traces:
                        continue
                    if kind != args.category or (args.error and args.error != row.get("errorId")):
                        continue
                    hits.append({k: v for k, v in row.items() if k in FIELDS and
                                 (v is None or type(v) in (bool, int) or
                                  isinstance(v, str) and re.fullmatch(r"[\w.,:+-]{1,160}", v, re.ASCII))})
        if interrupted == "扫描截断":
            break
    if args.operation and any(path.stat().st_size != info.st_size
                              for path, match, info in files if match[1] == "access"):
        interrupted = "扫描时文件发生变化"
    if args.operation and len(subjects - {None}) > 1:
        return [], "多主体冲突"
    if args.operation and (interrupted or None in subjects):
        return [], (interrupted or "身份缺失") + "，请按完整请求编号缩小范围"
    if interrupted:
        return hits, interrupted + "，结果不完整，请在该写入时间附近分段续查 " + resume.isoformat()
    return hits, "" if hits else "无匹配"


def main():
    parser = argparse.ArgumentParser(allow_abbrev=False)
    parser.add_argument("action", choices=["query", "clean"])
    parser.add_argument("--category", choices=["access", "error", "running", "perf"], default="access")
    parser.add_argument("--start")
    parser.add_argument("--end")
    parser.add_argument("--trace")
    parser.add_argument("--operation")
    parser.add_argument("--error")
    parser.add_argument("--user", action="store_true")
    args = parser.parse_args()
    if args.action == "clean":
        os.umask(0o077)
        clean()
        return
    for value in (args.trace, args.operation, args.error):
        if value is not None and not ID.fullmatch(value):
            raise ValueError("id")
    user = None
    if args.user:
        if not sys.stdin.isatty():
            raise ValueError("tty")
        value = getpass.getpass("内部数字 ID（不回显） ")
        if not re.fullmatch("[1-9][0-9]{0,18}", value):
            raise ValueError("user")
        user = int(value)
    start, end = window(args.start, args.end)
    print("北京时间 [", start.astimezone(BEIJING), ",", end.astimezone(BEIJING), ")")
    if start.replace(hour=0, minute=0, second=0, microsecond=0) + 13 * DAY <= now():
        print("已过期")
        return
    rows, status = scan(args, start, end, user)
    for row in rows:
        print(json.dumps(row, ensure_ascii=False))
    if status:
        print(status)


if __name__ == "__main__":
    try:
        main()
    except (OSError, zlib.error, EOFError, ValueError, OverflowError, TypeError, RecursionError):
        sys.exit("参数无效、文件损坏或无法核验目录和句柄，操作未完成")
