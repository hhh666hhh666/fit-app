#!/usr/bin/env python3
"""A5 双层代理隔离回归。仅需本地 Docker 和已缓存的镜像。"""
import contextlib
import http.client
import http.server
from pathlib import Path
import os
import re
import socket
import subprocess
import threading
import time


def probe():
    class Backend(http.server.BaseHTTPRequestHandler):
        def log_message(self, *args):
            pass

        def do_GET(self):
            if self.path.startswith("/api/slow"):
                time.sleep(1)
                return
            if self.path.startswith("/api/down"):
                return
            self.send_response(200)
            self.send_header("X-Seen-Id", self.headers["X-Request-Id"])
            self.end_headers()

    with http.server.ThreadingHTTPServer(("127.0.0.1", 8080), Backend) as server, \
            socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as sink:
        sink.bind(("127.0.0.1", 1514))
        sink.settimeout(0.5)
        threading.Thread(target=server.serve_forever, daemon=True).start()

        def request(path, expected, body=None, site="fit.invalid", port=80, via_inner=None):
            conn = http.client.HTTPConnection("127.0.0.1", port, timeout=3)
            headers = {"Host": site, "X-Request-Id": "a" * 32}
            try:
                conn.request("GET" if body is None else "POST", path, body, headers)
                response = conn.getresponse()
                response.read()
                if response.status != expected:
                    raise AssertionError((path, response.status, expected))
                if via_inner is not None and (response.getheader("X-Lab-Inner") == "yes") != via_inner:
                    raise AssertionError((path, "未经过预期的代理层"))
                return response.getheader("X-Seen-Id")
            finally:
                conn.close()

        for port in (8082, 80):
            for attempt in range(50):
                try:
                    request("/before", 204, site="control.invalid", port=port)
                    break
                except ConnectionRefusedError:
                    if attempt == 49:
                        raise
                    time.sleep(0.05)
        ids = set()
        for _ in range(20):
            value = request("/api/docs?probe=fit-marker", 200)
            if not re.fullmatch("[a-f0-9]{32}", value or "") or value == "a" * 32 or value in ids:
                raise AssertionError("请求编号未被正确覆盖和传递")
            ids.add(value)
        for path, status in [("/", 200), ("/admin", 301), ("/rewrite", 302),
                             ("/api/down", 502), ("/api/slow", 504),
                             ("/outer-down", 502), ("/outer-slow", 504)]:
            via_inner = path.startswith("/api/") if status >= 500 else None
            request(path + "?probe=fit-marker", status, via_inner=via_inner)
        for size in (1500, 2500):
            request("/api/upload?probe=fit-marker", 413, b"x" * size, via_inner=size == 1500)
        for port in (8082, 80):
            request("/after", 204, site="control.invalid", port=port)
        packets = []
        try:
            while len(packets) < 3:
                packets.append(sink.recv(4096))
        except TimeoutError:
            pass
        if len(packets) != 2 or not all(b"GET " + path + b" HTTP" in pkt
                                        for path, pkt in zip((b"/before", b"/after"), packets)):
            raise AssertionError("对照站点日志缺失或本站日志进入 syslog")
        print("29 次本站请求，20 个独立编号，syslog 仅收到 2 条对照记录")


def docker(*args, data=None):
    result = subprocess.run(["docker", *args], input=data, capture_output=True, timeout=30)
    if result.returncode:
        raise RuntimeError(result.stderr.decode(errors="replace"))
    return result.stdout + result.stderr if args[0] == "logs" else result.stdout


def run():
    endpoint = os.environ.get("DOCKER_HOST") if not os.environ.get("DOCKER_CONTEXT") else None
    endpoint = endpoint or docker("context", "inspect", "--format", "{{.Endpoints.docker.Host}}").decode().strip()
    if not endpoint.startswith(("unix://", "npipe://")):
        raise SystemExit("仅支持本机 Docker 套接字")
    root = Path(__file__).resolve().parents[1]
    outer = (root / "deploy/nginx/site.conf.example").read_text(encoding="utf-8")
    inner = (root / "frontend/nginx.conf").read_text(encoding="utf-8")
    # 保留样例中的日志和转发指令。模拟面板附加同级 syslog，缩小两层限额以区分拒绝来源。
    log = "access_log syslog:server=127.0.0.1:1514 combined;"
    outer = outer.replace("<你的域名>", "fit.invalid").replace("55m;", "2k;")
    outer = outer.replace("listen 80;", "listen 80;\n    " + log + """
    proxy_read_timeout 1s;
    location = /rewrite { rewrite ^ /index.html redirect; }
    location = /outer-down { proxy_pass http://127.0.0.1:8080/api/down; }
    location = /outer-slow {
        proxy_read_timeout 100ms;
        proxy_pass http://127.0.0.1:8080/api/slow;
    }""")
    inner = inner.replace("listen 80;", "listen 8082; proxy_read_timeout 100ms; add_header X-Lab-Inner yes always;")
    inner = inner.replace("55m;", "1k;").replace("http://server:8080", "http://127.0.0.1:8080")
    control = "server { listen 80 default_server; server_name control.invalid; " + log + """
        access_log /dev/stdout;
        return 204;
    }"""
    inner += "\nserver { listen 8082; server_name control.invalid; access_log /dev/stdout; return 204; }"

    with contextlib.ExitStack() as stack:
        def start(image, network):
            cid = docker("run", "--pull=never", "--rm", "-d", "--network", network,
                         "--entrypoint", "sleep", image, "180").decode().strip()
            stack.callback(docker, "rm", "-f", cid)
            return cid

        # 三个容器共用断网命名空间，只有回环可达，不发布端口。
        lab = start("python:3.12-slim", "none")
        proxies = []
        for config in [inner, control + "\n" + outer]:
            cid = start("nginx:1.30-alpine", "container:" + lab)
            proxies.append(cid)
            docker("exec", "-i", cid, "sh", "-ec",
                   "cat >/etc/nginx/conf.d/default.conf; nginx -t", data=config.encode())
            docker("exec", "-d", cid, "sh", "-ec",
                   "exec nginx -g 'daemon off;' >/proc/1/fd/1 2>/proc/1/fd/2")
        result = docker("exec", "-i", lab, "python3", "-I", "-B", "-", data=Path(__file__).read_bytes())
        for cid in proxies:
            output = docker("logs", cid)
            if b"fit-marker" in output:
                raise AssertionError("代理容器输出出现请求标记")
            if b"GET /after HTTP" not in output:
                raise AssertionError("容器输出缺少对照请求")
        print(result.decode().strip() + "，两层容器输出均无请求标记")


if __name__ == "__main__":
    if __file__ == "<stdin>":
        probe()
    else:
        run()
