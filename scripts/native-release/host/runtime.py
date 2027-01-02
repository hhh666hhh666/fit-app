"""Local Linux lab only. Control messages may contain synthetic credentials."""
import json
import os
from pathlib import Path
import re
import select
import shutil
import subprocess
import time

ROOT = Path(__file__).resolve().parents[3]
HOST = Path(__file__).resolve().parent
UID = os.getuid() or 1000
NODE = "fit-db-drill"
PYTHON = "python:3.12-slim"
NGINX = "nginx:1.30-alpine"
DOCKER = ["docker", "--host", "unix:///var/run/docker.sock"]


def check(value, label):
    if not value:
        raise RuntimeError(label)


def docker(*args):
    result = subprocess.run([*DOCKER, *args], stdout=subprocess.PIPE, stderr=subprocess.DEVNULL,
                            stdin=subprocess.DEVNULL, timeout=35)
    check(result.returncode == 0, "docker " + args[0])
    return result.stdout.decode().strip()


def private(path):
    path.mkdir(mode=0o700)
    if os.getuid() == 0:
        os.chown(path, UID, UID)
    return path


def stage_tools(root):
    # Mount only code and the test SQL. In particular, db/target is never an input.
    dest = private(root / "tools")
    for folder in ("build", "control", "db", "host", "https", "it", "repair", "sign"):
        source = HOST.parent / folder
        check(not source.is_symlink(), "工具目录不接受链接")
        (dest / folder).mkdir()
        for file in source.iterdir():
            if file.suffix in (".mjs", ".java", ".sql") and not file.name.endswith(".test.mjs"):
                check(file.is_file() and not file.is_symlink(), "需要常规脚本")
                target = dest / folder / file.name
                shutil.copyfile(file, target)
                target.chmod(0o444)
        (dest / folder).chmod(0o755)


def inputs(root):
    return [(root / "tools", "/source/native-release"),
            (Path(os.environ["JAVA_HOME"]), "/opt/java"),
            (Path(shutil.which("node")), "/usr/local/bin/node")]


class Container:
    """One pinned process and network namespace. Never use docker logs for the control pipes."""

    def __init__(self, cleanup, image, command, mounts, env=None, uid=UID):
        self.uid = uid
        args = ["create", "-i", "--pull=never", "--network=none", "--read-only", "--log-driver=none",
                "--cap-drop=ALL", "--security-opt=no-new-privileges", "--pids-limit=384",
                "--user", f"{uid}:{uid}", "--tmpfs", "/tmp:exec,mode=1777", "-e", "HOME=/tmp",
                "-e", "FIT_HOST_LAB=synthetic"]
        if image == NODE:
            args.extend(["--tmpfs", "/task:exec,mode=1777", "-w", "/task", "-e", "JAVA_HOME=/opt/java",
                         "-e", "PATH=/opt/java/bin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin",
                         "-e", "JAVA_TOOL_OPTIONS=-XX:ActiveProcessorCount=2"])
        for key, value in (env or {}).items():
            args.extend(["-e", key + "=" + value])
        for path, dest, *write in mounts:
            source = path.resolve(strict=True)
            check("," not in str(source), "挂载路径")
            args.extend(["--mount", f"type=bind,src={source},dst={dest}" + ("" if write else ",readonly")])
        ident = docker(*args, "--entrypoint", command[0], image, *command[1:])
        check(re.fullmatch("[0-9a-f]{64}", ident), "容器编号")
        self.ident = ident
        self.proc = None
        self.pidfd = None
        cleanup.callback(self.destroy)
        self.proc = subprocess.Popen([*DOCKER, "start", "-ai", ident], stdin=subprocess.PIPE,
                                     stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, bufsize=0)
        end = time.monotonic() + 12
        while True:
            info = json.loads(docker("inspect", "-f", "{{json .State}}", ident))
            if info["Running"] and info["Pid"] > 0:
                break
            check(self.proc.poll() is None and time.monotonic() < end, "容器启动")
            time.sleep(.08)
        self.pid = info["Pid"]
        self.pidfd = os.pidfd_open(self.pid)
        self.namespace = self._network_namespace(end)
        self.buffer = bytearray()

    def _network_namespace(self, end):
        # Docker may report Running before /proc permits the first read. Retain the
        # original pidfd and startup deadline. Never retry a host check or a dead PID.
        path = f"/proc/{self.pid}/ns/net"
        while True:
            check(self.alive() and time.monotonic() < end, "容器启动期间未能确认网络命名空间")
            try:
                namespace = os.stat(path).st_ino
                break
            except PermissionError:
                time.sleep(.08)
        check(namespace != os.stat("/proc/self/ns/net").st_ino, "容器与宿主不能共享网络")
        check(self.alive(), "核对网络命名空间时进程已变动")
        return namespace

    def alive(self):
        descriptor = self.pidfd
        if descriptor is None or self.proc.poll() is not None:
            return False
        try:
            return not select.select([descriptor], [], [], 0)[0]
        except OSError:
            return False

    def receive(self, timeout=60, log=False):
        end = time.monotonic() + timeout
        while b"\n" not in self.buffer:
            wait = max(0, end - time.monotonic())
            check(len(self.buffer) < 128 * 1024 and select.select([self.proc.stdout], [], [], wait)[0],
                  "等待容器结果超时")
            data = os.read(self.proc.stdout.fileno(), 65536)
            check(data, "容器在返回结果前退出")
            self.buffer.extend(data)
        line, _, rest = self.buffer.partition(b"\n")
        self.buffer = rest
        if log:
            return line.decode()
        result = json.loads(line)
        check(isinstance(result, dict) and "error" not in result, "容器任务失败")
        return result

    def ask(self, op, timeout=60, **args):
        check(self.alive(), "进程已变动")
        message = json.dumps(dict(op=op, **args), separators=(",", ":")).encode() + b"\n"
        check(self.proc.stdin.write(message) == len(message), "控制管道")
        return self.receive(timeout)

    def finish(self):
        check(self.proc.wait(timeout=45) == 0, "容器返回失败")

    def destroy(self):
        if self.ident is None:
            return
        docker("rm", "-f", self.ident)
        self.ident = None
        if self.pidfd is not None:
            fd, self.pidfd = self.pidfd, None
            os.close(fd)
        if self.proc is not None:
            self.proc.wait(timeout=20)
            self.proc.stdin.close()
            self.proc.stdout.close()
