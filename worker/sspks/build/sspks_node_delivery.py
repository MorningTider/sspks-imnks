"""Build and exercise isolated Node artifacts using the declared runtime entry."""
from __future__ import annotations

import json
from pathlib import Path
import re
import shlex
import shutil

from sspks.build.sspks_auto_dependencies import Blob, MAX_LOCK, NPM, Stage, check, integrity
from sspks.build.sspks_dependencies import dependency_log
from sspks.build.sspks_npm import STABLE, release_data
from sspks.build.sspks_versions import satisfies


def _location(src):
    if (src / "package.json").is_symlink() or (src / "package.json").is_file():
        return src
    # Do not interpret an example client's package.json as the whole backend.
    if any((src / name).exists() for name in ("pom.xml", "go.mod", "Cargo.toml", "CMakeLists.txt",
                                             "composer.json", "pyproject.toml", "setup.py")):
        return None
    found = []
    level = [src]
    for _ in range(2):
        level = [d for parent in level for d in parent.iterdir()
                 if not d.name.startswith(".") and d.name != "node_modules"
                 and not d.is_symlink() and d.is_dir()]
        found.extend(d for d in level if (d / "package.json").is_file())
    check(len(found) <= 1, "Multiple Node workspaces need an explicit build directory.")
    return found[0] if found else None


def _path(value):
    check(isinstance(value, str) and len(value) <= 220 and re.fullmatch(
        r"(?:\./)?(?:[\w-][\w.-]*/)*[\w-][\w.-]*", value, flags=re.ASCII),
        "Node entry must be a relative path.")
    name = value.removeprefix("./")
    check(not name.startswith("-") and "node_modules" not in name.split("/"), "Invalid Node entry.")
    return name


def _start(scripts):
    start = scripts["start"]
    check(isinstance(start, str), "Expected a static Node start script.")
    nested = re.fullmatch(r"node --run ([\w:.-]+)", start)
    if nested:
        start = scripts.get(nested[1])
    launch = isinstance(start, str) and re.fullmatch(r"node (?:--import=([\w@/-]+) )?(\S+)", start)
    check(launch, "Only a single static Node launch command can be verified automatically.")
    preload = launch[1] or ""
    check(not preload or re.fullmatch(r"(?:@[\w-]+/)?[\w-]+", preload), "Unsupported Node preload.")
    return _path(launch[2]), preload


def plan(src: Path):
    directory = _location(src)
    if directory is None:
        return None
    manifest = directory / "package.json"
    check(not manifest.is_symlink() and manifest.stat().st_size <= MAX_LOCK, "Invalid Node manifest.")
    package = json.loads(manifest.read_text("utf-8"))
    check(isinstance(package, dict) and not package.get("workspaces"), "Use a standalone Node project.")
    scripts = package.get("scripts", {})
    check(isinstance(scripts, dict) and not ({"sspks:app", "sspks:package"} & scripts.keys()),
          "Reserved Node project scripts cannot be selected automatically.")
    locks = [name for name in ("package-lock.json", "npm-shrinkwrap.json", "pnpm-lock.yaml",
                               "yarn.lock", "bun.lock", "bun.lockb") if (directory / name).exists()]
    check(len(locks) <= 1 and (not locks or locks[0] in ("package-lock.json", "npm-shrinkwrap.json", "pnpm-lock.yaml")),
          "Choose one supported Node lock before automatic delivery.")
    tool = "pnpm" if "pnpm-lock.yaml" in locks else "npm"
    declared = package.get("packageManager")
    manager = None
    if declared is not None:
        manager = isinstance(declared, str) and re.fullmatch(
            tool + r"@([0-9]+\.[0-9]+\.[0-9]+)(?:\+sha512\.([a-f0-9]{128}))?", declared)
        check(manager and STABLE.fullmatch(manager[1]), "Pin a package manager matching the selected lock.")
    check(tool != "pnpm" or manager, "pnpm requires a pinned packageManager in package.json.")
    builders = [key for key in ("build", "compile") if key in scripts]
    check(len(builders) <= 1, "Ambiguous Node build scripts.")
    engine = package.get("engines", {})
    check(isinstance(engine, dict), "Expected an engines declaration.")
    result = {"tool":tool, "dir":directory.relative_to(src).as_posix(), "image":"node",
              "artifact":"app", "preload":"", "engine":engine.get("node", "*")}
    if manager:
        result.update(manager=manager[1], checksum=manager[2])
    if builders:
        check(locks and isinstance(scripts[builders[0]], str) and scripts[builders[0]].strip(),
              "Compiled Node projects require a build script and lock.")
        result["command"] = "sspks:app" if "start" in scripts else builders[0]
    else:
        check(tool == "npm" and isinstance(package.get("files"), list) and package["files"],
              "Uncompiled packages must declare npm runtime files.")
        result["command"] = "sspks:package"
    if "start" in scripts:
        entry, preload = _start(scripts)
        bins = package.get("bin", {})
        check(isinstance(bins, (str, dict)), "Invalid Node bin declaration.")
        targets = {bins} if isinstance(bins, str) else bins.values()
        result.update(entry=entry, preload=preload,
                      mode="bin" if entry in {_path(target) for target in targets} else "service")
    else:
        entry = _path(package.get("main", "index.js"))
        result.update(mode="module", entry=entry)
        if builders:
            check("/" in entry and not package.get("dependencies"),
                  "A compiled module requires a standalone output directory.")
            result["artifact"] = entry.split("/")[0]
    return result


