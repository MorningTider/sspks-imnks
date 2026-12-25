#!/usr/bin/env python3
"""独立于 SSPKS 的本机恢复控制台。只接收受信运维清单中的备份编号。"""
import argparse
import contextlib
import ctypes
import errno
import fcntl
import getpass
import http.client
import http.server
import json
import os
from pathlib import Path
import secrets
import socket
import subprocess
import sys
import tempfile
import threading
import time
from types import SimpleNamespace

if __package__:
    from . import sspks_backup as backup
else:
    import sspks_backup as backup

require = backup.require
CONFIG_KEYS = {"root", "live", "jar", "mvc", "mvcSha256", "admin", "device", "firmware", "backups"}
SWITCH_KEYS = {"control", "controlSha256", "platformPort"}
LOOPBACK = "127.0.0.1"


def owned(path, mode=0o022):
    entry = path.lstat()
    require(not path.is_symlink() and entry.st_uid == os.geteuid() and not entry.st_mode & mode,
            "请检查运维配置和目录属主、权限或链接")
    return entry.st_dev, entry.st_ino


def trusted_file(path, digest):
    entry = backup.normal_file(path).stat()
    require(entry.st_uid in {0, os.geteuid()} and not entry.st_mode & 0o022 and entry.st_nlink == 1
            and backup.SHA.fullmatch(digest) and backup.sha(path) == digest, "运维工具摘要或权限不匹配")


def sync(directory):
    fd = os.open(directory, os.O_RDONLY | os.O_DIRECTORY)
    try:
        os.fsync(fd)
    finally:
        os.close(fd)


def exchange(first, second):
    """单次原子交换，拒绝两次 rename 之间留下空目标。"""
    libc = ctypes.CDLL(None, use_errno=True)
    if sys.platform.startswith("linux") and hasattr(libc, "renameat2"):
        status = libc.renameat2(-100, os.fsencode(first), -100, os.fsencode(second), 2)
    elif sys.platform == "darwin" and hasattr(libc, "renamex_np"):
        status = libc.renamex_np(os.fsencode(first), os.fsencode(second), 2)
    else:
        raise backup.InvalidBackup("当前系统无法原子交换数据目录")
    require(status == 0, "文件系统不支持同卷原子交换或权限不足")


