#!/usr/bin/env python3
"""SSPKS SQLite 在线备份、只读预览和离线恢复演练。"""
import argparse
import base64
import contextlib
import datetime as dt
import fcntl
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import sqlite3
import stat
import subprocess
import sys
import tempfile
import time
import uuid
import zipfile

FORMAT = 1
NAME = re.compile(r"sspks-[0-9]{8}T[0-9]{12}Z-[0-9a-f]{12}")
SHA = re.compile(r"[0-9a-f]{64}")
ARTIFACT = re.compile(r"[A-Za-z0-9_][A-Za-z0-9_-]{0,127}")
MVC_RUNNER = "com/morningtider/spk/backup/OfflineMvcDrill"
SAFE_CONFIG = {
    "SPK_PUBLIC_BASE_URL", "SPK_PUBLISHER_NAME", "SPK_UPSTREAM_CHECK_CRON", "SPK_DEFAULT_WORKFLOW_ONLY",
    "SPK_UPSTREAM_CHECK_ZONE", "SPK_ARCHIVE_RECOVERY_DAYS", "SPK_PRIVATE_PACKAGE_IDS",
    "SPK_BUILD_TIMEOUT_SECONDS", "SPK_BUILD_LOG_RETENTION_DAYS", "SPK_DB_POOL_SIZE",
    "SPK_EXTERNAL_SOURCE_SYNC_CRON", "SPK_MAX_UPLOAD_FILE_SIZE", "SPK_MAX_UPLOAD_REQUEST_SIZE",
}
# 表、密文字段、绑定到加密域的上下文列。只传给受信的平台离线校验器。
SECRETS = {
    "AI": ("spk_ai_providers", "encrypted_key", "NULL"),
    "MCP": ("spk_ai_mcp_servers", "encrypted_token", "NULL"),
    "GIT": ("upstream_git_credentials", "encrypted_secret", "NULL"),
    "SOURCE": ("spk_external_source_tokens", "ciphertext", "NULL"),
    "WEBHOOK": ("spk_webhook_channels", "encrypted_token", "NULL"),
    "NOTIFICATION": ("upstream_workflow_notification_connections", "encrypted_secret", "NULL"),
    "MIRROR": ("platform_dependency_mirrors", "ciphertext", "origin"),
    "DEVICE": ("spk_devices", "ciphertext", "id"),
}


class InvalidBackup(Exception):
    """可以写入运维日志的固定错误。"""


def require(condition, message):
    if not condition:
        raise InvalidBackup(message)


def normal_file(path):
    require(stat.S_ISREG(path.lstat().st_mode), "文件缺失、类型异常或含符号链接")
    return path


def directory(path):
    require(not path.is_symlink() and path.is_dir(), "目录缺失或为符号链接")
    return path.resolve(strict=True)


def separate(first, second):
    first, second = first.resolve(), second.resolve()
    require(not first.is_relative_to(second) and not second.is_relative_to(first),
            "源目录、备份目录和演练目录必须相互隔离")


def sha(path):
    digest = hashlib.sha256()
    with normal_file(path).open("rb") as stream:
        for block in iter(lambda: stream.read(1024 * 1024), b""):
            digest.update(block)
    return digest.hexdigest()


def write_json(path, value):
    with path.open("x", encoding="utf-8") as stream:
        json.dump(value, stream, ensure_ascii=False, sort_keys=True, indent=2)
        stream.write("\n")
        stream.flush()
        os.fsync(stream.fileno())


def read_json(path):
    require(normal_file(path).stat().st_size <= 32 * 1024 * 1024, "清单过大")
    return json.loads(path.read_text(encoding="utf-8"))


def database(path, live=False):
    uri = normal_file(path).resolve().as_uri() + "?mode=ro"
    # 在线源要读取 WAL。已经完成的副本禁止查找或创建旁路日志。
    return contextlib.closing(sqlite3.connect(uri if live else uri + "&immutable=1",
                                             uri=True, timeout=15))