def prepare(ctx):
    p = ctx.plan
    check(satisfies(ctx.versions.get("node"), p["engine"]), "The image does not satisfy engines.node.")
    manager = p.get("manager")
    if manager:
        stage = Stage(ctx.deps, ctx.root / "manager-cache", ctx.deadline, ctx.commit + ":manager",
                      log=lambda message: dependency_log(ctx.log, message))
        tool = p["tool"]
        resource = f"/{tool}/-/{tool}-{manager}.tgz"
        digest = p["checksum"]
        if not digest:
            meta = stage.metadata(NPM, f"/{tool}/{manager}")
            algorithm, digest = integrity(release_data(meta, tool, manager)["integrity"])
            check(algorithm == "sha512", "Node package manager needs a SHA-512 digest.")
        stage.materialize(Blob("manager.tgz", NPM, resource, digest, "sha512"))
        dependency_log(ctx.log, f"Verified {tool} {manager} SHA-512 {digest}.")
    directory = ctx.stage()
    if directory is None:
        # The lock parser reports no materialized files for dependency-free builds.
        # Still use the offline installer so that it verifies the manifest vs. its lock.
        check(p["command"] != "sspks:package", "Missing production dependency projection.")
        (ctx.deps / ".sspks-auto-v1").write_text(p["tool"] + "\n")
        if p["tool"] == "pnpm":
            (ctx.deps / "registry.json").write_text("{}")
        return
    for path in directory.iterdir():
        check(not (ctx.deps / path.name).exists(), "Dependency file name conflict.")
        shutil.move(str(path), ctx.deps / path.name)


def select_payload(payload, platform):
    """Select one validated Linux addon per platform-suffixed family, before SPK validation."""
    targets = {'linux/amd64': ('linux-x64', 62), 'linux/arm64': ('linux-arm64', 183)}
    target, machine = targets[platform]
    variants = {}
    for path in payload.rglob('*.node'):
        match = re.fullmatch(r'(.*?)(?:(linux|darwin|win32)-(x64|arm64))\.node', path.name)
        if match and (not match[1] or match[1][-1] in '-_.'):
            variants.setdefault((path.parent, match[1]), {})[match[2] + '-' + match[3]] = path
    excluded = []
    for group in variants.values():
        if target not in group:
            raise ValueError('Missing Node native variant for ' + platform)
        with group[target].open('rb') as binary:
            header = binary.read(20)
        if (len(header) != 20 or not header.startswith(b'\x7fELF\x02\x01\x01')
                or int.from_bytes(header[18:20], 'little') != machine):
            raise ValueError('Invalid Node native variant for ' + platform)
        excluded.extend(path for label, path in group.items() if label != target)
    for path in excluded:
        path.unlink()
    return len(excluded)


