"""RFC 0008 H2. Synthetic subjects only. Never produce a delivery approval."""
from concurrent.futures import ThreadPoolExecutor
from contextlib import ExitStack
import hashlib
import json
import os
from pathlib import Path
import sys
from tempfile import TemporaryDirectory
import time

from ingress import Ingress, endpoint
import proxies
from runtime import Container, HOST, NGINX, NODE, PYTHON, ROOT, check, docker, inputs, private, stage_tools

STABLE = "/api/native-updates/stable"
SAVE = "/api/workouts"
LOGIN = "/api/auth/login"
WORKOUT = {"title": "T", "blocks": [{"name": "M", "sets": [{"weight": 1, "reps": 1}]}]}


def wait_for(test, label):
    stop = time.monotonic() + 12
    while not test():
        check(time.monotonic() < stop, label)
        time.sleep(.05)


def fixtures(cleanup, root):
    stage_tools(root)
    target = private(root / "fixture")
    creator = Container(cleanup, NODE,
                        ["node", "/source/native-release/host/bundles.mjs"],
                        [*inputs(root), (Path(os.environ["ANDROID_HOME"]) / "platforms/android-34", "/opt/sdk/platforms/android-34"),
                         (Path(os.environ["ANDROID_HOME"]) / "build-tools/34.0.0", "/opt/sdk/build-tools/34.0.0"),
                         (target, "/fixture", True)], {"ANDROID_HOME": "/opt/sdk"})
    data = creator.receive(timeout=300)
    creator.finish()
    creator.destroy()
    print("H2 合成原件与同轮描述已核验", data["httpsSha256"], flush=True)
    for name, item in data["versions"].items():
        print("H2", name, item["manifestSha256"], item["apkSha256"], flush=True)
    return data


def readers(cleanup, root, role):
    launch = """mkdir -p scripts backend/src/test/resources
cp -R /source/native-release scripts/
cp /source/fit-service.sql backend/src/test/resources/
exec node --no-warnings scripts/native-release/host/readers.mjs"""
    return Container(cleanup, NODE, ["bash", "-euc", launch],
                     [*inputs(root), (root / "fixture/public", "/fixture"),
                      (ROOT / "backend/src/test/resources/fit-service.sql", "/source/fit-service.sql"),
                      (Path(os.environ["FIT_IT_JAR"]), "/source/backend.jar"),
                      (private(root / role), "/bridge", True)],
                     {"FIT_IT_JAR": "/source/backend.jar", "FIT_HOST_ROLE": role})


def register(process, directory, routes):
    paths = [directory / (name + ".sock") for name in routes]
    wait_for(lambda: process.alive() and all(endpoint(path) for path in paths), "接口未就绪")
    process.endpoints = {path: endpoint(path) for path in paths}
    check(all(process.endpoints.values()) and len(set(process.endpoints.values())) == len(paths), "接口身份")


def single_handler(process):
    # Check the real process tree after nginx bound all endpoints, not only the config.
    rows = docker("top", process.ident, "-eo", "pid,comm").splitlines()
    check(len(rows) == 2 and rows[1].split() == [str(process.pid), "nginx"] and process.alive(),
          "代理必须由登记的唯一进程处理请求")


def proxy(cleanup, root, edge):
    name = "edge" if edge else "inner"
    config = root / (name + ".conf")
    config.write_text(proxies.outer() if edge else proxies.inner(), encoding="utf8")
    config.chmod(0o644)
    links = ([(root / "inner", "/inner"), (root / "fixture/edge", "/tls")] if edge else
             [(root / "preflight", "/pre"), (root / "main", "/main")])
    directory = root / name
    if not directory.exists():
        private(directory)
    else:
        for entry in directory.iterdir():
            check(entry.is_socket() and entry.suffix == ".sock", "意外的代理文件")
            entry.unlink()
    process = Container(cleanup, NGINX, ["nginx", "-g", "daemon off;"],
                        [*links, (config, "/etc/nginx/nginx.conf"), (directory, "/" + name, True)])
    register(process, directory, ("prepare", "check", "r1", "r2", "balance"))
    single_handler(process)
    return process


