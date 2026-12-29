"""Carry the verified legacy declarations across Compose image replacement."""
from pathlib import Path
import os
import shutil
import sys
import tempfile
import zipfile

sys.path.insert(0, str(Path(__file__).resolve().parent / "tools"))
from sspks.config import migrate, registry


def prepare(volume, previous=None):
    target = volume / "acceptance"
    if target.is_symlink():
        raise ValueError("验收目录不能使用符号链接")
    if target.exists():
        current = registry.baseline(target)
        if previous:
            raw = migrate.previous(previous, target)
            if any(registry.content(target, key) != data for key, data in raw.items()):
                raise ValueError("持久化验收配置与上一版本不一致")
        return current
    if previous is None and (volume / "platform.db").exists():
        raise ValueError("已有平台数据库，需通过升级入口迁移原有验收规则")
    with tempfile.TemporaryDirectory(dir=volume) as scratch:
        staging = Path(scratch) / "acceptance"
        if previous is None:
            staging.mkdir()
            for name in (*migrate.FILES, registry.BASELINE):
                shutil.copyfile(registry.BUNDLED / name, staging / name)
        else:
            migrate.migrate(previous, None, staging)
        result = registry.baseline(staging)
        staging.rename(target)
        return result


if __name__ == "__main__":
    volume = Path("/app/data")
    if sys.argv[1:] == ["--previous"]:
        with tempfile.NamedTemporaryFile() as jar:
            shutil.copyfileobj(sys.stdin.buffer, jar)
            jar.flush()
            prepare(volume, Path(jar.name))
    else:
        prepare(volume)
        os.environ["SPK_ACCEPTANCE_BASELINE"] = str(volume / "acceptance")
        os.execvp("java", ["java", "-jar", "/app/platform.jar", *sys.argv[1:]])