def db_snapshot(source, output):
    deadline = time.monotonic() + 600

    def track_progress(_status, _remaining, _total):
        require(time.monotonic() < deadline, "SQLite 副本超时，请稍后重试")

    with database(source, live=True) as db, contextlib.closing(sqlite3.connect(output)) as copy:
        db.backup(copy, pages=512, sleep=0.2, progress=track_progress)
        require(copy.execute("PRAGMA journal_mode=DELETE").fetchone() == ("delete",), "SQLite 副本仍依赖 WAL")
    # macOS SQLite 在关闭独立副本后可能保留共享内存索引。只清除新建临时目录中的索引。
    output.with_name(output.name + "-shm").unlink(missing_ok=True)


def expected(db):
    require(db.execute("PRAGMA integrity_check").fetchall() == [("ok",)], "SQLite 完整性检查失败")
    require(db.execute("PRAGMA foreign_key_check").fetchone() is None, "存在断开的数据引用")
    tables = {row[0] for row in db.execute("SELECT name FROM sqlite_master WHERE type='table'")}
    required = {"spk_artifacts", "upstream_projects", "upstream_workflows",
                "spk_build_pipeline_revisions", "platform_policy_revisions",
                "spk_admin_accounts", "spk_account_roles", "spk_build_stage_dependencies"}
    require(required.issubset(tables), "数据库不属于受支持的 SSPKS 版本")
    for revision, steps in db.execute("SELECT revision,steps_json FROM upstream_workflows"):
        require(revision and isinstance(json.loads(steps), list), "流水线修订数据损坏")
    for revision, schema in db.execute("SELECT id,schema_version FROM spk_build_pipeline_revisions"):
        require(revision and schema > 0, "组包修订数据损坏")
    for settings, in db.execute("SELECT settings FROM platform_policy_revisions"):
        json.loads(settings)
    entries = {}
    for key, size, digest, state in db.execute("SELECT id,size_bytes,sha256,state FROM spk_artifacts"):
        if state == "PURGED":
            continue
        require(state != "DELETING", "有制品正在删除，请稍后备份")
        require(ARTIFACT.fullmatch(key) and SHA.fullmatch(digest) and size > 0, "制品目录数据异常")
        entries[f"artifacts/{key}.spk"] = {"bytes": size, "sha256": digest}
    for digest, in db.execute("SELECT DISTINCT sha256 FROM spk_build_stage_dependencies"):
        require(SHA.fullmatch(digest), "依赖归档摘要异常")
        entries[f"dependencies/{digest}.tar.gz"] = {"sha256": digest}
    counts = {table: db.execute(f"SELECT COUNT(*) FROM {table}").fetchone()[0]
              for table in ("upstream_projects", "upstream_workflows", "spk_build_pipeline_revisions",
                            "platform_policy_revisions")}
    counts["artifacts"] = sum(name.endswith(".spk") for name in entries)
    counts["published"] = db.execute("SELECT COUNT(*) FROM spk_artifacts WHERE state='PUBLISHED'").fetchone()[0]
    counts["dependencies"] = len(entries) - counts["artifacts"]
    if "spk_signing_policy" in tables and db.execute("SELECT 1 FROM spk_signing_policy").fetchone():
        counts["signingCertificates"] = db.execute("SELECT count(*) FROM spk_signing_certificates").fetchone()[0]
        counts["artifactSignatures"] = db.execute("SELECT count(*) FROM spk_artifact_signatures").fetchone()[0]
    return entries, counts, tables


def signing_snapshot(db, tables):
    """提取平台签名记录，私钥仅以密文通过匿名管道交给原版校验器。"""
    names = {"spk_signing_policy", "spk_signing_certificates", "spk_artifact_signatures"}
    if not (tables & names):
        return None
    require(names.issubset(tables), "签名数据表不完整")
    if not db.execute("SELECT 1 FROM spk_signing_policy").fetchone():
        require(not db.execute("SELECT 1 FROM spk_signing_certificates").fetchone()
                and not db.execute("SELECT 1 FROM spk_artifact_signatures").fetchone(), "缺少套件签名策略")
        return None
    certificates = []
    rows = db.execute("""SELECT id, fingerprint, der, subject, status, creator, created_at AS createdAt,
                         expires_at AS expiresAt, retired_at AS retiredAt, revoked_at AS revokedAt,
                         revoked_by AS revokedBy, reason, ciphertext FROM spk_signing_certificates""")
    for row in rows:
        entry = dict(zip((field[0] for field in rows.description), row))
        sealed = entry.pop("ciphertext")
        entry["der"] = base64.b64encode(entry["der"]).decode("ascii")
        certificates.append({"certificate": entry,
                             "sealed": None if sealed is None else base64.b64encode(sealed).decode("ascii")})
    require(sum(c["certificate"]["status"] == "ACTIVE" for c in certificates) == 1, "缺少当前签发证书")
    rows = db.execute("""SELECT s.artifact_id AS artifactId, a.package_id AS packageId, a.version, a.arch,
                         a.size_bytes AS sizeBytes, a.sha256, s.certificate_id AS certificateId, s.fingerprint,
                         s.signed_at AS signedAt, s.signer, s.signature
                         FROM spk_artifact_signatures s JOIN spk_artifacts a ON s.artifact_id=a.id ORDER BY s.seq""")
    columns = [field[0] for field in rows.description]
    return {"certificates": certificates, "history": [dict(zip(columns, row)) for row in rows]}