class Recovery:
    """One operator, one active plan. Browser input never selects files, hosts, commands or secrets."""

    def __init__(self, config):
        owned(backup.normal_file(config), 0o077)
        raw = backup.read_json(config)
        self.enabled = raw.get("allowSwitch", False)
        require(type(self.enabled) is bool and set(raw) - {"allowSwitch"} ==
                CONFIG_KEYS | (SWITCH_KEYS if self.enabled else set()), "运维配置项不完整或存在未知字段")
        self.config = config.resolve()
        self.config_hash = backup.sha(config)
        self.plan = raw
        self.names = raw["backups"]
        require(isinstance(self.names, dict) and 0 < len(self.names) <= 1000
                and all(backup.NAME.fullmatch(name) and backup.SHA.fullmatch(digest)
                        for name, digest in self.names.items()), "请配置备份编号与独立保管的清单摘要")
        self.root = self.path("root", directory=True)
        self.live = self.path("live", directory=True)
        self.parent = self.live.parent
        owned(self.parent)
        owned(self.root, 0o077)
        self.live_identity = owned(self.live)
        self.root_identity = owned(self.root)
        require(not self.live.is_mount() and self.live.stat().st_dev == self.parent.stat().st_dev,
                "恢复目标必须是同卷的独立目录")
        backup.separate(self.live, self.root)
        self.jar = self.path("jar")
        self.mvc = self.path("mvc")
        self.files = [self.jar, self.mvc, self.config]
        if self.enabled:
            require(not any(self.live.iterdir()) or (self.live / "platform.db").is_file(),
                    "指定的运行目录必须为空，或包含平台数据库")
            self.control = self.path("control")
            self.files.append(self.control)
            self.port = raw["platformPort"]
            require(type(self.port) is int and 1 <= self.port <= 65535 and os.access(self.control, os.X_OK),
                    "请核对平台本机端口和控制程序执行权限")
        for file in self.files:
            backup.separate(file, self.root)
            backup.separate(file, self.live)
        self.active = self.parent / (".sspks-" + self.live.name + ".switching")
        self.lock = threading.Lock()
        self.state = {"stage": "READY", "message": "选择一个已登记摘要的备份。", "name": "", "busy": False}
        self.candidate = None
        self.deadline = None
        self.challenge = None
        self.validate()

    def path(self, key, directory=False):
        value = Path(self.plan[key])
        require(value.is_absolute() and not value.is_symlink(), "配置路径须为绝对路径且不能是链接")
        return backup.directory(value) if directory else backup.normal_file(value).resolve(strict=True)

    def validate(self):
        owned(self.config, 0o077)
        owned(self.parent)
        require(self.config_hash == backup.sha(self.config) and owned(self.live) == self.live_identity
                and owned(self.root, 0o077) == self.root_identity and not os.path.lexists(self.active),
                "配置或目录已更换，或存在中断的切换。请在主机核对后重启控制台")
        trusted_file(self.mvc, self.plan["mvcSha256"])
        if self.enabled:
            trusted_file(self.control, self.plan["controlSha256"])

    def update(self, **changed):
        with self.lock:
            self.state.update(changed)

    def status(self):
        with self.lock:
            return dict(self.state, options=sorted(self.names, reverse=True), enabled=self.enabled,
                        target=self.live.name, device=self.plan["device"], firmware=self.plan["firmware"])

    def submit(self, data, *, background=True):
        require(isinstance(data, dict) and set(data) == {"action", "name", "confirm"}
                and all(isinstance(v, str) for v in data.values()), "请求格式不正确")
        action, name = data["action"], data["name"]
        with self.lock:
            require(name in self.names and not self.state["busy"], "任务执行中或未授权此备份")
            stage = self.state["stage"]
            require(stage not in ("SWITCHED", "REVERTED", "REVIEW"), "本轮切换已结束")
            if action == "switch":
                require(self.enabled and stage == "DRILLED" and name == self.state["name"]
                        and time.monotonic() < self.deadline and data["confirm"] == self.challenge,
                        "请完成接口演练并在 15 分钟内输入本次确认词")
            else:
                require(not data["confirm"] and (action == "preview" or
                        (action == "drill" and stage == "PREVIEWED" and name == self.state["name"])),
                        "请先预览同一个备份")
            self.challenge = None
            self.state.pop("confirm", None)
            if action == "preview":
                self.state.pop("report", None)
            self.state.update(busy=True, name=name, message={"preview":"正在核对清单与完整性",
                              "drill":"正在隔离目录中验证登录、目录与下载", "switch":"正在复核演练副本"}[action])
        if background:
            threading.Thread(target=self.run, args=(action, name), daemon=False).start()
        else:
            self.run(action, name)

    def run(self, action, name):
        try:
            with contextlib.ExitStack() as locks:
                for file, kind in ((self.parent, fcntl.LOCK_EX), (self.root / ".sspks-backup.lock", fcntl.LOCK_SH)):
                    flags = os.O_RDONLY | os.O_DIRECTORY if file == self.parent else os.O_CREAT | os.O_RDWR
                    fd = os.open(file, flags | os.O_NOFOLLOW, 0o600)
                    locks.callback(os.close, fd)
                    fcntl.flock(fd, kind | fcntl.LOCK_NB)
                self.validate()
                if action == "switch":
                    self.switch(name)
                else:
                    self.restore(action, name)
        except Exception as exc:
            if os.path.lexists(self.active):
                self.update(stage="REVIEW", message="切换状态未确认。保持维护隔离，请在主机核查切换记录和两个目录。")
            else:
                self.update(stage="FAILED", message=str(exc) if isinstance(exc, backup.InvalidBackup)
                            else "操作失败。请检查备份锁、目录权限、工具与可用空间。")
        finally:
            self.update(busy=False)

    def restore(self, action, name):
        cfg = self.plan
        if action == "drill":
            self.stage = Path(tempfile.mkdtemp(dir=self.parent, prefix=".sspks-drill-"))
            self.candidate = self.stage / "data"
            target = self.candidate
        else:
            target = self.parent / (".sspks-preview-" + secrets.token_hex(12))
        args = SimpleNamespace(action=action, backup=self.root / name, output=target, jar=self.jar,
                               digest=self.names[name], admin=cfg["admin"], mvc=self.mvc,
                               mvc_digest=cfg["mvcSha256"], device=cfg["device"], firmware=cfg["firmware"])
        report = backup.restore(args)
        require(report["name"] == name and report["manifestSha256"] == self.names[name], "编号与摘要不匹配")
        if action == "preview":
            self.update(stage="PREVIEWED", report=report, message="备份和工具校验通过，可执行接口演练。")
            return
        require(report["mvc"]["adminSessionVerified"] and report["mvc"]["dsmDownloads"] > 0,
                "接口演练未通过")
        self.candidate_identity = owned(target, 0o077)
        self.stage_identity = owned(self.stage, 0o077)
        self.deadline = time.monotonic() + 900
        self.challenge = "切换 " + secrets.token_hex(4) if self.enabled else None
        self.update(stage="DRILLED", report=report, confirm=self.challenge,
                    message="接口演练已通过。" + ("请先核对切换范围。" if self.enabled else "当前仅获授权演练。"))

    def control_action(self, verb):
        trusted_file(self.control, self.plan["controlSha256"])
        subprocess.run([str(self.control), verb], stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL,
                       stderr=subprocess.DEVNULL, cwd=self.control.parent, env={"PATH":os.defpath},
                       timeout=120, check=True)

    def stop(self):
        self.control_action("stop")
        self.control_action("stopped")
        with socket.socket() as client:
            client.settimeout(2)
            require(client.connect_ex((LOOPBACK, self.port)) == errno.ECONNREFUSED,
                    "服务端口仍在监听，禁止切换")

    def start(self):
        self.control_action("start")
        for i in range(30):
            conn = http.client.HTTPConnection(LOOPBACK, self.port, timeout=2)
            try:
                conn.request("GET", "/api/health", headers={"Connection":"close"})
                response = conn.getresponse()
                data = json.loads(response.read(8192))
                if response.status == 200 and data["code"] == "0" and data["data"]["status"] == "UP":
                    self.control_action("verify")
                    return
            except (OSError, ValueError, TypeError, KeyError, http.client.HTTPException):
                pass
            finally:
                conn.close()
            if i < 29:
                time.sleep(1)
        raise backup.InvalidBackup("本机平台健康检查超时")

    def swap(self, before, after):
        require(owned(self.live) == before and owned(self.candidate) == after,
                "待切换目录已变化，保留现场")
        exchange(self.live, self.candidate)

    def journal(self, phase):
        record = {"phase":phase, "live":self.live.name, "original":self.live_identity,
                  "staging":self.stage.name, "candidate":self.candidate_identity,
                  "backup":self.state["name"], "digest":self.names[self.state["name"]]}
        backup.write_json(self.stage / (phase + ".json"), record)
        sync(self.stage)
        sync(self.parent)

    def finish(self, phase, message):
        self.journal(phase)
        self.active.unlink()
        sync(self.parent)
        self.update(stage=phase, message=message, retained=self.stage.name)

    def switch(self, name):
        require(owned(self.stage, 0o077) == self.stage_identity and
                owned(self.candidate, 0o077) == self.candidate_identity,
                "演练目录发生变化，请重做演练")
        report = self.candidate / "drill-result.json"
        require(backup.read_json(report) == self.state["report"], "演练报告已改变")
        report.rename(self.stage / report.name)
        # Validate the staged bytes themselves immediately before the switch.
        backup.inspect(self.candidate, self.jar, self.names[name], self.plan["admin"], check_downloads=True)
        for entry in ("manifest.json", "manifest.sha256", "settings.json"):
            (self.candidate / entry).rename(self.stage / entry)
        for entry in ("artifacts", "dependencies"):
            (self.candidate / entry).mkdir(mode=0o700, exist_ok=True)
        with tempfile.TemporaryDirectory(dir=self.stage) as a, tempfile.TemporaryDirectory(dir=self.stage) as b:
            exchange(Path(a), Path(b))
        # Leave a durable record even on hard interruption. Never retry an uncertain switch from HTTP.
        self.validate()
        backup.write_json(self.active, {"stage":self.stage.name, "name":name,
                                        "original":self.live_identity, "candidate":self.candidate_identity})
        self.journal("PREPARED")
        self.update(message="正在停止写入并复核服务状态")
        self.stop()
        self.journal("STOPPED")
        try:
            self.swap(self.live_identity, self.candidate_identity)
            self.journal("EXCHANGED")
            self.update(message="已切换，正在验证恢复后的服务")
            self.start()
        except BaseException:
            self.update(message="新服务未通过验证，正在回切原目录")
            if owned(self.live) == self.candidate_identity:
                self.stop()
                self.swap(self.candidate_identity, self.live_identity)
            require(owned(self.live) == self.live_identity and owned(self.candidate) == self.candidate_identity,
                    "切换现场需人工复核")
            self.journal("REVERTING")
            self.start()
            self.finish("REVERTED", "切换未通过，已回切并验证原服务。失败现场已保留。")
            return
        self.finish("SWITCHED", "恢复后的服务已通过检查，原数据目录已保留。请核对业务后解除维护隔离。")


