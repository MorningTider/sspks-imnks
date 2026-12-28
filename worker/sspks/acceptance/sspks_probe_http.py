"""Small HTTP scenario interpreter for distribution-owned isolated exercises.

Endpoints only use container loopback. Assertions and captures describe data. They
cannot call functions, evaluate expressions, read files or execute commands.
"""
import hashlib
import http.client
from http.cookies import SimpleCookie
import json
import re
import secrets
import time
from urllib.parse import urlencode


class Failure(ValueError):
    """Only a fixed check name may leave the sandbox."""


def require(condition, name):
    if not condition:
        raise Failure("probe-" + name)


VARIABLE = re.compile(r"\$\{([a-zA-Z][a-zA-Z0-9_]*)\}")


def render(value, variables):
    if isinstance(value, dict):
        return {render(key, variables): render(item, variables) for key, item in value.items()}
    if isinstance(value, list):
        return [render(item, variables) for item in value]
    if not isinstance(value, str):
        return value
    match = VARIABLE.fullmatch(value)
    if match:
        return variables[match[1]]
    return VARIABLE.sub(lambda match: str(variables[match[1]]), value)


def lookup(data, path):
    """Dot paths support list offsets and unique field=value selectors."""
    for part in path.split(".") if path else ():
        if isinstance(data, list):
            if "=" in part:
                key, expected = part.split("=", 1)
                items = [item for item in data if str(item[key]) == expected]
                if len(items) != 1:
                    raise KeyError(key)
                data = items[0]
            else:
                data = data[int(part)]
        else:
            data = data[part]
    return data


def matches(data, conditions):
    for path, expected in conditions.items():
        try:
            value = lookup(data, path)
        except (KeyError, IndexError, ValueError, TypeError):
            return False
        if isinstance(expected, dict):
            for op, operand in expected.items():
                if op == "nonempty":
                    valid = bool(value) is operand
                elif op == "size":
                    valid = isinstance(value, (list, str, dict)) and len(value) == operand
                elif op == "in":
                    valid = value in operand
                elif op == "contains":
                    valid = isinstance(value, str) and all(fragment in value for fragment in operand)
                elif op == "prefix":
                    valid = isinstance(value, str) and value.startswith(operand)
                elif op == "notPrefix":
                    valid = isinstance(value, str) and not value.startswith(operand)
                elif op == "different":
                    valid = value != operand
                elif op == "positiveId":
                    valid = type(value) is int and value > 0 and operand is True
                else:
                    raise Failure("probe-unrecognized-assertion")
                if not valid:
                    return False
        elif value != expected or isinstance(value, bool) != isinstance(expected, bool):
            return False
    return True


def fixture(name):
    """Private trackerless v1 fixture. SHA-1 here is required by the wire format."""
    require(isinstance(name, str) and 0 < len(name.encode()) <= 255 and name not in (".", "..")
            and not re.search(r"[/\\\x00-\x1f]", name), "torrent-name")
    data = ("SSPKS local sample " + name + "\n").encode()
    info = (f"d6:lengthi{len(data)}e4:name{len(name.encode())}:{name}12:piece lengthi16384e6:pieces20:".encode()
            + hashlib.sha1(data).digest() + b"7:privatei1ee")
    return data, b"d4:info" + info + b"e", hashlib.sha1(info).hexdigest()


def multipart(upload):
    boundary = secrets.token_hex(24)
    fields = upload.get("fields", {})
    body = b"".join(f'--{boundary}\r\nContent-Disposition: form-data; name="{key}"\r\n\r\n{value}\r\n'.encode()
                    for key, value in fields.items())
    field, filename, mime = upload["field"], upload["filename"], upload["type"]
    data = upload["data"]
    header = (f'--{boundary}\r\nContent-Disposition: form-data; name="{field}"; filename="{filename}"\r\n'
              f'Content-Type: {mime}\r\n\r\n').encode()
    payload = data if isinstance(data, bytes) else data.encode()
    return body + header + payload + f"\r\n--{boundary}--\r\n".encode(), "multipart/form-data; boundary=" + boundary


class Client:
    def __init__(self, options, variables):
        self.options = options
        self.variables = variables
        self.cookie = ""

    def send(self, step):
        path = self.options.get("prefix", "") + step["path"]
        port = step.get("port", self.options["port"])
        require(type(port) is int and 0 < port < 65536 and path.startswith("/")
                and not path.startswith("//") and not re.search(r"[\x00-\x20\x7f]", path), "address")
        headers = dict(self.options.get("headers", {}), **step.get("headers", {}))
        data, kind = None, "application/json"
        if "upload" in step:
            data, kind = multipart(step["upload"])
        elif "form" in step:
            data, kind = urlencode(step["form"]), "application/x-www-form-urlencoded"
        elif "body" in step:
            data = json.dumps(step["body"]).encode()
        headers["Content-Type"] = kind
        if self.cookie:
            headers["Cookie"] = self.cookie
        connection = http.client.HTTPConnection("127.0.0.1", port, timeout=self.options.get("timeout", 10))
        try:
            connection.request("POST" if data is not None else "GET", path, data, headers)
            response = connection.getresponse()
            content = response.read((2 << 20) + 1)
            require(len(content) <= 2 << 20, "response-size")
            if 200 <= response.status < 300:
                cookies = SimpleCookie()
                for key, value in response.getheaders():
                    if key.lower() == "set-cookie":
                        cookies.load(value)
                if cookies:
                    self.cookie = "; ".join(m.key + "=" + m.coded_value for m in cookies.values())
            return response.status, content
        finally:
            connection.close()

    def check(self, step):
        label = step["id"]
        status, raw = self.send(step)
        if step.get("reject"):
            require(status in (401, 403) or status == 200 and matches(json.loads(raw), step["reject"]), label)
            return
        require(status in step.get("status", [200]), label)
        if "bytes" in step:
            require(raw == step["bytes"].encode()[:step.get("limit")], label)
            return
        if step.get("text"):
            data = raw.decode()
        else:
            data = json.loads(raw) if raw else None
        if "retryIf" in step and matches(data, step["retryIf"]):
            return False
        require(matches(data, step.get("expect", {})), label)
        captured = {}
        for key, path in step.get("capture", {}).items():
            if isinstance(path, dict):
                try:
                    value = lookup(data, path["path"])
                except KeyError:
                    value = None
                value = value or path["default"]
            else:
                value = lookup(data, path)
            require(value is not None and value != "", label)
            captured[key] = value
        self.variables.update(captured)
        return True

    def execute(self, source):
        step = render(source, self.variables)
        attempts = step.get("attempts", 1)
        safe = not {"form", "body", "upload"}.intersection(step)
        require(type(attempts) is int and 1 <= attempts <= 120 and
                (safe or attempts == 1 or step.get("retryIf")), "attempts")
        for i in range(attempts):
            try:
                if self.check(step) is not False:
                    return
            except (OSError, http.client.HTTPException, ValueError, KeyError, IndexError, TypeError):
                # Never repeat a write on a network, decoding or unknown application error.
                if not safe:
                    raise Failure("probe-" + step["id"]) from None
            if i + 1 < attempts:
                time.sleep(step.get("delay", 1))
        raise Failure("probe-" + step["id"])

    def group(self, name, depth=0):
        require(depth < 8, "group-depth")
        for step in self.options["groups"][name]:
            if "group" in step:
                self.group(step["group"], depth + 1)
            elif "set" in step:
                self.variables.update(render(step["set"], self.variables))
            elif "random" in step:
                self.variables.update({key: secrets.token_hex(size) for key, size in step["random"].items()})
            else:
                self.execute(step)
