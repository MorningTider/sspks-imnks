"""Bounded policy and evidence model. Project files can supply hints, never execution permissions."""
from __future__ import annotations

import hashlib
import json
from pathlib import Path
import re
from urllib.parse import unquote


PHASES = ("SEED", "VERIFY", "AFTER", "RESTART", "RESTORE")
MODULES = {"archive", "install", "uninstall", "process", "tcp", "http", "files", "sqlite", "api", "upgrade",
           "restart", "backup", "services", "business"}
SERVICES = {"postgres", "mysql", "redis", "rabbitmq"}
METHODS = {"GET", "POST", "PUT", "PATCH", "DELETE"}
IDENTIFIER = re.compile(r"[A-Za-z_][A-Za-z0-9_]{0,63}")
PATH = re.compile(r"[a-zA-Z0-9_.-]+(?:/[a-zA-Z0-9_.-]+)*")
VARIABLE = re.compile(r"\{\{([A-Za-z_][A-Za-z0-9_]*)\}\}")
SENSITIVE = re.compile(r"pass(word|wd)?|api[-_]?key|secret|credential|token|authorization|cookie", re.I)
POLICY_KEYS = {"modules", "mode", "ai", "required", "requireBaseline", "port", "healthPath", "dataPaths", "sqlitePaths",
               "startupSeconds", "retries", "services", "entrypoint", "checks"}
CHECK_KEYS = {"media", "id", "phase", "method", "path", "status", "body", "capture", "expect", "headers"}
BLOCK_HEADERS = {"host", "connection", "content-length", "transfer-encoding", "upgrade", "expect",
                 "trailer", "te", "cookie", "forwarded", "x-real-ip"}
LIMIT = 65536


def require(condition, key="policy"):
    if not condition:
        raise ValueError(key)


def unique(pairs):
    data = dict(pairs)
    require(len(data) == len(pairs), "duplicate")
    return data


def parse(data):
    return json.loads(data, object_pairs_hook=unique, parse_constant=lambda _: require(False))


def read_policy(path):
    require(not path.is_symlink() and path.is_file() and path.stat().st_size <= LIMIT)
    return validate(parse(path.read_bytes()))


def encoded(value):
    return json.dumps(value, sort_keys=True, ensure_ascii=False, allow_nan=False, separators=(",", ":")).encode()


def fingerprint(value):
    return hashlib.sha256(encoded(value)).hexdigest()


def relative(value):
    return (isinstance(value, str) and 0 < len(value) <= 256 and PATH.fullmatch(value)
            and not {".", ".."}.intersection(value.split("/")))


def local_path(path):
    require(isinstance(path, str) and path.isascii() and path.startswith("/") and len(path) <= 1024, "url")
    decoded = unquote(path)
    require(not decoded.startswith("//") and not re.search(r"[\x00-\x20\x7f\\#]", decoded)
            and not {".", ".."}.intersection(decoded.partition("?")[0].split("/")), "url")
    for field in decoded.partition("?")[2].split("&"):
        key, _, value = field.partition("=")
        require(not SENSITIVE.search(key) or VARIABLE.fullmatch(value), "credential")


def validate_template(value, variables, depth=0):
    require(depth <= 10, "depth")
    if isinstance(value, str):
        require(len(value) <= 4096 and not re.search(r"[\x00\r\n]", value))
        require(all(key in variables for key in VARIABLE.findall(value)), "variable")
        require("{{" not in VARIABLE.sub("", value) and "}}" not in VARIABLE.sub("", value), "variable")
    if isinstance(value, list):
        for item in value:
            validate_template(item, variables, depth + 1)
    if isinstance(value, dict):
        for key, item in value.items():
            require(isinstance(key, str) and 0 < len(key) <= 128)
            if SENSITIVE.search(key):
                require(isinstance(item, str) and re.fullmatch(r"(?:Bearer |Basic )?\{\{\w+\}\}", item), "credential")
            validate_template(item, variables, depth + 1)