def validate_secrets(db, tables, jar, user, storage, live_database):
    secrets = []
    for group, (table, column, context) in SECRETS.items():
        if table in tables:
            for cipher, binding in db.execute(f"SELECT {column},{context} FROM {table} WHERE {column} IS NOT NULL"):
                secrets.append({"group": group, "ciphertext": cipher, "context": binding})
    admin = None
    if user:
        row = db.execute("""SELECT a.password_hash FROM spk_admin_accounts a
                            LEFT JOIN spk_account_roles r ON a.username=r.username
                            WHERE a.username=? AND COALESCE(r.account_role,'ADMIN')='ADMIN'""", (user,)).fetchone()
        require(row and row[0] and os.environ.get("SSPKS_DRILL_PASSWORD"), "缺少演练管理员账号或密码")
        admin = row[0]
    signing = signing_snapshot(db, tables)
    if secrets or admin or signing or storage:
        env = {key: value for key, value in os.environ.items()
               if (key.startswith("SPK_") and key.endswith("_MASTER_KEY"))
               or key in {"PATH", "JAVA_HOME"}}
        if admin:
            env["SSPKS_DRILL_PASSWORD"] = os.environ["SSPKS_DRILL_PASSWORD"]
        if signing and not env.get("SPK_SIGNING_MASTER_KEY"):
            # 只允许 create 从受信的实时数据库定位密钥。隔离恢复须由运维环境单独提供，禁止信任备份目录。
            key_file = os.environ.get("SPK_SIGNING_MASTER_KEY_FILE")
            if not key_file and live_database:
                key_file = str(live_database.absolute().parent / ".sspks-signing/master.key")
            if key_file:
                env["SPK_SIGNING_MASTER_KEY_FILE"] = key_file
        # 仅执行操作者提供的已安装服务端 JAR，绝不执行备份目录中的程序。
        command = ["java", "-Dloader.main=com.morningtider.spk.backup.OfflineCredentialVerifier",
                   "-cp", str(jar.resolve()), "org.springframework.boot.loader.launch.PropertiesLauncher"]
        downloads = None
        if storage:
            downloads = [{"id": key, "sha256": digest, "size": size} for key, digest, size in
                         db.execute("SELECT id,sha256,size_bytes FROM spk_artifacts WHERE state='PUBLISHED'")]
        payload = {"admin": user, "adminHash": admin, "secrets": secrets,
                   "storage": str(storage) if storage else None, "downloads": downloads}
        if signing:
            payload["signing"] = signing
        body = json.dumps(payload).encode()
        with tempfile.TemporaryDirectory() as empty:
            result = subprocess.run(command, input=body, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL,
                                    env=env, cwd=empty, timeout=21600 if storage else 180, check=False)
        require(result.returncode == 0 and result.stdout.strip() == b"SSPKS_OK",
                "离线校验失败，请检查 Java、平台版本、管理员凭证和各模块主密钥")
    return len(secrets) + int(signing is not None)


def entries_on_disk(root):
    files = set()
    for item in root.iterdir():
        if item.name in {"artifacts", "dependencies"}:
            for child in directory(item).iterdir():
                normal_file(child)
                files.add(item.name + "/" + child.name)
        else:
            normal_file(item)
            files.add(item.name)
    return files


def metadata(path):
    return {"bytes": normal_file(path).stat().st_size, "sha256": sha(path)}


