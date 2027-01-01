"""RFC 0008 H2 合成终端。每个隔离进程只有一个回环端口和一条固定接入路径。"""

import hashlib
import http.client
import json
import os
import re
import select
import socket
import ssl
import stat
import sys
import time
from concurrent.futures import ThreadPoolExecutor


ORIGIN = ("127.0.0.1", 18443)
TIMEOUT = 30
MAX_JSON = 1024 * 1024
MAX_APK = 256 * 1024 * 1024
APK = "application/vnd.android.package-archive"
APK_PATH = re.compile(r"/api/native-updates/stable/[1-9][0-9]*/apk")


def require(condition):
    if not condition:
        raise ValueError


def relay(local):
    """只在核对完本进程的连接后接入。宿主用 Unix 对端凭据再次核对进程身份。"""
    with local, socket.socket(socket.AF_UNIX) as gate:
        local.settimeout(TIMEOUT)
        gate.settimeout(TIMEOUT)
        gate.connect("/ingress/gate.sock")
        try:
            while True:
                for source in select.select([local, gate], [], [])[0]:
                    chunk = source.recv(65536)
                    if not chunk:
                        return
                    target = gate if source is local else local
                    target.sendall(chunk)
        except (ConnectionResetError, BrokenPipeError):
            return


def pair(listener, client):
    # 此处和空闲拒绝逻辑共用一个线程。登记只在本次 connect 期间有效，
    # 仅消费一次，并持有已连接的客户端 fd 直至核对两端的实际四元组。
    client.bind((ORIGIN[0], 0))
    source = client.getsockname()
    client.connect(ORIGIN)
    while True:
        local, peer = listener.accept()
        if (peer == source == client.getsockname()
                and local.getsockname() == ORIGIN == client.getpeername()):
            return local
        local.close()


def encode_request(method, path, body=None, token=None):
    require(method in ("GET", "POST", "PUT", "PATCH", "DELETE", "HEAD", "OPTIONS"))
    require(re.fullmatch(r"/(?!/)[!-~]*", path) and "#" not in path and "\\" not in path)
    headers = [f"{method} {path} HTTP/1.1", f"Host: {ORIGIN[0]}:{ORIGIN[1]}",
               "Accept-Encoding: identity", "Cache-Control: no-cache, no-store"]
    if token is not None:
        require(re.fullmatch(r"[a-zA-Z0-9._~+/-]+=*", token))
        headers.append(f"Authorization: Bearer {token}")
    content = b""
    if body is not None:
        require(isinstance(body, dict))
        content = json.dumps(body, ensure_ascii=False, allow_nan=False, separators=(",", ":")).encode()
        headers.extend(["Content-Type: application/json", f"Content-Length: {len(content)}"])
    return ("\r\n".join(headers) + "\r\n\r\n").encode("ascii") + content


def read_response(response, path):
    media = response.getheader("Content-Type", "").lower()
    is_json = re.fullmatch(r'application/json(?:\s*;\s*charset\s*=\s*(?:"utf-8"|utf-8))?', media)
    is_apk = media == APK
    length = response.getheader("Content-Length")
    transfer = response.getheader("Transfer-Encoding")
    require(response.getheader("Content-Encoding") is None and response.getheader("Content-Range") is None)
    require(transfer is None or (transfer.lower() == "chunked" and length is None))
    if length is not None:
        require(re.fullmatch(r"[0-9]+", length))
        length = int(length)
    limit = MAX_APK if is_apk else MAX_JSON
    require(length is None or length <= limit)
    if is_apk:
        require(APK_PATH.fullmatch(path) and response.status == 200 and length and length > 0)
    else:
        require(is_json or response.status != 200)

    # 对解帧后的原始正文计数和取摘要。安装包只流式核对，不进入控制管道。
    digest = hashlib.sha256()
    total = 0
    body = bytearray()
    while chunk := response.read(65536):
        total += len(chunk)
        require(total <= limit)
        digest.update(chunk)
        if is_json:
            body.extend(chunk)
    require(length is None or total == length)
    result = json.loads(body.decode("utf-8")) if is_json else {}
    require(isinstance(result, dict))
    if is_json and APK_PATH.fullmatch(path) and response.status == 200:
        require(type(result.get("code")) is int and result["code"] != 0)
    cache = response.getheader("Cache-Control", "").lower().split(",")
    return {"status": response.status, "bytes": total, "sha256": digest.hexdigest(),
            "noStore": any(item.strip() == "no-store" for item in cache),
            "code": result.get("code"), "data": result.get("data")}