class Lab:
    def __init__(self, cleanup, root):
        self.cleanup, self.root = cleanup, root
        self.data = fixtures(cleanup, root)
        self.pre = readers(cleanup, root, "preflight")
        self.main = readers(cleanup, root, "main")
        self.inner = proxy(cleanup, root, False)
        self.edge = proxy(cleanup, root, True)
        self.gates, self.clients = {}, {}
        for role in ("pre", "verify", "device"):
            self.start_terminal(role)
        self.a = self.pre.receive(timeout=270)
        self.b = self.main.receive(timeout=270)
        check(self.a["stage"] == "A" and self.b["stage"] == "paused", "读服务初态")
        register(self.pre, root / "preflight", ["r1"])
        register(self.main, root / "main", ["r1", "r2"])
        self.check_namespaces()
        self.logs = {"edge": 0, "inner": 0}
        self.routes = {}
        self.balanced = set()
        self.handshakes = 0
        self.responses = 0
        self.prepared = False
        print("H2 独立命名空间与三份读实例已就绪", flush=True)

    def start_terminal(self, role):
        private(self.root / role)
        gate = Ingress(self.cleanup, self.root, role, self.data)
        client = Container(self.cleanup, PYTHON, ["python", "-I", "-B", "/terminal.py"],
                           [(self.root / "fixture/public/ca.pem", "/ca.pem"),
                            (gate.path.parent, "/ingress"), (HOST / "terminal.py", "/terminal.py")])
        check(client.receive(20) == {"ready": True}, "终端启动")
        window = {k: self.data[k] for k in ("leafSha256", "notBefore", "notAfter")}
        check(client.ask("bind", **window) == {"bound": True}, "终端证书登记")
        client.handshakes = 0
        gate.register(client)
        self.gates[role], self.clients[role] = gate, client

    def check_namespaces(self):
        parties = [self.edge, self.inner, self.pre, self.main, *self.clients.values()]
        check(all(p.alive() for p in parties) and len({p.namespace for p in parties}) == 7, "命名空间隔离")

    def revoke(self, role):
        self.gates[role].revoke()
        self.routes.pop(role, None)

    def allow(self, role, route, seconds=300):
        self.check_namespaces()
        if role == "pre":
            check(route == ("check" if self.prepared else "prepare"), "准备期权限不可恢复")
        self.gates[role].allow(self.clients[role], route, self.edge, self.inner,
                               self.pre if role == "pre" else self.main, until=time.time() + seconds)
        self.routes[role] = route

    def log(self, layer, route, statuses, reuse=False):
        line = getattr(self, layer).receive(8, log=True).split()
        check(len(line) == 5 and line[0:2] == ["H2", route] and int(line[2]) in statuses
              and all(field.isdecimal() for field in line[3:]), "脱敏代理计数 " + layer)
        check((int(line[4]) > 1) == reuse, "代理连接复用与预期不符")
        self.logs[layer] += 1

    def tls(self, role, result, new):
        client = self.clients[role]
        count = result["handshakes"]
        check(count == client.handshakes + int(new), "实际 TLS 握手次数")
        self.handshakes += count - client.handshakes
        client.handshakes = count

    def call(self, role, path, token=None, *, body=None, status=200, code=0, blocked=False, reuse=False):
        route = self.routes[role]
        backend = self.pre if role == "pre" else self.main
        before = backend.ask("state")
        result = self.clients[role].ask("request", method="POST" if body is not None else "GET",
                                        path=path, body=body, token=token, reuse=reuse)
        check(result.get("status") == status and result["code"] == code, route + " HTTP 状态与业务码")
        self.log("edge", route, [status], reuse)
        self.tls(role, result, not reuse)
        if not blocked:
            self.log("inner", route, [status])
        after = backend.ask("state")
        check(after["boots"] == before["boots"], "请求期间读进程变更")
        delta = [a - b for a, b in zip(after["counts"], before["counts"])]
        connections = [a - b for a, b in zip(after["accepts"], before["accepts"])]
        check(delta == connections and sum(delta) == int(not blocked), "请求未按岗位到达后端")
        if not blocked:
            self.responses += 1
            reader = delta.index(1)
            check(route not in ("r1", "r2") or route == "r" + str(reader + 1), "定向回读")
            if route == "balance":
                self.balanced.add(reader)
            if path.startswith(STABLE):
                check(result["noStore"], "更新缓存控制")
        return result

    def login(self, role, invited=True):
        account = self.a if role == "pre" else self.b
        result = self.call(role, LOGIN, body=account["invited" if invited else "uninvited"])
        return result["data"]["token"]

    def refused(self, role, path, token, body=None):
        self.call(role, path, token, status=403, code=None, blocked=True, body=body)

    def disconnected(self, role, path, token, *, body=None, reuse=False, gate=None):
        receiver = self.gates[gate or role]
        before = receiver.denied
        result = self.clients[role].ask("request", path=path, token=token, body=body,
                                        method="GET" if body is None else "POST", reuse=reuse)
        check(result.get("closed") is True, "应在网络层断开")
        self.tls(role, result, False)
        if not reuse:
            check(receiver.denied == before + 1 and receiver.worker.is_alive(), "未在目标接收接口拒绝")

    def manifest(self, role, token, stage):
        response = self.call(role, STABLE, token)
        raw = (self.root / "fixture/public" / stage / "manifest.json").read_bytes()
        expected = self.data["versions"][stage]
        check(hashlib.sha256(raw).hexdigest() == expected["manifestSha256"]
              and response["data"] == json.loads(raw), "签后清单回读")

    def download(self, token, stage):
        expected = self.data["versions"][stage]
        path = f"{STABLE}/{expected['sequence']}/apk"
        result = self.call("verify", path, token, code=None)
        check(result["bytes"] == expected["apkBytes"] and result["sha256"] == expected["apkSha256"],
              "签后 APK 长度或摘要")

    def close(self):
        for role, client in self.clients.items():
            self.revoke(role)
            check(client.ask("close")["closed"], "终端关闭")
            client.finish()
        check(self.main.ask("close")["closed"], "数据库关闭")
        self.main.finish()
        print("H2 已关闭所有合成入口。实际 TLS 握手", self.handshakes,
              "两层代理请求", self.logs, "读服务响应", self.responses, flush=True)


