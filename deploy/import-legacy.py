#!/usr/bin/env python3
"""将旧 SQLite 套件索引引用的 SPK 导入平台草稿。"""

import argparse
import getpass
import hashlib
import http.cookiejar
import json
import os
from pathlib import Path
import re
import sqlite3
import sys
import tarfile
import urllib.error
import urllib.parse
import urllib.request
import uuid


class DirectRequests(urllib.request.HTTPRedirectHandler):
    """管理接口仅访问本机，遇到重定向则交由调用方报告。"""

    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None


def inspect_legacy_file(root, row):
    """验证文件仍在套件目录内，内容和旧索引一致。"""
    package_id, version, arch, relative, size, md5 = row
    path = (root / relative).resolve(strict=True)
    packages = (root / "packages").resolve(strict=True)
    if not path.is_relative_to(packages) or not path.is_file():
        raise ValueError("索引路径不在旧站套件目录内")
    if path.stat().st_size != size or not re.fullmatch(r"[0-9a-fA-F]{32}", md5):
        raise ValueError("索引大小或 MD5 无效")
    with path.open("rb") as stream:
        digest = hashlib.md5()
        while chunk := stream.read(256 * 1024):
            digest.update(chunk)
    if digest.hexdigest() != md5.lower():
        raise ValueError("文件 MD5 与索引不符")
    with tarfile.open(path, "r:") as archive:
        info = archive.getmember("INFO")
        if not info.isfile() or info.size > 65536:
            raise ValueError("SPK INFO 无效")
        with archive.extractfile(info) as stream:
            content = stream.read().decode("utf-8")
    values = {
        key: value
        for key, _, value in re.findall(
            r"""^([a-z_]+)\s*=\s*(["'])(.*?)\2\s*$""", content, re.MULTILINE
        )
    }
    if (values.get("package"), values.get("version"), values.get("arch")) != (
        package_id, version, arch
    ):
        raise ValueError("SPK 元数据与旧索引不符")
    return path


def request_json(opener, base, endpoint):
    with opener.open(base + endpoint, timeout=30) as response:
        body = json.load(response)
    if body.get("code") != "0":
        raise ValueError("平台接口返回失败")
    return body["data"]


def login(base, username):
    opener = urllib.request.build_opener(
        urllib.request.ProxyHandler({}),
        urllib.request.HTTPCookieProcessor(http.cookiejar.CookieJar()),
        DirectRequests(),
    )
    csrf = request_json(opener, base, "/api/public/csrf")
    password = os.environ.get("SPK_MIGRATION_ADMIN_PASSWORD") or getpass.getpass("平台管理员密码：")
    form = urllib.parse.urlencode({"username": username, "password": password}).encode()
    request = urllib.request.Request(
        base + "/api/login", data=form, headers={csrf["headerName"]: csrf["token"]}
    )
    with opener.open(request, timeout=30) as response:
        if response.status != 200 or json.load(response).get("code") != "0":
            raise ValueError("管理员登录失败")
    return opener


def upload(opener, base, path):
    """流式提交 SPK，沿用平台的校验、去重和草稿流程。"""
    csrf = request_json(opener, base, "/api/public/csrf")
    boundary = uuid.uuid4().hex
    opening = (
        f"--{boundary}\r\n"
        'Content-Disposition: form-data; name="file"; filename="legacy.spk"\r\n'
        "Content-Type: application/octet-stream\r\n\r\n"
    ).encode()
    closing = f"\r\n--{boundary}--\r\n".encode()

    def chunks():
        yield opening
        with path.open("rb") as stream:
            while chunk := stream.read(256 * 1024):
                yield chunk
        yield closing

    request = urllib.request.Request(
        base + "/api/admin/packages",
        data=chunks(),
        headers={
            csrf["headerName"]: csrf["token"],
            "Content-Type": f"multipart/form-data; boundary={boundary}",
            "Content-Length": str(len(opening) + path.stat().st_size + len(closing)),
        },
    )
    with opener.open(request, timeout=300) as response:
        body = json.load(response)
    if body.get("code") != "0":
        raise ValueError("平台拒绝导入")
    return body["data"]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("legacy_root", type=Path)
    parser.add_argument("--port", type=int, default=8090)
    parser.add_argument("--username", default="admin")
    parser.add_argument("--apply", action="store_true", help="通过本机平台 API 实际导入")
    args = parser.parse_args()
    root = args.legacy_root.resolve(strict=True)
    base = f"http://127.0.0.1:{args.port}"
    with sqlite3.connect((root / "runtime/sspks.sqlite3").as_uri() + "?mode=ro", uri=True) as db:
        rows = db.execute(
            "SELECT package, version, arch, spk, filesize, md5 FROM wd_spk ORDER BY id"
        ).fetchall()

    validated = []
    for row in rows:
        try:
            validated.append((row, inspect_legacy_file(root, row)))
            if not args.apply:
                print(row[0], row[1], "校验通过")
        except (OSError, ValueError, tarfile.TarError, KeyError) as error:
            print(row[0], row[1], str(error), file=sys.stderr)
    failed = len(rows) - len(validated)
    if failed or not args.apply or not validated:
        print(f"预检总计 {len(rows)}，通过 {len(validated)}，失败 {failed}")
        if failed and args.apply:
            print("预检失败，本次导入未提交任何安装包", file=sys.stderr)
        return 1 if failed else 0

    opener = login(base, args.username)
    for row, path in validated:
        try:
            result = upload(opener, base, path)
            print(row[0], row[1], result["id"], result["state"])
        except urllib.error.HTTPError as error:
            failed += 1
            print(row[0], row[1], f"平台 HTTP {error.code}", file=sys.stderr)
        except (OSError, ValueError, KeyError) as error:
            failed += 1
            print(row[0], row[1], str(error), file=sys.stderr)
    print(f"导入总计 {len(validated)}，成功 {len(validated) - failed}，失败 {failed}")
    return 1 if failed else 0


if __name__ == "__main__":
    raise SystemExit(main())