class Terminal:
    def __init__(self, listener, worker):
        self.listener = listener
        self.worker = worker
        self.context = ssl.create_default_context(cafile="/ca.pem")
        require(len(self.context.get_ca_certs()) == 1)
        self.policy = None
        self.tls = self.forward = None
        self.handshakes = 0

    def bind(self, leafSha256, notBefore, notAfter):
        require(self.policy is None and re.fullmatch(r"[0-9a-f]{64}", leafSha256))
        require(type(notBefore) is int and type(notAfter) is int and 0 < notBefore < notAfter)
        require(notAfter - notBefore <= 7 * 86400)
        self.policy = (leafSha256, notBefore, notAfter)
        return {"bound": True}

    def drop(self):
        if self.tls is not None:
            self.tls.close()
            self.tls = None
        if self.forward is not None:
            # 回环侧的 EOF 也可能源于转发异常。必须读取工作线程结果才可报告断连。
            self.forward.result(timeout=TIMEOUT)
            self.forward = None
        return {"dropped": True}

    def connect(self):
        self.drop()
        with socket.socket() as client:
            client.settimeout(TIMEOUT)
            local = pair(self.listener, client)
            self.tls = self.context.wrap_socket(client, server_hostname=ORIGIN[0],
                                                do_handshake_on_connect=False)
            self.forward = self.worker.submit(relay, local)
        self.tls.do_handshake()
        self.handshakes += 1

    def request(self, method, path, body=None, token=None, reuse=False):
        require(self.policy is not None and type(reuse) is bool)
        digest, start, end = self.policy
        wire = encode_request(method, path, body, token)
        require(start <= time.time() < end)
        try:
            if not reuse:
                self.connect()
            require(self.tls is not None)
            require(hashlib.sha256(self.tls.getpeercert(binary_form=True)).hexdigest() == digest)
            leaf = self.tls.getpeercert()
            require(ssl.cert_time_to_seconds(leaf["notBefore"]) <= start < end
                    <= ssl.cert_time_to_seconds(leaf["notAfter"]))
            require(start <= time.time() < end)
            # 直接写入当前 TLS 连接，一条指令只发送一次。HTTPResponse 只负责读取。
            self.tls.sendall(wire)
            with http.client.HTTPResponse(self.tls, method=method) as response:
                response.begin()
                result = read_response(response, path)
            return {**result, "handshakes": self.handshakes}
        except (ConnectionResetError, BrokenPipeError, ssl.SSLEOFError, ssl.SSLZeroReturnError):
            self.drop()
            return {"closed": True, "handshakes": self.handshakes}


def commands(listener):
    # 等待控制管道时也拒绝未经登记的连接。单条指令可以跨多次管道读取。
    pending = bytearray()
    while True:
        ready = select.select([listener, 0], [], [])[0]
        if listener in ready:
            listener.accept()[0].close()
        if 0 in ready:
            chunk = os.read(0, 65536)
            if not chunk:
                require(not pending)
                return
            pending.extend(chunk)
            while b"\n" in pending:
                line, _, pending = pending.partition(b"\n")
                require(len(line) <= MAX_JSON)
                yield json.loads(line.decode("utf-8"))
            require(len(pending) <= MAX_JSON)


def emit(result):
    print(json.dumps(result, allow_nan=False, separators=(",", ":")), flush=True)


def main():
    require(os.environ.get("FIT_HOST_LAB") == "synthetic" and sys.platform == "linux")
    require(os.geteuid() != 0 and {name for _, name in socket.if_nameindex()} == {"lo"})
    require(len(sys.argv) == 1 and all(stat.S_ISFIFO(os.fstat(fd).st_mode) for fd in (0, 1)))
    os.environ.pop("SSLKEYLOGFILE", None)
    with socket.socket() as listener, ThreadPoolExecutor(max_workers=1) as worker:
        listener.bind(ORIGIN)
        listener.listen()
        listener.settimeout(TIMEOUT)
        terminal = Terminal(listener, worker)
        actions = {"bind": terminal.bind, "request": terminal.request, "drop": terminal.drop}
        try:
            emit({"ready": True})
            for command in commands(listener):
                if command == {"op": "close"}:
                    terminal.drop()
                    emit({"closed": True})
                    return
                action = actions[command.pop("op")]
                emit(action(**command))
        finally:
            terminal.drop()


if __name__ == "__main__":
    try:
        main()
    except (Exception, KeyboardInterrupt):
        # 解析、证书、时钟、超时和转发故障统一停机。禁止回显异常原文。
        try:
            emit({"error": "terminal_failed"})
        except OSError:
            os._exit(1)  # 管道已断，避免输出原异常的调用栈。
        sys.exit(1)