def inspect(root, jar, digest=None, user=None, full=True, check_downloads=False, live_database=None):
    manifest = read_json(root / "manifest.json")
    require(isinstance(manifest, dict) and isinstance(manifest.get("files"), dict), "备份清单格式错误")
    actual = sha(root / "manifest.json")
    require(manifest.get("format") == FORMAT and NAME.fullmatch(manifest.get("name", "")),
            "不支持的备份格式")
    require(normal_file(root / "manifest.sha256").stat().st_size == 65
            and actual == (root / "manifest.sha256").read_text().strip()
            and (not digest or actual == digest), "备份清单摘要不匹配")
    if jar:
        separate(root, jar)
        require(manifest["platformSha256"] == sha(jar), "平台 JAR 版本不匹配，请使用原发行包演练")
    files = manifest["files"]
    fixed = {"platform.db", "settings.json"}
    require(entries_on_disk(root) == set(files) | {"manifest.json", "manifest.sha256"},
            "备份文件不完整或有额外文件")
    for name in fixed:
        require(metadata(root / name) == files[name], "数据库或配置摘要错误")
    config = read_json(root / "settings.json")
    require(isinstance(config, dict) and set(config).issubset(SAFE_CONFIG), "配置不在允许范围内")
    with database(root / "platform.db") as db:
        data, counts, tables = expected(db)
        require(set(files) == fixed | set(data) and counts == manifest["counts"], "目录与清单不一致")
        for name, info in data.items():
            path = root / name
            require(files[name]["sha256"] == info["sha256"]
                    and files[name]["bytes"] == info.get("bytes", path.stat().st_size)
                    and files[name]["bytes"] == path.stat().st_size, "制品摘要或大小与数据库不符")
            if full:
                require(sha(path) == info["sha256"], "制品文件校验失败")
        if jar:
            counts["credentials"] = validate_secrets(db, tables, jar, user, root / "artifacts" if check_downloads else None, live_database)
    return {"name": manifest["name"], "manifestSha256": actual,
            "bytes": sum(info["bytes"] for info in files.values()), "counts": counts}


def remove_expired(root, current, keep):
    # 只处理本工具生成且能核对目录的历史副本。清理前先提交经过完整验证的新副本。
    older = sorted((entry for entry in root.iterdir() if NAME.fullmatch(entry.name) and entry != current),
                   reverse=True)
    for item in older[keep - 1:]:
        try:
            report = inspect(directory(item), None, full=False)
            require(report["name"] == item.name, "备份目录名不匹配")
        except (InvalidBackup, OSError, TypeError, ValueError, KeyError, sqlite3.Error):
            print("发现无法核实的历史目录，保留并跳过", file=sys.stderr)
            continue
        shutil.rmtree(item)


def copy_file(source, target):
    with normal_file(source).open("rb") as src, target.open("xb") as dst:
        shutil.copyfileobj(src, dst, length=1024 * 1024)
        dst.flush()
        os.fsync(dst.fileno())