def ready(state, *, draft=True, submitted=False, pending=0):
    # Draft / queue are deliberate host injections. Only a device can provide a cold-start baseline.
    return (state["stage"] == "A" and state["workouts"] == 1 and state["trash"] == 1 and state["diaries"] == 0
            and state["active"] == 0 and not state["holding"] and draft is True and submitted is False and pending == 0)


def prepare(lab):
    role = "pre"
    lab.allow(role, "prepare")
    token = lab.login(role)
    check(not ready(lab.pre.ask("state")), "空基准")
    result = lab.call(role, SAVE, token, body=WORKOUT, reuse=True)
    check(result["handshakes"] == 1, "准备期复用")
    record = result["data"]["id"]
    detail = lab.call(role, f"{SAVE}/{record}", token)["data"]
    check(detail["title"] == "T" and detail["blocks"][0]["name"] == "M"
          and detail["blocks"][0]["sets"][0]["reps"] == 1, "训练复读")
    check(lab.call(role, SAVE + "/totals", token)["data"]["count"] == 1, "训练数量")
    now = int(time.time() * 1000)
    abandoned = {"session": {"startedAt": now - 5000, "title": "T2"}, "abandonedAt": now}
    for _ in range(2):
        lab.call(role, "/api/trash/sessions", token, body=abandoned)
    for path in (STABLE, STABLE + "/20/apk", STABLE + "?test", "/api/%6eative-updates/stable"):
        lab.refused(role, path, token)
    lab.refused(role, "/api/diary", token, body={})
    lab.clients[role].ask("drop")
    snapshot = lab.pre.ask("state")
    check(ready(snapshot), "准备期未完成对账")
    for change in ({"draft": False}, {"submitted": True}, {"pending": 1}):
        check(not ready(snapshot, **change), "草稿与待传反例")
    print("H05b 已回读正常训练，补传两次仅一条记录，更新和草稿提交均被拒绝", flush=True)
    return token