def build(ctx):
    p = ctx.plan
    tool = p["tool"]
    platform = ctx.env.get("SPK_WORKER_TARGET_PLATFORM", "linux/amd64")
    lock = f"{platform};node={ctx.versions['node']}"
    if p.get("manager"):
        lock += f";{tool}={p['manager']}"
    elif ctx.versions.get("npm"):
        lock += f";npm={ctx.versions['npm']}"
    script = shlex.join(["/bin/bash", "/sspks-tools.sh", tool, p["artifact"], "/output/verified"])
    return (f"export SPK_TOOLCHAIN_LOCK={shlex.quote(lock)} SPK_STAGE_NODE_SCRIPT={shlex.quote(p['command'])}\n"
            f"{script}\n")


# An isolated child executes the packaged module. The parent verifies a fresh challenge,
# so a zero exit without a successful application call or response does not pass.
_MODULE_CALL = r"""
import {pathToFileURL} from 'node:url';
const [entry, token] = process.argv.slice(1);
const library = await import(pathToFileURL(entry));
if (typeof library.parse === 'function') {
    const result = await library.parse('**' + token + '**');
    process.send({result});
} else if (typeof library.default === 'function' && library.default.length === 0) {
    const handler = library.default();
    if (typeof handler?.listen !== 'function' || typeof handler.get !== 'function')
        throw Error('Unsupported module factory. Supply an approved runtime assertion.');
    handler.get('/', (_req, res) => res.end(token));
    handler.listen(Number(process.env.PORT), process.env.HOST);
    process.send({listening:true});
} else {
    throw Error('No supported module API. Supply an approved runtime assertion.');
}
"""

_LOOPBACK = r"""
async function homepage() {
    const origin = 'http://' + env.HOST + ':' + env.PORT;
    let url = new URL('/', origin);
    const signal = AbortSignal.timeout(2500);
    for (let redirects=0; redirects<=4; redirects++) {
        const response = await fetch(url, {redirect:'manual', signal});
        if (![301,302,303,307,308].includes(response.status)) return response;
        await response.body?.cancel();
        const location = response.headers.get('location');
        if (!location) throw Error('Missing HTTP redirect target.');
        url = new URL(location, url);
        if (url.origin !== origin || url.username || url.password)
            throw Error('Redirect left the isolated application listener.');
    }
    throw Error('Too many local redirects.');
}
"""