def create(args):
    require(not args.notify_program or args.notify_program.is_absolute(), "失败通知程序必须使用绝对路径")
    require(1 <= args.keep <= 10000, "保留份数须为 1 至 10000")
    data = normal_file(args.database)
    stores = {"artifacts": directory(args.artifacts)}
    if args.dependencies:
        stores["dependencies"] = directory(args.dependencies)
    for source in [data, normal_file(args.jar), *stores.values()]:
        separate(source, args.root)
    args.root.mkdir(mode=0o700, parents=True, exist_ok=True)
    root = directory(args.root)
    require(root.stat().st_mode & 0o077 == 0, "备份目录权限应设为 0700")
    with contextlib.ExitStack() as stack:
        lock = os.open(root / ".sspks-backup.lock", os.O_CREAT | os.O_RDWR | os.O_NOFOLLOW, 0o600)
        stack.callback(os.close, lock)
        fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        name = dt.datetime.now(dt.timezone.utc).strftime("sspks-%Y%m%dT%H%M%S%fZ-") + uuid.uuid4().hex[:12]
        work = Path(stack.enter_context(tempfile.TemporaryDirectory(prefix=".partial-", dir=root)))
        db_snapshot(data, work / "platform.db")
        with database(work / "platform.db") as db:
            expected_files, counts, _ = expected(db)
        if counts["dependencies"] and not args.dependencies and os.environ.get("SPK_BUILD_DEPENDENCY_ARCHIVES"):
            dependencies = directory(Path(os.environ["SPK_BUILD_DEPENDENCY_ARCHIVES"]))
            separate(dependencies, root)
            stores["dependencies"] = dependencies
        settings = {k: os.environ[k] for k in SAFE_CONFIG if k in os.environ}
        require(not re.search(r"[@?#]", settings.get("SPK_PUBLIC_BASE_URL", "")), "公开地址包含凭证或参数")
        write_json(work / "settings.json", settings)
        files = {filename: metadata(work / filename) for filename in ("platform.db", "settings.json")}
        for filename, record in expected_files.items():
            kind, key = filename.split("/")
            require(kind in stores, "组包修订引用依赖归档，请指定 --dependencies")
            (work / kind).mkdir(exist_ok=True)
            copy_file(stores[kind] / key, work / filename)
            files[filename] = {"bytes": (work / filename).stat().st_size, **record}
        write_json(work / "manifest.json", {"format": FORMAT, "name": name, "platformSha256": sha(args.jar),
                                             "files": files, "counts": counts})
        with (work / "manifest.sha256").open("x", encoding="ascii") as check:
            check.write(sha(work / "manifest.json") + "\n")
            check.flush()
            os.fsync(check.fileno())
        report = inspect(work, args.jar, live_database=data)
        final = root / name
        work.rename(final)
        remove_expired(root, final, args.keep)
        return report


def pack_mvc(args):
    """由构建机组装独立演练工具，生产 JAR 无需附带 Spring Test。"""
    jar, spring = normal_file(args.jar), normal_file(args.spring_test)
    with zipfile.ZipFile(jar) as platform, zipfile.ZipFile(spring) as dependency:
        version = re.search(rb"(?m)^Implementation-Version: ([\w.-]+)\r?$",
                            dependency.read("META-INF/MANIFEST.MF"))
        require(version and f"BOOT-INF/lib/spring-core-{version[1].decode()}.jar" in platform.namelist()
                and "org/springframework/test/web/servlet/MockMvc.class" in dependency.namelist(),
                "请使用与平台 Spring Core 版本相同的 Spring Test")
    runner = directory(args.classes) / MVC_RUNNER
    classes = [normal_file(runner.with_suffix(".class")), *sorted(runner.parent.glob(runner.name + "$*.class"))]
    require(len(classes) > 1, "演练入口未编译完整")
    with zipfile.ZipFile(args.output, "x") as bundle:
        bundle.writestr("platform.sha256", sha(jar))
        bundle.write(spring, "spring-test.jar")
        for entry in classes:
            bundle.write(normal_file(entry), entry.relative_to(args.classes.resolve()))
    return {"mvcSha256": sha(args.output)}