PAGE = """<!doctype html><html lang="zh-CN"><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1"><title>SSPKS · 平台恢复</title>
<style nonce="CSP_NONCE">
*{box-sizing:border-box}[hidden]{display:none!important}body{margin:0;background:#f2f7f6;color:#18383c;font:15px/1.65 system-ui,sans-serif}
main{max-width:820px;margin:auto;padding:6vh 20px}header{display:flex;align-items:center;justify-content:space-between}
h1{font-size:26px;margin:5px 0}h2{font-size:17px;margin:0 0 12px}
p{margin:6px 0 14px}small,dt,header{color:#4d696a}header{font-weight:650}
article{background:white;border:1px solid #d3e1df;border-radius:12px;padding:22px;margin:16px 0}
select,input,button{font:inherit;color:inherit;border:1px solid #a9bfbd;border-radius:7px;background:#fff;padding:8px 12px;max-width:100%}
select,input{width:100%;margin:6px 0 12px}button{cursor:pointer;font-weight:650;margin:4px 10px 0 0}
button:enabled{background:#0a716a;border-color:#0a716a;color:white}button:disabled{opacity:.5;cursor:default}
#change:enabled{background:#a8392d;border-color:#a8392d}#status{background:#def2ee;color:#075750;border-radius:8px;padding:14px}
#status.danger{background:#ffebe6;color:#943725}dl{display:grid;grid-template-columns:1fr 1fr;gap:6px}dd{margin:0;text-align:right;font-weight:650}
code{overflow-wrap:anywhere;font-size:13px}#auth{color:#923a2c}article[hidden]{display:none}
</style>
<main>
<header><span>SSPKS</span><span>本机运维 · 独立恢复控制台</span></header>
<h1>平台备份与恢复</h1>
<p id="summary">正在核实授权范围…</p><p id="auth" role="alert"></p>
<div id="status" role="status">连接中…</div>
<article><h2>1　核对备份</h2>
<label>已登记的备份<select id="options" disabled></select></label>
<button disabled id="preview">预览并校验</button>
<div id="report" hidden><dl id="stats"></dl><small>清单 SHA-256</small><br><code id="digest"></code></div></article>
<article><h2>2　隔离演练</h2>
<p>在新目录中复核管理员登录、公开目录、DSM 兼容性和分段下载。现有服务保持运行。</p>
<button disabled id="drill">执行接口演练</button><dl id="evidence"></dl></article>
<article id="confirmBox" hidden><h2>3　确认切换</h2>
<p>将暂停写入并替换整个数据目录，备份后的记录不会合并。启动或验证失败会尝试回切。确认维护隔离和密钥、签名撤销记录后再继续。</p>
<label>输入本次确认词 <strong id="phrase"></strong><input id="answer" autocomplete="off" spellcheck="false"></label>
<button disabled id="change">停止服务并切换</button></article>
<article id="archive" hidden><h2>切换记录</h2><code id="retained"></code><p>此目录与现用数据目录同级，保留未启用的数据和操作记录。</p></article>
</main><script nonce="CSP_NONCE">
const $=id=>document.getElementById(id);
const token=location.hash.slice(1);
history.replaceState(null,"",location.pathname);
let state={},loading=false;
const fmt=new Intl.NumberFormat("zh-CN");
function toggle(){
 const locked=loading||state.busy||["SWITCHED","REVERTED","REVIEW"].includes(state.stage);
 const selected=$("options").value===state.name;
 $("options").disabled=locked;
 $("preview").disabled=locked||!$("options").value;
 $("drill").disabled=locked||!selected||state.stage!=="PREVIEWED";
 $("report").hidden=!selected||!state.report;
 $("evidence").hidden=!selected;
 $("confirmBox").hidden=!selected||!state.confirm;
 $("change").disabled=locked||!selected||!state.confirm||$("answer").value!==state.confirm;
}
function display(id,values){
 const parent=$(id); parent.replaceChildren();
 for(const [label,value] of Object.entries(values)){
  const title=document.createElement("dt"),item=document.createElement("dd");
  title.textContent=label;item.textContent=value;parent.append(title,item);
 }
}
function render(){
 if(!$("options").options.length){
  for(const name of state.options) $("options").add(new Option(name,name));
  if(state.name) $("options").value=state.name;
 }
 $("summary").textContent=(state.enabled?"已授权切换":"仅预览与演练")+" · 目标目录 "+state.target+" · "+state.device+" · DSM "+state.firmware;
 $("status").textContent=state.message;
 $("status").classList.toggle("danger",["FAILED","REVIEW","REVERTED"].includes(state.stage));
 $("archive").hidden=!state.retained;
 $("retained").textContent=state.retained||"";
 $("phrase").textContent=state.confirm||"";
 if(state.report){
  const {counts,bytes,manifestSha256,mvc}=state.report;
  display("stats",{"文件合计":(bytes/1048576).toFixed(2)+" MiB","项目 / 流水线":counts.upstream_projects+" / "+counts.upstream_workflows,
   "组包修订":fmt.format(counts.spk_build_pipeline_revisions),"已发布 / 制品总数":counts.published+" / "+counts.artifacts,
   "依赖归档":fmt.format(counts.dependencies),"签名证书":fmt.format(counts.signingCertificates||0)});
  $("digest").textContent=manifestSha256;
  display("evidence",mvc?{"管理员会话":"通过","公开版本":mvc.publicVersions,"DSM 下载":mvc.dsmDownloads,"下载字节":fmt.format(mvc.dsmBytes)}:{});
 }else display("evidence",{});
}
async function request(action){
 loading=true;toggle();$("auth").textContent="";
 const data=action?{action,name:$("options").value,confirm:action==="switch"?$("answer").value:""}:{};
 try {
  const r=await fetch(action?"/operation":"/status",{method:"POST",credentials:"omit",cache:"no-store",
    headers:{"Content-Type":"application/json","X-Recovery-Token":token},body:JSON.stringify(data)});
  if(!r.ok) throw Error(r.status===403?"此页面未授权。请使用主机终端提供的完整地址。":"未受理，请核对当前步骤和确认词。");
  state=await r.json();render(); if(state.busy)setTimeout(()=>request(),1200);
 }catch(error){$("auth").textContent=error.message+"  如连接中断，请先在主机核对切换记录。"}
 finally{loading=false;toggle()}
}
$("options").onchange=()=>{$("answer").value="";toggle()};
$("answer").oninput=toggle;
$("preview").onclick=()=>request("preview");
$("drill").onclick=()=>request("drill");
$("change").onclick=()=>request("switch");
request();
</script></html>"""