_RUNTIME = _LOOPBACK + r"""
import fs from 'node:fs';
import path from 'node:path';
import {spawn} from 'node:child_process';
import {randomUUID} from 'node:crypto';
import {once} from 'node:events';
import {setTimeout as sleep} from 'node:timers/promises';

const [mode, file, preload, moduleCall] = process.argv.slice(2);
const root = process.cwd();
const entry = path.resolve(file);
if (!entry.startsWith(root + '/') || fs.realpathSync(entry) !== entry || !fs.statSync(entry).isFile())
    throw Error('Expected a regular packaged Node entry.');
const env = {...process.env, NODE_ENV:'production', HOST:'127.0.0.1', PORT:'18080', NO_UPDATE_NOTIFIER:'1'};
const cwd = mode === 'bin' ? fs.mkdtempSync('/tmp/node-test-') : root;

// Configure an isolated SQLite database only when a declared driver and an explicit
// environment selector coexist. Do not introduce deployment credentials into a test.
function databaseSelector() {
    const pkg = JSON.parse(fs.readFileSync('package.json', 'utf8'));
    if (!Object.keys(pkg.dependencies || {}).some(name => /^(?:better-)?sqlite3$/.test(name))) return;
    const keys = new Set();
    const parent = path.dirname(entry);
    for (const item of fs.readdirSync(parent, {withFileTypes:true, recursive:true})) {
        if (!item.isFile() || !/\.[cm]?[jt]s$/.test(item.name)) continue;
        const name = path.join(item.parentPath, item.name);
        if (name.split('/').includes('node_modules') || fs.statSync(name).size > 2*1024*1024) continue;
        const text = fs.readFileSync(name, 'utf8');
        if (!/['"]sqlite['"]/.test(text)) continue;
        for (const [, key] of text.matchAll(/\bprocess\.env\.((?:[A-Z]\w{0,60}_)?DB_TYPE)\b/g))
            keys.add(key);
    }
    if (keys.size > 1) throw Error('Ambiguous database selectors.');
    return [...keys][0];
}
function databases() {
    return fs.readdirSync('.', {withFileTypes:true, recursive:true})
        .filter(item => item.isFile() && /\.(?:db|sqlite|sqlite3)$/.test(item.name))
        .map(item => path.join(item.parentPath, item.name))
        .filter(name => !name.split('/').includes('node_modules') && fs.statSync(name).size > 0);
}
const dbKey = mode === 'service' && databaseSelector();
const initial = dbKey ? new Set(databases()) : null;
if (dbKey) env[dbKey] = 'sqlite';
let previous;
let api;
const title = html => /<title\b[^>]*>([^<]+)<\/title>/i.exec(html)?.[1]?.trim();
const index = mode === 'service' && ['dist/index.html', 'build/index.html'].find(name => fs.existsSync(name));
const heading = index && title(fs.readFileSync(index, 'utf8'));
for (let run=1; run<=2; run++) {
    const token = randomUUID();
    if (mode === 'bin') fs.writeFileSync(path.join(cwd, 'index.html'), token);
    const args = mode === 'module' ? ['--input-type=module', '-e', moduleCall, entry, token]
        : [...(preload ? ['--import=' + preload] : []), entry];
    const child = spawn(process.execPath, args, {cwd, env, stdio:['ignore','inherit','inherit',
        mode === 'module' ? 'ipc' : 'ignore']});
    const stopped = once(child, 'exit');
    let result;
    child.once('message', message => { result = message; });
    let proof;
    try {
        const limit = Date.now() + 60000;
        while (Date.now() < limit) {
            if (mode === 'module' && result !== undefined && child.exitCode !== null) {
                if (typeof result?.result !== 'string' || !result.result.includes(token)
                    || result.result === '**' + token + '**') throw Error('Invalid parser result.');
                if (child.exitCode !== 0) throw Error('Module child exited unsuccessfully.');
                proof = 'text parser';
                break;
            }
            if (child.exitCode !== null || child.signalCode) throw Error('Entry exited without a runtime assertion.');
            if (mode === 'module' && !result?.listening) {
                await sleep(100);
                continue;
            }
            try {
                const response = await homepage();
                const text = await response.text();
                const matches = mode === 'service' ? text.trim() && (!heading || title(text) === heading)
                                                   : text.trim() === token;
                if (response.status === 200 && matches) {
                    proof = mode === 'module' ? 'framework route' : 'HTTP service';
                    break;
                }
            } catch (error) {
                if (!['ECONNREFUSED','ECONNRESET','UND_ERR_SOCKET'].includes(error.cause?.code)
                    && error.name !== 'TimeoutError') throw error;
            }
            await sleep(200);
        }
        if (!proof || (api && api !== proof)) throw Error('No consistent Node runtime response.');
        api = proof;
    } finally {
        if (child.exitCode === null && !child.signalCode) {
            child.kill('SIGTERM');
            const timeout = setTimeout(() => child.kill('SIGKILL'), 10000);
            const [code, signal] = await stopped;
            clearTimeout(timeout);
            if (signal !== 'SIGTERM' && code !== 0 && code !== 143) throw Error('Node shutdown failed.');
        }
    }
    if (dbKey) {
        const created = databases().filter(name => !initial.has(name));
        if (created.length !== 1 || (previous && previous !== created[0])) throw Error('Expected one persistent SQLite database.');
        previous = created[0];
        const {DatabaseSync} = await import('node:sqlite');
        const db = new DatabaseSync(previous, {readOnly:true});
        try {
            if (db.prepare('PRAGMA quick_check').get().quick_check !== 'ok'
                || !db.prepare("SELECT 1 FROM sqlite_schema WHERE type='table' LIMIT 1").get())
                throw Error('SQLite validation failed.');
        } finally { db.close(); }
    }
    console.log('Node verified', proof, run, dbKey ? 'SQLite schema and integrity OK' : '');
}
console.log('\n' + process.env.SPK_TRIAL_PROOF);
"""


def smoke(ctx):
    p = ctx.plan
    invocation = shlex.join(["node", "--input-type=module", "-", p["mode"], p["entry"], p["preload"], _MODULE_CALL])
    subdir = "cd app\n" if p["command"] in ("sspks:package", "sspks:app") else ""
    return subdir + invocation + " <<'NODE'\n" + _RUNTIME + "\nNODE\n"
