"""Apply approved, scalar-only overrides to existing distribution declarations."""
from copy import deepcopy
import hashlib
import re


_SEGMENT = r"[A-Za-z0-9_][A-Za-z0-9_.-]*"
_PATH = re.compile(_SEGMENT + r"(?:/" + _SEGMENT + r")*")
_DEPENDENCY = re.compile(r"([A-Za-z0-9_][A-Za-z0-9_.-]{0,127})>=[0-9]{1,9}(?:\.[0-9]{1,9}){0,3}(?:-[0-9]{1,9})?")


def _require(ok):
    if not ok:
        raise ValueError("Invalid managed acceptance parameters")


def _path(value):
    return isinstance(value, str) and len(value) <= 256 and _PATH.fullmatch(value)


def _url_path(value):
    return isinstance(value, str) and value.startswith("/") and _path(value[1:])


def _prefix(value):
    return value == "/" or isinstance(value, str) and value.endswith("/") and _url_path(value[:-1])


def _integer(low, high):
    return lambda value: type(value) is int and low <= value <= high


def _patch(root, values, changed, prefix, name, valid):
    """Only visit a named leaf in the trusted template. Never traverse input pointers."""
    pointer = f"{prefix}/{name}"
    if pointer not in values:
        return
    original = root[name]
    replacement = values[pointer]
    _require(valid(original) and valid(replacement))
    root[name] = replacement
    changed.add(pointer)


def _aliases(profile, values, changed):
    aliases = profile.get("aliases", {})
    for tool, executable in (("python", r"python(?:3(?:\.[0-9]+)?)?"), ("node", "node")):
        pointer = "/profile/aliases/" + tool
        if pointer not in values:
            continue
        matches = [path for path, name in aliases.items() if name == tool]
        _require(len(matches) == 1)
        replacement = values[pointer]
        for name in (matches[0], replacement):
            _require(_path(name) and re.fullmatch(_SEGMENT + r"/target/(?:[^/]+/)*" + executable, name))
        del aliases[matches[0]]
        _require(replacement not in aliases)
        aliases[replacement] = tool
        changed.add(pointer)


def _application(profile, values, changed):
    http = profile.get("http", {})
    port = _integer(1, 65535)
    timeout = _integer(1, 60)
    if "phasePorts" not in profile:
        _patch(http, values, changed, "/profile/http", "port", port)
    _patch(http, values, changed, "/profile/http", "timeout", timeout)
    _patch(http, values, changed, "/profile/http", "prefix", _prefix)
    for key, steps in http.get("groups", {}).items():
        if not re.fullmatch(r"[A-Za-z0-9_-]{1,64}", key):
            continue
        for index, step in enumerate(steps):
            if "path" not in step:
                continue
            pointer = f"/profile/http/groups/{key}/{index}"
            _patch(step, values, changed, pointer, "attempts", _integer(1, 120))
            _patch(step, values, changed, pointer, "port", port)
            _patch(step, values, changed, pointer, "path", _url_path if _url_path(step["path"]) else _path)
    curl = profile.get("curl", {})
    _patch(curl, values, changed, "/profile/curl", "path", _url_path)
    _patch(curl, values, changed, "/profile/curl", "timeout", timeout)
    for key in ("payload", "backup"):
        _patch(profile.get("marker", {}), values, changed, "/profile/marker", key, _path)
    backup = profile.get("backup", {})
    _patch(backup, values, changed, "/profile/backup", "archive", _path)
    directories = backup.get("directories", [])
    for index in range(len(directories)):
        _patch(directories, values, changed, "/profile/backup/directories", index, _path)
    _require(len(set(directories)) == len(directories))
    _aliases(profile, values, changed)
    postgres = profile.get("postgres", {})
    minimum = 18 if "ioMethod" in postgres else 17 if postgres.get("localeProvider") == "builtin" else 10
    _patch(postgres, values, changed, "/profile/postgres", "major", _integer(minimum, 99))
    for key in ("directory", "bin", "share", "libs"):
        _patch(postgres, values, changed, "/profile/postgres", key, _path)
    extensions = postgres.get("extensions", [])
    for index in range(len(extensions)):
        _patch(extensions, values, changed, "/profile/postgres/extensions", index,
               lambda value: isinstance(value, str) and re.fullmatch(r"[a-z_][a-z_0-9-]{0,62}", value))
    _require(len(set(extensions)) == len(extensions))


def _migration(profile, contract, values, changed):
    for key in ("sourceArchive", "sourceRecord", "sourceTools", "sourceHooks",
                "sourceMigrations", "workingDirectory", "storage"):
        _patch(profile, values, changed, "/profile", key, _path)
    for key in ("migrations", "metadata", "receipt", "inventory"):
        _patch(contract, values, changed, "/contract", key, _path)
    original = contract["dependency"]
    _patch(contract, values, changed, "/contract", "dependency",
           lambda value: isinstance(value, str) and _DEPENDENCY.fullmatch(value)
           and original.split(">=")[0] == value.split(">=")[0])


def apply(bundle, hashes, packages, contracts, groups):
    """Work on this load's private dictionaries. Clone shared profiles separately for each package."""
    _require(isinstance(bundle, dict) and set(bundle) == {"extensionsSha256", "contractsSha256", "rules"}
             and hashes == (bundle["extensionsSha256"], bundle["contractsSha256"])
             and isinstance(bundle["rules"], list) and len(bundle["rules"]) == len(packages))
    remaining = set(packages)
    for rule in bundle["rules"]:
        _require(isinstance(rule, dict) and set(rule) == {"packageId", "revision", "values"}
                 and isinstance(rule["packageId"], str) and rule["packageId"] in remaining
                 and _integer(1, 2**63 - 1)(rule["revision"]) and isinstance(rule["values"], dict))
        package = rule["packageId"]
        remaining.remove(package)
        values = rule["values"]
        if not values:
            continue
        alias = "managed-" + hashlib.sha256(package.encode("utf-8")).hexdigest()
        changed = set()
        if package in contracts:
            contract = contracts[package]
            profiles = groups["migrations"]
            profile = deepcopy(profiles[contract["verifier"]])
            _migration(profile, contract, values, changed)
            contract["verifier"] = alias
        else:
            profiles = groups["profiles"]
            profile = deepcopy(profiles[groups["bindings"][package]])
            _application(profile, values, changed)
            groups["bindings"][package] = alias
        _require(changed == values.keys() and alias not in profiles)
        profiles[alias] = profile
