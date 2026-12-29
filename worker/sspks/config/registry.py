"""Load the distribution and optional operator-only verification declarations."""
from contextlib import contextmanager
from contextvars import ContextVar
import hashlib
import json
import os
import re
from pathlib import Path
import tempfile

from sspks.config import managed

LIMIT = 4 << 20
BASELINE = "baseline.json"
CONTRACTS = "upgrade-contracts.json"
EXTENSIONS = "acceptance-extensions.json"
BUNDLED = Path(__file__).resolve().parent
MANAGED = "SPK_MANAGED_ACCEPTANCE"
MANAGED_DIGEST = "SPK_MANAGED_ACCEPTANCE_SHA256"
_LEASE = ContextVar("acceptance_lease", default=None)


def _unique(pairs):
    result = dict(pairs)
    if len(result) != len(pairs):
        raise ValueError("Duplicate verification key")
    return result


def content(directory, name):
    path = directory / name
    if not path.is_file() or path.is_symlink() or path.stat().st_size > LIMIT:
        raise ValueError("Missing trusted verification file")
    return path.read_bytes()


def _read(directory, name):
    return _decode(content(directory, name))


def _decode(raw):
    value = json.loads(raw, object_pairs_hook=_unique)
    if not isinstance(value, dict):
        raise ValueError("Invalid verification declarations")
    return value


def _add(target, extra):
    if not isinstance(extra, dict):
        raise ValueError("Invalid verification group")
    for name, value in extra.items():
        if name in target and target[name] != value:
            raise ValueError("Existing verification rules cannot be replaced")
        target[name] = value


FAMILIES = _read(BUNDLED, "architectures.json")


def architecture(value):
    targets = set(value.lower().split())
    matches = [name for name, chips in FAMILIES.items() if targets and targets.issubset(chips)]
    return matches[0] if len(matches) == 1 else None


def acceptance_runners():
    """Read the optional, deployment-owned pins. Never use files from a project or SPK."""
    configured = os.environ.get("SPK_ACCEPTANCE_CONFIG")
    if not configured:
        return {}
    directory = Path(configured)
    if not directory.is_absolute() or directory.resolve() != directory or not directory.is_dir():
        raise ValueError("Invalid trusted verification directory")
    name = "acceptance-runners.json"
    if not os.path.lexists(directory / name):
        return {}
    pins = _read(directory, name)
    for platform, fields in pins.items():
        if (platform not in {"linux/amd64", "linux/arm64"} or not isinstance(fields, dict)
                or not fields or fields.keys() - {"imageId", "manifest"}
                or any(not isinstance(value, str) or not re.fullmatch(r"sha256:[0-9a-f]{64}", value)
                       for value in fields.values())):
            raise ValueError("Invalid acceptance runner pin")
    return pins


def baseline_bytes(directory):
    """Read both files as one version. A damaged installation must never act like a new install."""
    manifest = _read(directory, BASELINE)
    if (set(manifest) != {CONTRACTS, EXTENSIONS} or
            not all(isinstance(value, str) for value in manifest.values())):
        raise ValueError("Invalid verification manifest")
    files = {name: content(directory, name) for name in manifest}
    if any(hashlib.sha256(raw).hexdigest() != manifest[name] for name, raw in files.items()):
        raise ValueError("Verification baseline mismatch")
    return files


def baseline(directory):
    return _baseline(baseline_bytes(directory))


def _baseline(files):
    contracts = _decode(files[CONTRACTS])
    groups = _decode(files[EXTENSIONS])
    try:
        _validate(contracts, groups)
    except (KeyError, TypeError, AttributeError) as exc:
        raise ValueError("Incomplete verification baseline") from exc
    return contracts, groups


def _hashes(files):
    return tuple(hashlib.sha256(files[name]).hexdigest() for name in (EXTENSIONS, CONTRACTS))


def installed_hashes():
    """The lease contract only covers the distributed baseline, including upgraded installations."""
    return _hashes(baseline_bytes(BUNDLED))


def managed_source():
    """Only isolated platform verification tools use the environment entry point."""
    lease = _LEASE.get()
    if lease is not None:
        return lease
    return os.environ.get(MANAGED), os.environ.get(MANAGED_DIGEST)


@contextmanager
def lease_file(bundle):
    """Keep a read-only snapshot outside the checkout for trusted -IB subprocesses."""
    if bundle is None:
        token = _LEASE.set((None, None))
        try:
            yield
        finally:
            _LEASE.reset(token)
        return
    raw = json.dumps(bundle, allow_nan=False, separators=(",", ":")).encode("utf-8")
    if len(raw) > LIMIT:
        raise ValueError("Oversized verification parameters")
    with tempfile.TemporaryDirectory(prefix="sspks-accept-") as directory:
        path = Path(directory).resolve() / "parameters.json"
        path.write_bytes(raw)
        path.chmod(0o400)
        token = _LEASE.set((str(path), hashlib.sha256(raw).hexdigest()))
        try:
            yield
        finally:
            _LEASE.reset(token)


