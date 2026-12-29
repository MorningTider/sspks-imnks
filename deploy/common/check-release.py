"""Validate the same inputs for both native distributions before copying files."""
import argparse
import json
from pathlib import Path
import re
import zipfile

ROOT = Path(__file__).resolve().parents[2]


def require(valid, message):
    if not valid:
        raise SystemExit(message)


def artifacts():
    jars = list((ROOT / "server/target").glob("spk-platform-*.jar"))
    require(len(jars) == 1 and jars[0].is_file() and not jars[0].is_symlink(), "请先构建唯一的工作台 JAR")
    with zipfile.ZipFile(jars[0]) as jar:
        resources = {"device/sspks_agent.py": ROOT / "deploy/tools/sspks_agent.py"}
        for name in ("acceptance-extensions.json", "upgrade-contracts.json", "architectures.json", "baseline.json"):
            resources[name] = ROOT / "worker/sspks/config" / name
        for name, source in resources.items():
            key = "BOOT-INF/classes/" + name
            require(key in jar.namelist() and jar.read(key) == source.read_bytes(),
                    f"JAR 与发行文件 {name} 不一致，请重新构建")
    web = ROOT / "web/dist"
    require((web / "index.html").is_file() and not web.is_symlink(), "请先构建前端")
    for item in web.rglob("*"):
        require(not item.is_symlink() and not item.name.startswith(".")
                and not re.search(r"[\r\n\\]", item.name)
                and (item.is_dir() or (item.is_file() and item.suffix.lower() in {
                    ".html", ".js", ".css", ".svg", ".png", ".jpg", ".jpeg", ".webp",
                    ".ico", ".woff", ".woff2", ".ttf", ".avif", ".gif", ".wasm", ".webmanifest",
                })), f"前端目录包含非发布文件，请清理后重新构建 · {item.relative_to(web)}")


def monitors(path):
    error = "检测清单只允许最多 50 项公开仓库配置，总计不超过 64 KiB"
    require(path.is_file() and not path.is_symlink() and path.stat().st_size <= 65536, error)
    items = json.loads(path.read_bytes())
    require(isinstance(items, list) and len(items) <= 50, error)
    limits = {"name": 120, "repository": 255, "prefix": 80, "assetPattern": 128}
    for item in items:
        require(isinstance(item, dict) and item.keys() <= limits.keys() | {"minute", "source"}, error)
        for key, limit in limits.items():
            value = item.get(key)
            if value is None and key in ("prefix", "assetPattern"):
                continue
            require(isinstance(value, str) and len(value) <= limit, error)
        require(item["name"].strip() and re.fullmatch(r"https://github\.com/[\w.-]+/[\w.-]+/?", item["repository"])
                and item.get("source") in ("RELEASE", "LATEST_TAG")
                and type(item.get("minute")) is int and 0 <= item["minute"] < 60, error)


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--artifacts", action="store_true")
    parser.add_argument("--monitors", type=Path)
    args = parser.parse_args()
    if args.artifacts:
        artifacts()
    if args.monitors:
        monitors(args.monitors)