def verify_mvc(args, work, report):
    """仅运行管理者另行保管、摘要已固定且与原 JAR 匹配的演练工具。"""
    with tempfile.TemporaryDirectory(prefix=".mvc-", dir=work) as tmp:
        scratch = Path(tmp)
        bundle = scratch / "drill.jar"
        copy_file(args.mvc, bundle)
        require(sha(bundle) == args.mvc_digest, "演练工具摘要不匹配")
        with zipfile.ZipFile(bundle) as runner:
            require(runner.read("platform.sha256") == sha(args.jar).encode(), "演练工具与平台 JAR 不匹配")
            with runner.open("spring-test.jar") as src, (scratch / "spring-test.jar").open("xb") as dst:
                shutil.copyfileobj(src, dst)
        # 让登录审计和 DSM 索引仅在临时目录写入。SPK 链接指向已完整复制的演练文件。
        copy_file(work / "platform.db", scratch / "platform.db")
        (scratch / "artifacts").mkdir()
        with database(work / "platform.db") as db:
            for key, in db.execute("SELECT id FROM spk_artifacts WHERE state='PUBLISHED'"):
                name = key + ".spk"
                os.link(normal_file(work / "artifacts" / name), scratch / "artifacts" / name)
        settings = read_json(work / "settings.json")
        payload = {"admin": args.admin, "password": os.environ["SSPKS_DRILL_PASSWORD"],
                   "unique": args.device, "firmware": args.firmware,
                   "recoveryDays": int(settings.get("SPK_ARCHIVE_RECOVERY_DAYS", 30)),
                   "privateIds": settings.get("SPK_PRIVATE_PACKAGE_IDS", "")}
        command = ["java", "-Djava.io.tmpdir=" + str(scratch), "-Dloader.path=./drill.jar,./spring-test.jar",
                   "-Dloader.main=" + MVC_RUNNER.replace("/", "."),
                   "-cp", str(args.jar.resolve()), "org.springframework.boot.loader.launch.PropertiesLauncher"]
        env = {key: os.environ[key] for key in ("PATH", "JAVA_HOME") if key in os.environ}
        result = subprocess.run(command, input=json.dumps(payload).encode(), cwd=scratch, env=env,
                                stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, timeout=21600, check=False)
        # 禁止将 Spring 日志、异常内容或请求值转发给操作终端。
        phases = {b"SSPKS_MVC_STAGE LOGIN": "管理员登录与会话",
                  b"SSPKS_MVC_STAGE PUBLIC": "网页公开目录与 SPK 元数据",
                  b"SSPKS_MVC_STAGE DSM": "DSM 兼容目录（要求该机型和固件至少匹配一个本地包）",
                  b"SSPKS_MVC_STAGE DOWNLOAD": "DSM 链接与分段下载"}
        messages = result.stdout.splitlines()
        phase = next((phases[line] for line in reversed(messages) if line in phases), "演练工具和参数初始化")
        lines = [line for line in messages if line.startswith(b"SSPKS_MVC_OK ")]
        require(result.returncode == 0 and len(lines) == 1, "接口演练失败，请检查" + phase)
        evidence = json.loads(lines[0].split(b" ", 1)[1])
        require(evidence["adminSessionVerified"] is True
                and 0 < evidence["dsmDownloads"] <= evidence["publicVersions"] <= report["counts"]["published"]
                and 0 < evidence["dsmBytes"] < report["bytes"], "接口演练结果无效")
        return dict(evidence, device=args.device, firmware=args.firmware, mvcSha256=args.mvc_digest)


def restore(args):
    source = directory(args.backup)
    if args.action in ("verify", "rehearse"):
        require(SHA.fullmatch(args.digest), "须提供独立保管的清单 SHA-256")
    if args.action == "verify":
        return inspect(source, args.jar, args.digest)
    separate(source.parent, args.output)
    require(not args.output.exists() and not args.output.is_symlink(), "演练目标须为尚不存在的新目录")
    parent = directory(args.output.parent)
    user = args.admin if args.action == "drill" else None
    if args.action == "drill":
        require(user.strip() and user == user.strip(), "请提供非空管理员账号")
        options = (args.mvc, args.mvc_digest, args.device, args.firmware)
        if any(value is not None for value in options):
            require(all(options) and args.digest and SHA.fullmatch(args.mvc_digest),
                    "接口演练须同时指定 --digest、--mvc、--mvc-digest、--device 和 --firmware")
            separate(source.parent, args.mvc)
            require(sha(normal_file(args.mvc)) == args.mvc_digest, "演练工具摘要不匹配")
    report = inspect(source, args.jar, args.digest, user)
    extra = 0
    if args.action == "drill" and args.mvc:
        extra = (source / "platform.db").stat().st_size + 2 * args.mvc.stat().st_size
    require(shutil.disk_usage(parent).free > report["bytes"] + extra, "演练磁盘空间不足")
    if args.action == "preview":
        return report
    with tempfile.TemporaryDirectory(prefix=".drill-", dir=parent) as tmp:
        work = Path(tmp)
        for name in entries_on_disk(source):
            (work / name).parent.mkdir(exist_ok=True)
            copy_file(source / name, work / name)
        check = inspect(work, args.jar, report["manifestSha256"], user, check_downloads=True)
        require(check == report, "恢复副本与源不匹配")
        if args.action == "drill" and args.mvc:
            report["mvc"] = verify_mvc(args, work, report)
        report.update(offlineAdminVerified=bool(user), downloadsVerified=report["counts"]["published"],
                      completedAt=dt.datetime.now(dt.timezone.utc).isoformat())
        # 无口令复核不能作为已通过管理员登录和 MVC 演练的切换凭证。
        write_json(work / ("drill-result.json" if user else "rehearsal-result.json"), report)
        require(not args.output.exists() and not args.output.is_symlink(), "演练目标已被占用")
        work.rename(args.output)
    return report