def transition(lab, token):
    role = "pre"
    client = lab.clients[role]
    # Revoke an idle, previously reused preparation connection and try an actual write on it.
    lab.call(role, SAVE + "/totals", token)
    lab.call(role, SAVE + "/totals", token, reuse=True)
    before = lab.pre.ask("state")
    check(lab.gates[role].current, "准备期存量连接")
    lab.revoke(role)
    lab.disconnected(role, SAVE, token, body=WORKOUT, reuse=True)
    after = lab.pre.ask("state")
    check(ready(after) and before["accepts"] == after["accepts"], "旧准备连接仍能写入")
    lab.allow(role, "prepare")
    lab.pre.ask("hold")
    with ThreadPoolExecutor(max_workers=1) as pool:
        pending = pool.submit(client.ask, "request", method="POST", path=SAVE, token=token, body=WORKOUT)
        wait_for(lambda: lab.pre.ask("state")["holding"], "未观察到在途请求")
        check(not ready(lab.pre.ask("state")), "在途写入不得过关")
        lab.revoke(role)
        result = pending.result()
        check(result.get("closed"), "在途请求未断开")
        lab.tls(role, result, True)
    lab.log("edge", "prepare", [499])
    lab.log("inner", "prepare", [499])
    wait_for(lambda: ready(lab.pre.ask("state")), "旧写入仍未排空")
    lab.disconnected(role, SAVE, token, body=WORKOUT)
    check(ready(lab.pre.ask("state")), "撤权后复读")
    lab.prepared = True
    lab.allow(role, "check")
    lab.refused(role, SAVE, token, body=WORKOUT)
    current = lab.login(role)
    lab.refused(role, SAVE, current, body=WORKOUT)
    lab.refused(role, "/api/trash/sessions", current, body={})
    lab.refused(role, STABLE + "/20/apk", current)
    lab.manifest(role, current, "A")
    lab.revoke(role)
    lab.disconnected(role, SAVE, current, body=WORKOUT, reuse=True)
    check(ready(lab.pre.ask("state")), "检查期数据改变")
    print("H05b 在途连接断开，旧授权及新连接写入被拒，A 仍可独立核对清单", flush=True)


def verify_stage(lab, stage):
    """Check both direct routes and the normal load balancer against the same signed inputs."""
    role = "verify"
    seq = {"paused": 20, "empty": 20, "B": 21, "C": 22}[stage]
    target = f"{STABLE}/{seq}/apk"
    lab.balanced.clear()
    check(lab.main.ask("state")["stage"] == stage, "核验版本")
    for route in ("r1", "r2", "balance"):
        lab.allow(role, route)
        token = lab.login(role)
        if stage == "paused":
            for path in (STABLE, target):
                lab.call(role, path, token, status=503, code=503)
        else:
            uninvited = lab.login(role, invited=False)
            for path in (STABLE, target):
                lab.call(role, path, status=200, code=401)
                lab.call(role, path, uninvited, status=403, code=403)
            for old in range(20, seq):
                lab.call(role, f"{STABLE}/{old}/apk", token, status=404, code=404)
            if stage == "empty":
                check(lab.call(role, STABLE, token)["data"] is None, "空清单")
                lab.call(role, target, token, status=404, code=404)
            else:
                lab.manifest(role, token, stage)
                lab.download(token, stage)
        lab.revoke(role)
    check(lab.balanced == {0, 1}, "负载路径未命中两个独立实例")
    for path in (STABLE, target):
        lab.disconnected("device", path, token)
    print("H05 两个实例和负载路径均已核对", stage, flush=True)
    return token


def move(lab, stage):
    lab.revoke("pre")
    lab.revoke("verify")
    wait_for(lambda: lab.main.ask("state")["active"] == lab.pre.ask("state")["active"] == 0, "读实例排空")
    check(lab.main.ask("stage", stage=stage)["stage"] == stage, "主通道阶段")
    if stage in ("B", "C"):
        state = lab.pre.ask("stage", timeout=150, stage=stage)
        check(state["stage"] == stage and state["workouts"] == state["trash"] == 1 and state["diaries"] == 0,
              "独立副本未保留对账结果")
        if stage == "B":
            check(state["boots"] != lab.a["boots"], "独立副本未换代")
            register(lab.pre, lab.root / "preflight", ["r1"])


def check_replica(lab, stage, main_token):
    role = "pre"
    lab.allow(role, "check")
    own = lab.login(role)
    other = lab.login(role, invited=False)
    lab.manifest(role, own, stage)
    lab.call(role, STABLE, other, status=403, code=403)
    lab.call(role, STABLE, main_token, status=200, code=401)
    for token in (own, main_token):
        lab.refused(role, f"{STABLE}/{lab.data['versions'][stage]['sequence']}/apk", token)
        lab.refused(role, SAVE, token, body=WORKOUT)
    lab.revoke(role)
    return own


