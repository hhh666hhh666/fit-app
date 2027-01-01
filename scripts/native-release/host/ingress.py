"""A single receiving interface. The only bytes relayed here are the original TLS stream."""
from contextlib import suppress
import os
from select import select
import socket
import stat
import struct
import threading
import time

from runtime import UID, check


def peer(stream):
    return struct.unpack("3i", stream.getsockopt(socket.SOL_SOCKET, socket.SO_PEERCRED, 12))[:2]


def endpoint(path):
    try:
        info = path.lstat()
        if stat.S_ISSOCK(info.st_mode) and info.st_uid == UID and info.st_nlink == 1:
            return info.st_dev, info.st_ino
    except OSError:
        pass
    return None


class Ingress:
    def __init__(self, cleanup, root, role, registration):
        self.role = role
        self.registration = registration
        directory = root / role
        check(not directory.is_symlink() and directory.stat().st_uid == UID and
              directory.stat().st_mode & 0o7777 == 0o700 and not any(directory.iterdir()), "专属接收目录")
        self.path = directory / "gate.sock"
        self.edge = root / "edge"
        self.lock = threading.Lock()
        self.owner = None
        self.accepted = self.denied = self.mismatch = 0
        self.lease = self.current = self.failure = None
        self.listener = socket.socket(socket.AF_UNIX)
        self.listener.bind(str(self.path))
        self.path.chmod(0o600)
        if os.getuid() == 0:
            os.chown(self.path, self.path.parent.stat().st_uid, -1)
        self.identity = endpoint(self.path)
        check(self.identity, "接收接口身份")
        self.listener.listen(4)
        self.listener.settimeout(.15)
        self.stopped = threading.Event()
        self.worker = threading.Thread(target=self._serve, daemon=True)
        self.worker.start()
        cleanup.callback(self.close)

    def register(self, client):
        with self.lock:
            check(self.owner is None and client.alive(), "终端身份已占用")
            self.owner = client

    def allow(self, client, route, edge, inner, backend, *, until):
        roles = {"pre": ("prepare", "check"), "verify": ("r1", "r2", "balance")}
        check(route in roles.get(self.role, ()), "岗位不允许此路由")
        with self.lock:
            check(client is self.owner, "终端身份与接收接口不符")
            check(self.lease is None and self.current is None and not self.failure, "旧授权未排空")
            now = time.time()
            check(self.registration["notBefore"] <= now < until <= self.registration["notAfter"], "授权时间")
            parties = (client, edge, inner, backend)
            check(all(p.alive() for p in parties) and len({p.namespace for p in parties}) == 4, "岗位未隔离")
            registered = {self.path: self.identity, **edge.endpoints, **inner.endpoints, **backend.endpoints}
            self.lease = (parties, route, now, until, time.monotonic() + until - now, registered)
            check(self._valid(), "接收接口发生变化")

    def revoke(self):
        with self.lock:
            self.lease = None
            if self.current is not None:
                for stream in self.current:
                    with suppress(OSError):
                        stream.shutdown(socket.SHUT_RDWR)
                self.current = None

    def _valid(self):
        if self.lease is not None:
            parties, _, start, end, deadline, registered = self.lease
            if (start <= time.time() < end and time.monotonic() < deadline and all(p.alive() for p in parties)
                    and all(identity == endpoint(path) for path, identity in registered.items())):
                return True
            self.lease = None
        return False

    def _connect(self, client, upstream):
        with self.lock:
            if (not self.owner or not self.owner.alive()
                    or peer(client) != (self.owner.pid, self.owner.uid)):
                self.mismatch += 1
                self.lease = None
                return False
            if not self._valid():
                return False
            (_, edge, _, _), route, *_ = self.lease
            upstream.settimeout(3)
            upstream.connect(str(self.edge / (route + ".sock")))
            check(peer(upstream) == (edge.pid, edge.uid), "TLS 接口进程不符")
            if not self._valid():
                return False
            self.current = (client, upstream)
            self.accepted += 1
            return True

    def _relay(self, client):
        with client, socket.socket(socket.AF_UNIX) as upstream:
            client.settimeout(3)
            if not self._connect(client, upstream):
                self.denied += 1
                return
            try:
                while True:
                    ready = select([client, upstream], [], [], .05)[0]
                    with self.lock:
                        if self.current is None or not self._valid():
                            break
                        for src in ready:
                            chunk = src.recv(65536)
                            if not chunk:
                                return
                            (client if src is upstream else upstream).sendall(chunk)
            except (ConnectionResetError, BrokenPipeError):
                pass
            finally:
                with self.lock:
                    self.current = None

    def _serve(self):
        try:
            while not self.stopped.is_set():
                try:
                    client, _ = self.listener.accept()
                except TimeoutError:
                    with self.lock:
                        self._valid()
                    continue
                self._relay(client)
        except Exception as exc:
            self.failure = type(exc).__name__
            self.revoke()
        finally:
            self.listener.close()

    def close(self):
        self.stopped.set()
        self.revoke()
        self.worker.join(6)
        check(not self.worker.is_alive() and not self.failure, "接收接口异常")