def rollback_release(jar, revision):
    """只读识别发行版本。带本地修改的同修订和同内容均保留。"""
    require(0 < normal_file(revision).stat().st_size <= 65 and normal_file(jar).stat().st_size > 0,
            "发行文件不完整")
    value = revision.read_text(encoding="ascii").strip()
    require(re.fullmatch(r"[0-9a-f]{40}(?:[0-9a-f]{24})?", value), "发行修订无效")
    return value, sha(jar)


def rollback_tree(path):
    """只统计本层安装产生的普通文件。遇到不确定的边界则整份保留。"""
    root = directory(path)
    info = root.stat()
    latest, size = info.st_mtime, 0
    pending = [root]
    while pending:
        for child in pending.pop().iterdir():
            entry = child.lstat()
            latest = max(latest, entry.st_mtime)
            require(entry.st_dev == info.st_dev, "跨文件系统")
            if stat.S_ISDIR(entry.st_mode):
                pending.append(child)
            else:
                require(stat.S_ISREG(entry.st_mode) and entry.st_nlink == 1, "非常规文件或共享链接")
                size += entry.st_size
    require(not any(item.name.startswith(("failed-", "next-")) or item.name == "next.jar"
                    for item in root.iterdir()), "未完成的升级")
    if path.name.startswith("rollback."):
        web = root / "web/index.html"
        releases = [rollback_release(root / "runtime/platform.jar", root / "runtime/revision")]
    else:
        # systemd 留有新发行包的 incoming 目录，可能仍有备份依赖其中的 JAR。
        web = root / "previous-web/index.html"
        releases = [rollback_release(root / "previous.jar", root / "previous-revision"),
                    rollback_release(root / "incoming/platform.jar", root / "incoming/revision")]
    require(normal_file(web).stat().st_size > 0, "前端文件缺失")
    return latest, size, releases