# A second process in the same network namespace, with the same UID, but no registration.
# Test both reusing the local forwarder and reaching the protected host socket directly.
PROBE = """
import errno, os, socket, sys
def require(ok):
    if not ok:
        sys.exit(2)
require(os.listdir('/sys/class/net') == ['lo'])
require(not any(os.path.exists(p) for p in ('/edge','/inner','/pre','/main','/bridge','/tls','/fixture')))
for port in sys.argv[1:]:
    with socket.socket() as sock:
        sock.settimeout(2)
        require(sock.connect_ex(('127.0.0.1', int(port))) == errno.ECONNREFUSED)
for family, target in [(socket.AF_INET, ('127.0.0.1',18443)), (socket.AF_UNIX, '/ingress/gate.sock')]:
    with socket.socket(family) as sock:
        sock.settimeout(3)
        sock.connect(target)
        try:
            sock.sendall(b'test')
            require(sock.recv(1) == b'')
        except (BrokenPipeError,ConnectionResetError):
            pass
print('isolated')
"""


def attempts(lab, token):
    before = [p.ask("state") for p in (lab.main, lab.pre)]
    ports = [str(port) for item in before for port in item["ports"]]
    for role, gate in lab.gates.items():
        if role != "device":
            lab.allow(role, "check" if role == "pre" else "balance")
        bad = gate.mismatch
        check(docker("exec", lab.clients[role].ident, "python", "-I", "-c", PROBE, *ports) == "isolated",
              "终端旁路测试")
        check(gate.mismatch == bad + 1, "同 UID 未登记进程")
        lab.revoke(role)

    for source, sender in lab.gates.items():
        for target, receiver in lab.gates.items():
            if source == target:
                continue
            if target != "device":
                lab.allow(target, "check" if target == "pre" else "r1")
            # In this disposable tmpfs only, present a real wrong socket under the fixed mount.
            held = sender.path.with_suffix(".held")
            sender.path.rename(held)
            try:
                os.link(receiver.path, sender.path)
                bad = receiver.mismatch
                lab.disconnected(source, STABLE + "/21/apk", token, gate=target)
                check(receiver.mismatch == bad + 1 and receiver.lease is None, "错接未撤权")
            finally:
                sender.path.unlink(missing_ok=True)
                held.rename(sender.path)
                lab.revoke(target)
    for state, proc in zip(before, (lab.main, lab.pre)):
        after = proc.ask("state")
        check(all(state[k] == after[k] for k in ("boots", "counts", "accepts")), "旁路或错接触达后端")
    print("H05a 六种入口错接、三个未登记进程、各终端直连三份读实例均被拒绝", flush=True)


def swapped_routes(lab, token):
    # Both paths have the same nginx PID and UID. Only the socket registration distinguishes them.
    for layer in ("edge", "inner"):
        lab.allow("pre", "check")
        before = lab.pre.ask("state")
        gate = lab.gates["pre"]
        count = gate.accepted
        check_path = lab.root / layer / "check.sock"
        prepare_path = check_path.with_name("prepare.sock")
        held = check_path.with_suffix(".held")
        check_path.rename(held)
        prepare_path.rename(check_path)
        try:
            lab.disconnected("pre", SAVE, token, body=WORKOUT)
            check(gate.lease is None and gate.accepted == count, "放行了错位的准备接口")
        finally:
            check_path.rename(prepare_path)
            held.rename(check_path)
            lab.revoke("pre")
        after = lab.pre.ask("state")
        check(before["accepts"] == after["accepts"] and after["workouts"] == 1, "错误接口放行写入")
    print("H05a 分别置换两层的检查和准备接口，均在上游连接前拒绝", flush=True)


