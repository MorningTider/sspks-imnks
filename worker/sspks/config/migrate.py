"""Preserve the previous installation's trusted policies during an offline platform upgrade."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import sys
import tempfile
import zipfile

if not __package__:
    sys.path.insert(0, str(Path(__file__).resolve().parents[2]))

from sspks.config import registry
from sspks.acceptance.sspks_app_probe import extensions

FILES = (registry.CONTRACTS, registry.EXTENSIONS)
PREFIX = "BOOT-INF/classes/"


def previous(jar, installed):
    """Old releases carry the policy in the JAR. New releases keep a separate installed baseline."""
    with zipfile.ZipFile(jar) as archive:
        if PREFIX + registry.BASELINE in archive.namelist():
            if installed is None:
                raise ValueError("缺少旧版本的验收基线目录")
            return registry.baseline_bytes(installed)
        data = {}
        for name in FILES:
            key = PREFIX + name
            if archive.namelist().count(key) != 1 or archive.getinfo(key).file_size > registry.LIMIT:
                raise ValueError("无法核实上一版本的验收配置")
            data[name] = archive.read(key)
            if installed is not None and installed.exists() and registry.content(installed, name) != data[name]:
                raise ValueError("上一版本平台与 Worker 验收规则不一致")
        return data


def migrate(jar, installed, destination, *, check=False):
    """Validate all inputs first. The caller swaps the staged directory and retains the old one."""
    if installed is not None:
        if installed.is_symlink() or installed.resolve() != installed.absolute():
            raise ValueError("验收基线目录不能使用符号链接")
    data = previous(jar, installed)
    checksums = {name: hashlib.sha256(content).hexdigest() for name, content in data.items()}
    data[registry.BASELINE] = (json.dumps(checksums, indent=2) + "\n").encode()
    if destination and destination.exists():
        if destination.is_symlink() or destination.resolve() != destination.absolute():
            raise ValueError("请使用新的可信暂存目录")
        if registry.baseline(destination) != ({}, {"bindings": {}, "profiles": {}, "migrations": {}}):
            raise ValueError("目标目录已存在其他验收规则")
    with tempfile.TemporaryDirectory() as folder:
        staging = Path(folder)
        for name, raw in data.items():
            (staging / name).write_bytes(raw)
        contracts, groups = registry.baseline(staging)
        extensions(groups)
    if not check:
        if not destination or (installed is not None and installed == destination):
            raise ValueError("不能写入现有运行目录")
        destination.mkdir(parents=True, exist_ok=True)
        for name, raw in data.items():
            with tempfile.NamedTemporaryFile(dir=destination, delete=False) as temporary:
                temporary.write(raw)
                os.fchmod(temporary.fileno(), 0o644)
            os.replace(temporary.name, destination / name)
        registry.baseline(destination)
    print(f"验收基线核对完成，业务绑定 {len(groups['bindings'])} 项，升级契约 {len(contracts)} 项")


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("jar", type=Path)
    parser.add_argument("--installed", type=Path)
    parser.add_argument("--stage", type=Path)
    parser.add_argument("--check", action="store_true")
    args = parser.parse_args()
    try:
        migrate(args.jar, args.installed, args.stage, check=args.check)
    except (KeyError, OSError, TypeError, ValueError, zipfile.BadZipFile) as error:
        raise SystemExit("不能安全保留原有验收规则，请核对旧平台、Worker 与升级备份。") from error