def rollback_preview(args):
    """列出保护原因和可进一步复核的目录，不提供删除操作。"""
    install = directory(args.install)
    require(1 <= args.keep <= 10000 and 1 <= args.protect_days <= 36500, "保护天数或保留份数不在范围内")
    runtime = directory(install / "runtime") if (install / "runtime").exists() else install
    current, active_digest = rollback_release(runtime / "platform.jar", runtime / "revision")
    references = [directory_or_file.resolve(strict=True) for directory_or_file in args.reference]
    references.extend(entry.resolve(strict=True) for entry in install.iterdir() if entry.is_symlink())
    digests = set()
    uncertain = False
    for location in args.backup_root:
        root = directory(location)
        references.append(root)
        for item in root.iterdir():
            if item.name == ".sspks-backup.lock":
                continue
            try:
                require(NAME.fullmatch(item.name), "未知备份目录")
                report = inspect(directory(item), None, full=False)
                manifest = read_json(item / "manifest.json")
                require(report["name"] == item.name and SHA.fullmatch(manifest["platformSha256"])
                        and sha(item / "manifest.json") == report["manifestSha256"], "无法确定备份引用")
                digests.add(manifest["platformSha256"])
            except (InvalidBackup, OSError, ValueError, KeyError, TypeError, sqlite3.Error):
                uncertain = True
    now = time.time()
    rows = []
    for item in sorted(install.iterdir()):
        if not re.fullmatch(r"(rollback|release)\.[A-Za-z0-9]{6}", item.name):
            continue
        reasons = []
        row = {"directory": item.name, "protectedBy": reasons, "ageDays": None, "bytes": None}
        rows.append(row)
        if uncertain:
            reasons.append("UNVERIFIED_BACKUPS")
        if any(item.is_relative_to(ref) or ref.is_relative_to(item) for ref in references):
            reasons.append("REFERENCE")
        try:
            latest, size, releases = rollback_tree(item)
        except (InvalidBackup, OSError, ValueError):
            reasons.append("UNVERIFIED_RELEASE")
            continue
        row.update(latest=latest, ageDays=int((now - latest) // 86400), bytes=size,
                   revision=releases[0][0])
        if row["ageDays"] < args.protect_days:
            reasons.append("PROTECTION_PERIOD")
        if any(rev == current or digest == active_digest for rev, digest in releases):
            reasons.append("CURRENT_RELEASE")
        if any(digest in digests for _, digest in releases):
            reasons.append("BACKUP")
    complete = sorted((row for row in rows if "latest" in row), key=lambda row: row["latest"], reverse=True)
    if complete:
        cutoff = complete[min(args.keep, len(complete)) - 1]["latest"]
        for row in complete:
            if row.pop("latest") >= cutoff:
                row["protectedBy"].append("RECENT")
    for row in rows:
        row["decision"] = "KEEP" if row["protectedBy"] else "REVIEW"
    return {"previewOnly": True, "protectDays": args.protect_days, "keep": args.keep,
            "unverifiedBackups": uncertain, "directories": rows,
            "reviewBytes": sum(row["bytes"] for row in rows if row["decision"] == "REVIEW")}


def main():
    os.umask(0o077)
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="action", required=True)
    preview = commands.add_parser("rollback-preview", help="只读盘点 macOS 或 systemd 回滚目录及保护原因")
    preview.add_argument("--install", type=Path, required=True)
    preview.add_argument("--backup-root", type=Path, action="append", required=True)
    preview.add_argument("--reference", type=Path, action="append", default=[])
    preview.add_argument("--protect-days", type=int, default=30)
    preview.add_argument("--keep", type=int, default=2)
    backup = commands.add_parser("create")
    backup.add_argument("--database", type=Path, required=True)
    backup.add_argument("--artifacts", type=Path, required=True)
    backup.add_argument("--dependencies", type=Path)
    backup.add_argument("--root", type=Path, required=True)
    backup.add_argument("--keep", type=int, default=7)
    backup.add_argument("--notify-program", type=Path)
    backup.add_argument("--jar", type=Path, required=True)
    runner = commands.add_parser("pack-mvc", help="在构建机生成与平台 JAR 配对的离线接口演练工具")
    runner.add_argument("--jar", type=Path, required=True)
    runner.add_argument("--classes", type=Path, required=True)
    runner.add_argument("--spring-test", type=Path, required=True)
    runner.add_argument("--output", type=Path, required=True)
    for action, summary in (("verify", "按独立摘要校验备份，不写入文件"),
                            ("preview", "同时检查演练目录和空间"),
                            ("rehearse", "无管理员口令的隔离恢复与下载复核，不授权切换"),
                            ("drill", "含管理员认证的离线演练")):
        command = commands.add_parser(action, help=summary)
        command.add_argument("--backup", type=Path, required=True)
        command.add_argument("--jar", type=Path, required=True)
        if action != "verify":
            command.add_argument("--output", type=Path, required=True)
        command.add_argument("--digest", required=action in ("verify", "rehearse"))
        if action == "drill":
            command.add_argument("--admin", required=True)
            command.add_argument("--mvc", type=Path, help="独立保管的接口演练工具")
            command.add_argument("--mvc-digest", help="构建时记录的演练工具 SHA-256")
            command.add_argument("--device", help="DSM 完整机型标识 unique")
            command.add_argument("--firmware", help="DSM 版本，格式为主版本.次版本-构建号")
    args = parser.parse_args()
    try:
        action = {"create": create, "pack-mvc": pack_mvc, "rollback-preview": rollback_preview}.get(args.action, restore)
        print(json.dumps(action(args), sort_keys=True))
        return 0
    except (InvalidBackup, OSError, KeyError, ValueError, TypeError, sqlite3.Error,
            zipfile.BadZipFile, subprocess.SubprocessError) as exc:
        print(str(exc) if isinstance(exc, InvalidBackup) else "操作失败，请检查输入、权限及存储空间", file=sys.stderr)
        if getattr(args, "notify_program", None) and args.notify_program.is_absolute():
            with contextlib.suppress(OSError, subprocess.SubprocessError):
                subprocess.run([args.notify_program, "SSPKS_BACKUP_FAILED"], timeout=30,
                               env={"PATH": os.defpath}, check=True)
        return 1


if __name__ == "__main__":
    sys.exit(main())