def validate(policy):
    """Reject unknown controls, raw credentials, arbitrary commands and non-local origins."""
    require(isinstance(policy, dict) and not policy.keys() - POLICY_KEYS and len(encoded(policy)) <= LIMIT)
    require(policy.get("mode", "AUTO") in ("AUTO", "REQUIRED"), "mode")
    if "modules" in policy:
        modules = policy["modules"]
        require(isinstance(modules, list) and 0 < len(modules) <= 16, "modules")
        identifiers = set()
        for ref in modules:
            require(isinstance(ref, dict) and set(ref) == {"id", "revision"}
                    and isinstance(ref["id"], str) and re.fullmatch("[A-Za-z0-9_-]{1,64}", ref["id"])
                    and ref["id"] not in identifiers and type(ref["revision"]) is int
                    and 0 < ref["revision"] < (1 << 63), "modules")
            identifiers.add(ref["id"])
    for name in ("ai", "requireBaseline"):
        require(type(policy.get(name, False)) is bool, name)
    for name, low, high in (("port", 1, 65535), ("startupSeconds", 5, 120), ("retries", 0, 2)):
        if name in policy:
            require(type(policy[name]) is int and low <= policy[name] <= high, name)
    for name, limit in (("required", len(MODULES)), ("dataPaths", 16), ("sqlitePaths", 16),
                        ("checks", 32), ("services", 4), ("entrypoint", 24)):
        items = policy.get(name, [])
        require(isinstance(items, list) and len(items) <= limit, name)
        if name in ("dataPaths", "sqlitePaths", "required"):
            require(all(isinstance(x, str) and (x in MODULES if name == "required" else relative(x))
                        for x in items) and len(set(items)) == len(items), name)
    if "healthPath" in policy:
        local_path(policy["healthPath"])
        require("{{" not in policy["healthPath"])
    if args := policy.get("entrypoint"):
        require(relative(args[0]) and all(isinstance(a, str) for a in args), "entrypoint")
        validate_template(args, {"root", "data", "port", "sample", "password"})
    kinds = set()
    for service in policy.get("services", []):
        require(isinstance(service, dict) and set(service) == {"kind", "version"}, "service")
        kind = service["kind"]
        require(isinstance(kind, str) and kind in SERVICES and kind not in kinds and isinstance(service["version"], str)
                and re.fullmatch(r"[1-9][0-9]?(?:\.[0-9]{1,3}){0,2}", service["version"]), "version")
        kinds.add(kind)
    ids = set()
    checks = policy.get("checks", [])
    for step in checks:
        require(isinstance(step, dict) and not step.keys() - CHECK_KEYS
                and step.get("phase") in PHASES and isinstance(step.get("method", "GET"), str)
                and step.get("method", "GET") in METHODS, "step")
        name = step.get("id")
        require(isinstance(name, str) and re.fullmatch(r"[A-Za-z][A-Za-z0-9_-]{0,47}", name)
                and name not in ids, "id")
        ids.add(name)
        local_path(step.get("path"))
        status = step.get("status", 200)
        require(type(status) is int and 200 <= status <= 599, "status")
        if "media" in step:
            require(step["media"] in ("png", "jpeg", "mp4", "wav") and 200 <= status < 300
                    and not step.get("expect") and not step.get("capture"), "media")
        for key in ("expect", "capture", "headers"):
            require(isinstance(step.get(key, {}), dict) and len(step.get(key, {})) <= 20, key)
        for header, value in step.get("headers", {}).items():
            require(re.fullmatch(r"[a-z][a-z0-9-]{0,63}", header.lower())
                    and header.lower() not in BLOCK_HEADERS and not header.lower().startswith(("proxy-", "x-forwarded-"))
                    and isinstance(value, str), "header")
    variables = {"sample", "password"}
    for phase in PHASES:
        if phase == "RESTORE":
            variables = seeded
        for step in checks:
            if step["phase"] != phase:
                continue
            for key in ("path", "headers", "body", "expect"):
                validate_template(step.get(key), variables)
            for key, selector in step.get("capture", {}).items():
                require(IDENTIFIER.fullmatch(key) and key not in {"sample", "password"}
                        and isinstance(selector, str) and re.fullmatch(r"[A-Za-z0-9_.-]{1,128}", selector), "capture")
                variables.add(key)
        if phase == "SEED":
            seeded = variables.copy()
    return policy