def restart_checks(lab, token):
    role = "verify"
    path = STABLE + "/21/apk"
    # Each event starts with a working B download. The old TLS connection must fail
    # after removal and a fresh connection must fail until a new explicit binding.
    for event in ("expiry", "receiver", "edge", "inner", "reader", "terminal"):
        lab.allow(role, "r1", seconds=2 if event == "expiry" else 300)
        lab.download(token, "B")
        before = lab.main.ask("state")
        gate = lab.gates[role]
        if event == "expiry":
            wait_for(lambda: gate.lease is None, "绑定未按时到期")
        elif event in ("edge", "inner"):
            handler = getattr(lab, event)
            single_handler(handler)
            check(gate.lease is not None and gate.current, "代理故障前须有有效连接")
            # Interrupt the actual request handler. Never revoke on its behalf.
            docker("kill", "--signal=KILL", handler.ident)
            wait_for(lambda: not handler.alive() and gate.lease is None, "代理退出未撤权")
            lab.disconnected(role, path, token, reuse=True)
            lab.disconnected(role, path, token)
            handler.destroy()
            setattr(lab, event, proxy(lab.cleanup, lab.root, event == "edge"))
        elif event == "terminal":
            lab.clients[role].destroy()
            wait_for(lambda: gate.lease is None, "终端重启未撤权")
            gate.close()
            gate.path.unlink()
            gate.path.parent.rmdir()
            lab.start_terminal(role)
        else:
            lab.revoke(role)
            if event == "reader":
                old = lab.main.ask("state")["boots"]
                new = lab.main.ask("restart", timeout=200)["boots"]
                check(not set(old).intersection(new), "读实例未重启")
                register(lab.main, lab.root / "main", ["r1", "r2"])
            else:
                gate.close()
                gate.path.unlink()
                # Keep the directory mounted by the terminal. Replace only the receiving socket.
                replacement = Ingress(lab.cleanup, lab.root, role, lab.data)
                replacement.register(lab.clients[role])
                lab.gates[role] = replacement
        if event not in ("terminal", "edge", "inner"):
            lab.disconnected(role, path, token, reuse=True)
        lab.disconnected(role, path, token)
        after = lab.main.ask("state")
        check(all(after[k] == before[k] for k in ("accepts", "counts")), "重核前请求到达后端")
        lab.revoke(role)
        print("H04 重核前保持关闭", event, flush=True)
    lab.allow(role, "balance")
    lab.download(token, "B")
    lab.revoke(role)


def exercise(lab):
    transition(lab, prepare(lab))
    # Check-phase restart must not bring back preparation writes.
    previous = lab.pre.ask("state")["boots"]
    after = lab.pre.ask("restart", timeout=150)
    check(previous != after["boots"] and ready(after), "预检副本重启")
    register(lab.pre, lab.root / "preflight", ["r1"])
    try:
        lab.allow("pre", "prepare")
    except RuntimeError as exc:
        check(str(exc) == "准备期权限不可恢复", "预检权限拒绝原因")
    else:
        raise RuntimeError("恢复了旧写权限")
    lab.allow("pre", "check")
    token = lab.login("pre")
    lab.refused("pre", SAVE, token, body=WORKOUT)
    lab.revoke("pre")
    verify_stage(lab, "paused")
    move(lab, "empty")
    verify_stage(lab, "empty")
    move(lab, "B")
    token = verify_stage(lab, "B")
    replica = check_replica(lab, "B", token)
    swapped_routes(lab, replica)
    attempts(lab, token)
    restart_checks(lab, token)
    check_replica(lab, "B", token)
    move(lab, "C")
    token = verify_stage(lab, "C")
    check_replica(lab, "C", token)
    lab.allow("verify", "balance")
    lab.download(token, "C")
    lab.main.ask("revoke")
    for path in (STABLE, STABLE + "/22/apk"):
        lab.call("verify", path, token, status=403, code=403, reuse=True)
    print("H05 C 响应后撤销邀请，原连接继续请求清单及文件均为 403", flush=True)
    # End with an unplanned preflight Java exit, without an explicit revoke.
    lab.allow("pre", "check")
    own = lab.login("pre")
    lab.manifest("pre", own, "C")
    check(lab.pre.ask("fault")["interrupting"], "故障注入")
    wait_for(lambda: not lab.pre.alive() and lab.gates["pre"].lease is None, "意外退出未撤权")
    lab.disconnected("pre", STABLE, own, reuse=True)
    lab.disconnected("pre", STABLE, own)
    lab.pre.destroy()
    print("H04 独立预检读进程意外退出，原连接和重连均无法取件", flush=True)
    lab.close()


if __name__ == "__main__":
    check(sys.platform == "linux" and sys.argv[1:] == ["--synthetic"], "仅供 Linux 主机合成验证")
    with TemporaryDirectory(dir="/dev/shm", prefix="fit-h2-") as temporary, ExitStack() as stack:
        exercise(Lab(stack, Path(temporary)))