class Console(http.server.ThreadingHTTPServer):
    def __init__(self, recovery, port=0):
        super().__init__((LOOPBACK, port), Request)
        self.recovery = recovery
        self.token = secrets.token_urlsafe(32)
        self.authority = LOOPBACK + ":" + str(self.server_port)


class Request(http.server.BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass

    def setup(self):
        super().setup()
        self.connection.settimeout(6)

    def send(self, status, body=b"", nonce=None):
        self.send_response(status)
        self.send_header("Content-Type", ("text/html" if nonce else "application/json") + "; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Cache-Control", "no-store")
        self.send_header("X-Content-Type-Options", "nosniff")
        self.send_header("Referrer-Policy", "no-referrer")
        self.send_header("Cross-Origin-Resource-Policy", "same-origin")
        self.send_header("X-Frame-Options", "DENY")
        if nonce:
            self.send_header("Content-Security-Policy", "default-src 'none'; script-src 'nonce-" + nonce +
                             "'; style-src 'nonce-" + nonce + "'; connect-src 'self'; frame-ancestors 'none'; "
                             "base-uri 'none'; form-action 'none'")
        self.end_headers()
        self.wfile.write(body)

    def do_GET(self):
        if self.path != "/" or self.headers.get_all("Host") != [self.server.authority]:
            return self.send(404)
        nonce = secrets.token_urlsafe(24)
        self.send(200, PAGE.replace("CSP_NONCE", nonce).encode(), nonce)

    def do_POST(self):
        if (self.headers.get_all("Host") != [self.server.authority] or
                self.headers.get_all("Origin") != ["http://" + self.server.authority] or
                not secrets.compare_digest(self.headers.get("X-Recovery-Token", "").encode(), self.server.token.encode())
                or self.headers.get_all("Content-Type") != ["application/json"]
                or self.headers.get("Transfer-Encoding") or len(self.headers.get_all("Content-Length", [])) != 1):
            return self.send(403)
        try:
            length = int(self.headers["Content-Length"])
            require(0 < length <= 1024, "请求大小不正确")
            data = json.loads(self.rfile.read(length))
            if self.path == "/operation":
                self.server.recovery.submit(data)
            elif self.path != "/status" or data != {}:
                return self.send(404)
            self.send(200, json.dumps(self.server.recovery.status()).encode())
        except (ValueError, backup.InvalidBackup):
            self.send(400)


def main():
    os.umask(0o077)
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--config", type=Path, required=True)
    parser.add_argument("--port", type=int, default=0)
    args = parser.parse_args()
    try:
        recovery = Recovery(args.config)
        if not os.environ.get("SSPKS_DRILL_PASSWORD"):
            os.environ["SSPKS_DRILL_PASSWORD"] = getpass.getpass("演练管理员的密码（仅当前进程） ")
        with Console(recovery, args.port) as server:
            print("仅在可信终端使用，关闭控制台后地址失效。", flush=True)
            print("http://" + server.authority + "/#" + server.token, flush=True)
            server.serve_forever()
    except KeyboardInterrupt:
        return 0
    except (OSError, KeyError, ValueError, TypeError, OverflowError, backup.InvalidBackup) as exc:
        print(str(exc) if isinstance(exc, backup.InvalidBackup) else "请检查运维配置、权限和端口", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
