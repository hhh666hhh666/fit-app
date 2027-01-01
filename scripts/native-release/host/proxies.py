"""H2 合成验证。每个接收套接字只有一个 server，岗位由接入层核准并选定。"""

from pathlib import Path


_ROOT = Path(__file__).resolve().parents[3]
_BACKENDS = {
    "prepare": ("/pre/r1.sock",),
    "check": ("/pre/r1.sock",),
    "r1": ("/main/r1.sock",),
    "r2": ("/main/r2.sock",),
    "balance": ("/main/r1.sock", "/main/r2.sock"),
}

# 使用原始 URI，拒绝查询串、转义和路径归一化后才命中的请求。
# $server_name 取自当前监听端的固定配置，不能用客户端传来的 $host 代替。
# The handler must be PID 1. A supervisor could silently replace a worker without
# changing its own PID or the listening sockets, preserving stale authorizations.
_HTTP = """master_process off;
worker_processes 1;
pid /tmp/nginx.pid;
error_log /dev/null;
events { worker_connections 256; }
http {
    client_body_temp_path /tmp/client;
    proxy_temp_path /tmp/proxy;
    fastcgi_temp_path /tmp/fastcgi;
    uwsgi_temp_path /tmp/uwsgi;
    scgi_temp_path /tmp/scgi;

    log_format h2 'H2 $server_name $status $connection $connection_requests';
    access_log /dev/stdout h2;
    proxy_cache off;
    proxy_next_upstream off;
    proxy_ignore_headers X-Accel-Redirect;
    proxy_max_temp_file_size 0;

    map "$server_name:$request_method:$request_uri" $h2_allowed {
        default 0;
        ~^(prepare|check|r1|r2|balance):POST:/api/auth/login$ 1;
        ~^prepare:POST:/api/(workouts|trash/sessions)$ 1;
        ~^prepare:GET:/api/workouts/(totals|[1-9][0-9]*)$ 1;
        ~^(check|r1|r2|balance):GET:/api/native-updates/stable$ 1;
        ~^(r1|r2|balance):GET:/api/native-updates/stable/[1-9][0-9]*/apk$ 1;
    }
"""
_TLS = """    ssl_certificate /tls/leaf.pem;
    ssl_certificate_key /tls/key.pem;
    ssl_session_cache off;
    ssl_session_tickets off;
    keepalive_timeout 75s;
"""


def _template(edge: bool) -> str:
    path = _ROOT / ("deploy/nginx/site.conf.example" if edge else "frontend/nginx.conf")
    # 两层站点及命名错误位置都继承同一份脱敏日志。样例变更时先停下核对。
    lines = [line for line in path.read_text(encoding="utf-8").splitlines()
             if line.strip() and not line.lstrip().startswith("#")]
    directives = [line.strip() for line in lines]
    expected = {
        "listen ": ["listen 80;"],
        "server_name ": ["server_name <你的域名>;" if edge else "server_name _;"],
        "access_log ": ["access_log off;"] * (4 if edge else 3),
        "error_log ": ["error_log /dev/null;"],
        "resolver ": [] if edge else ["resolver 127.0.0.11 valid=30s;"] * 2,
        "set ": [] if edge else ["set $updates_backend http://server:8080;", "set $backend http://server:8080;"],
        "proxy_pass ": (["proxy_pass http://127.0.0.1:8082;"] * 2 if edge else
                        ["proxy_pass $updates_backend;", "proxy_pass $backend;"]),
    }
    for prefix, values in expected.items():
        if [line for line in directives if line.startswith(prefix)] != values:
            raise ValueError(f"{path.name} 的 {prefix.strip()} 配置已变化")
    if directives.count("location ^~ /api/native-updates/ {") != 1:
        raise ValueError(f"{path.name} 缺少唯一的原生更新入口")
    return "\n".join(line for line in lines if not line.strip().startswith(("access_log ", "resolver ", "set ")))


def _config(edge: bool) -> str:
    site = _template(edge)
    parts = [_HTTP, _TLS if edge else "    keepalive_timeout 0;\n"]
    for route, backends in _BACKENDS.items():
        targets = (f"/inner/{route}.sock",) if edge else backends
        parts.append(f"upstream next_{route} {{")
        parts.extend(f"    server unix:{target};" for target in targets)
        parts.append("    keepalive 0;\n}")
        listen = f"unix:/edge/{route}.sock ssl" if edge else f"unix:/inner/{route}.sock"
        # 只接受源站形式的请求行，防止绝对 URI 的主机部分被解析后丢失。
        server = site.replace("listen 80;", f"""listen {listen};
    if ($request !~ "^(GET|POST) /") {{ return 403; }}
    if ($h2_allowed = 0) {{ return 403; }}""")
        server = server.replace("server_name <你的域名>;" if edge else "server_name _;", f"server_name {route};")
        # 位置已有 proxy_set_header，不能依赖从上一级继承 Connection。
        for target in (["http://127.0.0.1:8082"] if edge else ["$updates_backend", "$backend"]):
            server = server.replace(f"proxy_pass {target};", f"""proxy_pass http://next_{route};
        proxy_set_header Connection close;""")
        parts.append(server)
    return "\n".join([*parts, "}\n"])


def outer() -> str:
    return _config(edge=True)


def inner() -> str:
    return _config(edge=False)