def load_config():
    """The operator can add bindings. The lease may only vary reviewed baseline parameters."""
    files = baseline_bytes(BUNDLED)
    contracts, extensions = _baseline(files)
    packages = set(contracts) | set(extensions["bindings"])
    configured = os.environ.get("SPK_ACCEPTANCE_CONFIG")
    if configured:
        directory = Path(configured)
        if not directory.is_absolute() or directory.resolve() != directory or not directory.is_dir():
            raise ValueError("Invalid trusted verification directory")
        _add(contracts, _read(directory, CONTRACTS))
        additions = _read(directory, EXTENSIONS)
        if additions.keys() - extensions.keys():
            raise ValueError("Unknown verification group")
        for section, extra in additions.items():
            _add(extensions[section], extra)
    try:
        source, expected_digest = managed_source()
        if source is not None:
            path = Path(source)
            if not path.is_absolute() or path.resolve() != path:
                raise ValueError("Invalid managed acceptance file")
            raw = content(path.parent, path.name)
            if expected_digest is not None and hashlib.sha256(raw).hexdigest() != expected_digest:
                raise ValueError("Managed acceptance parameters changed")
            managed.apply(_decode(raw), _hashes(files), packages, contracts, extensions)
        _validate(contracts, extensions)
    except (KeyError, TypeError, AttributeError, IndexError) as exc:
        raise ValueError("Incomplete verification declarations") from exc
    return contracts, extensions


def _path(value):
    if (not re.fullmatch(r"[A-Za-z0-9_-][A-Za-z0-9_./-]*", value)
            or any(part in ("", ".", "..") for part in value.split("/"))):
        raise ValueError("Invalid verification path")
    return value


def _migration(profile):
    major = profile["postgresMajor"]
    if type(major) is not int or not 0 < major < 2 ** 31:
        raise ValueError("Invalid database version")
    if profile["sourceChecks"]["platform"] not in ("linux/amd64", "linux/arm64"):
        raise ValueError("Invalid verification architecture")
    for key in ("sourceArchive", "sourceRecord", "sourceTools", "sourceHooks", "sourceMigrations",
                "program", "controller", "storage", "workingDirectory", "migration", "launch"):
        if key in profile:
            _path(profile[key])
    for key in ("tools", "requiredFiles"):
        if key in profile:
            if not isinstance(profile[key], list):
                raise ValueError("Invalid verification file list")
            for file in profile[key]:
                _path(file)
    journal = profile["journal"]
    columns = [journal[key] for key in ("name", "time", "index")]
    if (len(journal) != 6 or len(set(columns)) != len(columns)
            or not all(re.fullmatch(r"[A-Za-z_]\w*", value, re.ASCII) for value in columns + [journal["entries"]])
            or not re.fullmatch(r"\.[a-zA-Z0-9]+", journal["suffix"])
            or _path(journal["path"]).endswith(journal["suffix"])):
        raise ValueError("Invalid migration journal layout")


def _validate(contracts, extensions):
    if set(extensions) != {"bindings", "profiles", "migrations"}:
        raise ValueError("Unknown verification group")
    for name, profile in extensions["profiles"].items():
        if not name.strip() or not isinstance(profile, dict) or not profile:
            raise ValueError("Invalid exercise profile")
    for package, name in extensions["bindings"].items():
        if (not re.fullmatch(r"[A-Za-z0-9_][A-Za-z0-9_.-]{0,127}", package)
                or package in contracts or name not in extensions["profiles"]):
            raise ValueError("Ambiguous or missing verification binding")
    for name, profile in extensions["migrations"].items():
        if not re.fullmatch(r"[a-z0-9_-]{1,80}", name):
            raise ValueError("Invalid migration profile")
        _migration(profile)
    file_fields = ("migrations", "metadata", "policy", "receipt", "inventory")
    for package, contract in contracts.items():
        if (not re.fullmatch(r"[A-Za-z0-9_.-]{1,128}", package)
                or set(contract) != {*file_fields, "verifier", "requirements", "checks", "kind", "dependency"}):
            raise ValueError("Invalid migration contract")
        profile = extensions["migrations"][contract["verifier"]]
        requirements = contract["requirements"]
        if ("postgresMajor" not in requirements
                or requirements.keys() - {"postgresMajor", "runnerImage", "databaseImage", "sourceChecks"}
                or any(
                value is None or type(profile[key]) is not type(value) or profile[key] != value
                for key, value in requirements.items())):
            raise ValueError("Inconsistent verification profile")
        paths = [Path(_path(contract[key])) for key in file_fields]
        if len(set(paths)) != len(paths) or any(parent in paths for path in paths for parent in path.parents):
            raise ValueError("Overlapping verification paths")
        checks = contract["checks"]
        if (not isinstance(checks, list) or not checks or len(set(checks)) != len(checks)
                or not all(isinstance(item, str) and item.strip()
                           for item in (*checks, contract["kind"], contract["dependency"]))):
            raise ValueError("Invalid verification requirements")
