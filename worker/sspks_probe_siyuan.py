"""Offline SiYuan upgrade probe. Run only in a disposable, networkless container."""
import http.client
from http.cookies import SimpleCookie
import json
import os
from pathlib import Path
import secrets
import shutil
import subprocess
import tarfile
import time
from contextlib import contextmanager


def require(condition, phase):
    if not condition:
        raise ValueError("siyuan-" + phase)


# The pinned runner lacks curl. This adapter handles exactly the kernel readiness request.
VERSION_REQUEST = '''#!/usr/local/bin/python3 -IB
import http.client, sys
url = "http://127.0.0.1:6806/api/system/version"
if sys.argv[1:] != ["-q", "--noproxy", "*", "-fs", "--max-time", "2", "-H",
                    "Content-Type: application/json", "-d", "{}", url]:
    sys.exit(2)
conn = http.client.HTTPConnection("127.0.0.1", 6806, timeout=2)
conn.request("POST", "/api/system/version", b"{}", {"Content-Type": "application/json"})
reply = conn.getresponse()
if reply.status != 200:
    sys.exit(1)
sys.stdout.buffer.write(reply.read(8192))
'''


def command(root, state, script, *args, **extras):
    env = {"PATH": str(state / "tools") + ":/usr/local/bin:/usr/bin:/bin", "LANG": "C.UTF-8",
           "SYNOPKG_PKGDEST": str(root), "SYNOPKG_PKGVAR": str(state),
           "SYNOPKG_TEMP_LOGFILE": str(state / "dsm.log"), **extras}
    scripts = Path(str(root) + "-scripts")
    result = subprocess.run([str(scripts / script), *args], env=env, cwd=state, timeout=150,
                            stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    require(result.returncode == 0, "-".join((script, *args)))
    log = state / "dsm.log"
    require(not os.path.lexists(log) or (log.is_file() and log.stat().st_size == 0), "dsm-notification")


class Kernel:
    def __init__(self):
        self.cookie = ""

    def send(self, path, body, content_type="application/json"):
        client = http.client.HTTPConnection("127.0.0.1", 6806, timeout=20)
        try:
            headers = {"Content-Type": content_type, "Cookie": self.cookie}
            client.request("POST", "/api/" + path, body, headers)
            response = client.getresponse()
            if response.status == 200:
                cookies = SimpleCookie()
                for key, value in response.getheaders():
                    if key.lower() == "set-cookie":
                        cookies.load(value)
                if cookies:
                    self.cookie = "; ".join(m.key + "=" + m.coded_value for m in cookies.values())
            return response.status, response.read(2 * 1024 * 1024)
        finally:
            client.close()

    def post(self, path, **payload):
        status, data = self.send(path, json.dumps(payload).encode())
        path = path.replace("/", "-").lower()
        require(status == 200, path + "-status")
        result = json.loads(data)
        require(result.get("code") == 0, path + "-result")
        return result.get("data")

    def login(self, code):
        status, body = self.send("notebook/lsNotebooks", b"{}")
        require(status in (401, 403) or (status == 200 and json.loads(body)["code"] != 0), "anonymous")
        status, body = self.send("system/loginAuth", json.dumps({"authCode": secrets.token_hex(16)}).encode())
        require(status in (401, 403) or (status == 200 and json.loads(body)["code"] != 0), "wrong-code")
        self.post("system/loginAuth", authCode=code, captcha="", rememberMe=False)
        self.post("notebook/lsNotebooks")

    def write(self, sample):
        name = "验收" + sample
        book = self.post("notebook/createNotebook", name=name)["notebook"]
        filename = sample + ".txt"
        content = sample.encode()
        boundary = secrets.token_hex(16)
        parts = [b'path"\r\n\r\n/data/assets/' + filename.encode(), b'isDir"\r\n\r\nfalse',
                 b'file"; filename="' + filename.encode() + b'"\r\nContent-Type: text/plain\r\n\r\n' + content]
        body = b"".join(b"--" + boundary.encode() + b'\r\nContent-Disposition: form-data; name="' + item
                        + b"\r\n" for item in parts) + b"--" + boundary.encode() + b"--\r\n"
        status, raw = self.send("file/putFile", body, "multipart/form-data; boundary=" + boundary)
        require(status == 200 and json.loads(raw)["code"] == 0, "upload")
        request = json.dumps({"notebook": book["id"], "path": "/验收笔记",
                              "markdown": f"升级验收 {sample}\n\n[测试附件](assets/{filename})"}).encode()
        # A newly created notebook may not yet accept writes. Never retry transport errors.
        for _ in range(40):
            status, raw = self.send("filetree/createDocWithMd", request)
            require(status == 200, "write")
            result = json.loads(raw)
            if result["code"] == 0:
                return book["id"], result["data"], sample
            require(result["code"] == -1 and result.get("msg") == "document metadata is not ready", "write")
            time.sleep(0.25)
        raise ValueError("siyuan-notebook-ready")

    def read(self, record):
        book, doc, sample = record
        books = self.post("notebook/lsNotebooks")
        require(any(item["id"] == book for item in books["notebooks"]), "notebook")
        note = self.post("export/exportMdContent", id=doc)["content"]
        require("升级验收 " + sample in note and "assets/" + sample + ".txt" in note, "note")
        status, raw = self.send("file/getFile", json.dumps({"path": f"/data/assets/{sample}.txt"}).encode())
        require(status == 200 and raw == sample.encode(), "attachment")


def setup(state):
    tools = state / "tools"
    tools.mkdir(mode=0o700)
    adapter = tools / "curl"
    adapter.write_text(VERSION_REQUEST)
    adapter.chmod(0o700)


@contextmanager
def service(root, state, code):
    command(root, state, "start-stop-status", "start")
    try:
        command(root, state, "start-stop-status", "status")
        client = Kernel()
        client.login(code)
        yield client
    finally:
        command(root, state, "start-stop-status", "stop")


def restore(archive, state, code):
    with tarfile.open(archive, "r:") as backup:
        names = set()
        for entry in backup:
            path = Path(entry.name)
            require(path.parts and ".." not in path.parts and not path.is_absolute() and path not in names
                    and (entry.isfile() or entry.isdir()), "unsafe-backup")
            names.add(path)
        require({path.parts[0] for path in names} == {"workspace", "home", "access-code"}, "backup-contents")
        state.mkdir(mode=0o700)
        for entry in backup:
            destination = state / entry.name
            if entry.isdir():
                destination.mkdir(mode=0o700, parents=True, exist_ok=True)
            else:
                destination.parent.mkdir(mode=0o700, parents=True, exist_ok=True)
                with backup.extractfile(entry) as content, destination.open("xb") as output:
                    shutil.copyfileobj(content, output)
    require((state / "access-code").read_text().strip() == code and (state / "workspace").is_dir()
            and (state / "home").is_dir(), "restore")


def run(previous: Path, target: Path, state: Path):
    setup(state)
    code = secrets.token_hex(16)
    command(previous, state, "postinst", wizard_access_code=code)
    with service(previous, state, code) as old:
        record = old.write(secrets.token_hex(12))
        old.read(record)
    command(target, state, "preupgrade", SYNOPKG_PKGDEST=str(previous))
    restored = state / "restore"
    restore(state / "preupgrade.tar", restored, code)
    setup(restored)
    command(target, state, "postupgrade")
    with service(target, state, code) as new:
        if os.environ["SSPKS_CLEANUP"] == "1":
            require(not os.path.lexists(state / "preupgrade.tar")
                    and not os.path.lexists(state / ".sspks-upgrade-pending"), "cleanup")
        else:
            require((state / "preupgrade.tar").is_file(), "retention")
        new.read(record)
        saved = new.write(secrets.token_hex(12))
        new.read(saved)
    with service(target, state, code) as restart:
        restart.read(record)
        restart.read(saved)
    with service(previous, restored, code) as original:
        original.read(record)
