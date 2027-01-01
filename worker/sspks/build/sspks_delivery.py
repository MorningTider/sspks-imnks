"""Isolated Worker verification: fetch, infer, stage, build offline, package, re-open and run.

This entry point neither grants approval nor publishes an artifact. The caller
provides only public source identities and a trusted catalog of execution images.
"""
from __future__ import annotations

import concurrent.futures
from contextvars import copy_context
import hashlib
import importlib
import json
import os
from pathlib import Path, PurePosixPath
import re
import shlex
import shutil
import subprocess
import sys
import tarfile
import tempfile
import threading
import time
import uuid
import zipfile

from sspks.runtime.sspks_core import (
    CONTAINER_SCOPE_LABEL, require_active_attempt, stop_build_process, wait_for_build_process,
)
from sspks.build.sspks_auto_dependencies import stage_auto_dependencies
from sspks.sources.sspks_resources import approved_proxy
from sspks.build.sspks_versions import matches
from sspks.sources.sspks_images import prepare_image
from sspks.sources.sspks_sources import GIT_UNKNOWN, git_diagnostic

WORKER = Path(__file__).resolve().parents[2]
PLATFORM = 'linux/amd64'
# Bound Git transfer bursts independently of package registry parallelism.
_fetch_slots = threading.BoundedSemaphore(1)
GITHUB = r'[A-Za-z0-9][A-Za-z0-9-]{0,38}/[A-Za-z0-9_][A-Za-z0-9_.-]{0,99}'


class DeliveryFailure(RuntimeError):
    """Public Git or runtime verification did not complete."""


def validate_source(repo, ref):
    if (not isinstance(repo, str) or not isinstance(ref, str) or not re.fullmatch(GITHUB, repo)
            or not re.fullmatch(r'HEAD|[a-f0-9]{40}', ref)):
        raise ValueError("Expected public GitHub owner/repository and HEAD or a full Git commit")


def git(src, *args):
    require_active_attempt()
    env = dict(PATH=os.environ['PATH'], HOME=str(src.parent), LC_ALL='C', GIT_CONFIG_GLOBAL=os.devnull,
               GIT_ALLOW_PROTOCOL='https', GIT_CONFIG_NOSYSTEM='1', GIT_TERMINAL_PROMPT='0',
               GIT_LFS_SKIP_SMUDGE='1', GIT_NO_REPLACE_OBJECTS='1')
    proxy = approved_proxy('git', 'SPK_GIT_HTTPS_PROXY')
    if proxy:
        env['https_proxy'] = proxy
    cmd = ['git', '-c', 'core.hooksPath=/dev/null', '-c', 'http.version=HTTP/1.1',
           '-c', 'http.followRedirects=false', '-c', 'fetch.fsckObjects=true',
           '-c', 'http.lowSpeedLimit=512', '-c', 'http.lowSpeedTime=35', *args]
    output = subprocess.run(cmd, cwd=src, env=env, timeout=240, capture_output=True, check=True).stdout.decode()
    return output if '-z' in args else output.rstrip('\n')


def reconfirm_public_ref(src, url, ref):
    """Resolve an opaque anonymous fetch failure on the exact original transport."""
    try:
        reply = git(src, 'ls-remote', '--exit-code', url, 'HEAD')
    except (subprocess.TimeoutExpired, subprocess.CalledProcessError) as error:
        raise DeliveryFailure('Git origin recheck failed: ' + git_diagnostic(error.stderr or b'')[1]) from error
    match = re.fullmatch(r'([0-9a-f]{40})\tHEAD', reply)
    if not match:
        raise ValueError('Cannot confirm a unique remote HEAD')
    # A dependency or submodule is always pinned by the parent, never by upstream HEAD.
    return match[1] if ref == 'HEAD' else ref


def fetch_revision(src, repo, ref, *, tree_only=False, log=None):
    validate_source(repo, ref)
    src.mkdir(mode=0o700)
    git(src, 'init', '--quiet', '--template=')
    url = 'https://github.com/'+repo+'.git'
    log_path = log or (src.parent / 'fetch.log')
    rechecked = False
    with _fetch_slots:
        for attempt in range(3):
            try:
                filters = ['--filter=blob:none'] if tree_only else []
                git(src, 'fetch', '--quiet', '--no-tags', '--depth=1', *filters, url, ref)
                break
            except (subprocess.TimeoutExpired, subprocess.CalledProcessError) as exc:
                diagnostic = exc.stderr or b''
                category, reason = git_diagnostic(diagnostic)
                if isinstance(exc, subprocess.TimeoutExpired):
                    category, reason = b'source-transient', 'Git fetch timed out'
                elif (reason == GIT_UNKNOWN and exc.returncode == 128 and attempt < 2 and not rechecked
                      and not re.search(rb'certificate|denied|forbidden|unauthorized|authentication|'
                                        rb'checksum|corrupt|mismatch|fsck|bad object|invalid object|'
                                        rb'not found|redirect|(?:error:|HTTP(?:/\S+)?|response) 4[0-9]{2}\b',
                                        diagnostic, re.I)):
                    # Only this anonymous trial may recheck once. Do not change
                    # the origin, proxy, TLS policy or any pre-existing pin.
                    rechecked = True
                    ref = reconfirm_public_ref(src, url, ref)
                    category, reason = b'source-transient', 'Git origin rechecked; pinned ' + ref
                retry = attempt < 2 and category == b'source-transient'
                with log_path.open('a') as stream:
                    print('Fetch', attempt+1, getattr(exc, 'returncode', 'timeout'),
                          category.decode(), reason, 'retry' if retry else 'stop', file=stream)
                if not retry:
                    raise DeliveryFailure('Cannot fetch verified Git objects: ' + reason) from exc
                time.sleep(2 ** attempt)
    commit = git(src, 'rev-parse', 'FETCH_HEAD^{commit}')
    if ref != 'HEAD' and commit != ref:
        raise ValueError("Git commit mismatch")
    return commit


def dependency_tree(root, repo, commit):
    """Obtain a pinned tree with Git, without an API token or a working tree."""
    if not re.fullmatch(r'[0-9a-f]{40}', commit):
        raise ValueError("Dependency source must be pinned")
    with tempfile.TemporaryDirectory(dir=root) as tmp:
        src = Path(tmp) / 'objects'
        fetch_revision(src, repo, commit, tree_only=True, log=root/'fetch.log')
        entries = git(src, 'ls-tree', '-r', '-z', commit)
    files = {}
    for entry in entries.split('\0'):
        if not entry:
            continue
        info, sep, path = entry.partition('\t')
        if not sep or not path or path in files:
            raise ValueError('Invalid Git tree entry')
        blob = re.fullmatch(r'100(?:644|755) blob ([0-9a-f]{40})', info)
        if blob:
            files[path] = blob[1]
    if not files:
        raise ValueError("Empty dependency source tree")
    return files


def checkout(src, repo, ref):
    commit = fetch_revision(src, repo, ref)
    git(src, 'checkout', '--detach', '--quiet', commit)
    for directory, dirs, files in os.walk(src):
        if directory == str(src):
            dirs.remove('.git')
        for file in dirs + files:
            path = Path(directory) / file
            if path.is_symlink() and (os.path.isabs(os.readlink(path)) or not path.resolve().is_relative_to(src)
                                      or path.resolve().is_relative_to(src / '.git')):
                raise ValueError("Source symlink escapes checkout")
    if git(src, 'rev-parse', 'HEAD') != commit:
        raise ValueError('Source identity changed')
    return commit


def save(path, data):
    temp = path.with_suffix('.tmp')
    temp.write_text(json.dumps(data, ensure_ascii=False, indent=2) + '\n')
    temp.replace(path)


def discover(src):
    # A root distribution manifest takes priority over auxiliary frontend tools.
    primary = [file for file in ('pyproject.toml','composer.json','go.mod','Cargo.toml','pom.xml')
               if (src / file).is_file()]
    if len(primary) > 1:
        raise ValueError('Competing root manifests require an explicit target')
    if (src / 'pyproject.toml').is_file() or (src / 'composer.json').is_file():
        family = 'package'
    elif (src / 'pom.xml').is_file():
        family = 'jvm'
    elif any((src / name).is_file() for name in ('Cargo.toml', 'go.mod', 'CMakeLists.txt', 'configure.ac')):
        family = 'native'
    elif (src / 'package.json').is_file():
        family = 'node'
    else:
        family = 'native'
        for folder, dirs, files in os.walk(src):
            dirs[:] = [d for d in dirs if d not in ('.git', 'target', 'node_modules', 'vendor')]
            if 'pom.xml' in files:
                family = 'jvm'
                break
            if 'package.json' in files and not any(src.glob('*/go.mod')):
                family = 'node'
        if any((src / name).is_file() for name in ('Makefile', 'makefile')):
            family = 'native'
    driver = importlib.import_module('sspks.build.sspks_' + family + '_delivery')
    plan = driver.plan(src)
    if not plan:
        raise ValueError("No unambiguous supported build entry")
    safe_dir(src, plan["dir"])
    return driver, plan


def safe_dir(root, rel):
    path = root / rel
    if (not rel or PurePosixPath(rel).is_absolute() or '..' in path.relative_to(root).parts
            or '.git' in path.relative_to(root).parts or path.resolve() != path or not path.is_dir()):
        raise ValueError("Invalid source directory")
    return path


def container(image, budget=None):
    if not re.fullmatch('sha256:[a-f0-9]{64}', image):
        raise ValueError("A trusted local execution image ID is required")
    memory, cpus, pids = 3600, 3, 384
    if budget:
        memory = min(memory, budget['builderGiB'] * 1024)
        cpus = min(cpus, budget['builderCpus'])
        pids = min(pids, budget['containerPids'])
    return ['docker', 'run', '--pull=never', '--rm', '--platform='+PLATFORM, '--user=1000:1000',
            '--network=none', '--read-only', '--cap-drop=ALL', '--security-opt=no-new-privileges',
            f'--pids-limit={pids}', f'--cpus={cpus}', f'--memory={memory}m', f'--memory-swap={memory}m',
            '--tmpfs', '/tmp:rw,exec,nosuid,nodev,size=2900m,mode=1777',
            '--env', 'HOME=/tmp', '--workdir=/tmp', '--entrypoint=/bin/bash']


PROBES = {
    'native': {'gcc':'gcc --version', 'g++':'g++ --version', 'make':'make --version',
               'autoreconf':'autoreconf --version', 'python':'python3 --version'},
    'python': {'python': 'python3 --version'},
    'node': {'node': 'node -v', 'npm': 'npm -v'},
    'maven': {'maven': 'mvn -B -v', 'jdk': 'java -version'},
    'php': {'php': 'php -r "echo PHP_VERSION;"'},
    'golang': {'go': 'go version', 'python':'python3 --version'},
    'rust': {'rust': 'rustc --version', 'python':'python3 --version', 'cargo': 'cargo --version'},
}


class IncompatibleImage(ValueError):
    """An approved local candidate is absent or lacks a tool, not a trust failure."""


def select_image(plan, catalog, work, budget=None):
    name = plan['image']
    refs = catalog['images'][name]
    primary = {'golang':'go', 'maven':'jdk', 'native':'gcc'}.get(name, name)
    requirements = plan.get('requirements', [])
    if plan.get('engine'):
        requirements = [plan['engine']]
    for ref in refs if isinstance(refs, list) else [refs]:
        require_active_attempt()
        image = ref
        if '@sha256:' in ref:
            prepared = prepare_image(ref, work, timeout=600)
            if prepared.get('failure') in ('PULL_TIMEOUT', 'REGISTRY_UNAVAILABLE', 'WRONG_PLATFORM'):
                continue
            if 'actualImageId' not in prepared:
                raise ValueError('Image preparation failed: ' + prepared['failure'])
            image = prepared['actualImageId']
        try:
            versions = inspect_image(name, image, catalog, budget)
        except IncompatibleImage:
            continue
        if matches(versions[primary], requirements):
            return image, versions
    raise ValueError('No approved image meets ' + primary + ' constraints ' + repr(requirements))


def inspect_image(name, image, catalog, budget=None):
    cmd = container(image, budget)
    result = subprocess.run(['docker', 'image', 'inspect', '--format', '{{.Os}}/{{.Architecture}}', image],
                            capture_output=True, text=True, timeout=15)
    if result.returncode and 'no such image' in result.stderr.lower():
        raise IncompatibleImage('Missing local image')
    result.check_returncode()
    if result.stdout.strip() != PLATFORM:
        raise IncompatibleImage('Unexpected image platform')
    versions = {}
    for tool, probe in PROBES[name].items():
        result = subprocess.run(cmd + [image, '-ec', probe + ' 2>&1'], timeout=60, text=True, capture_output=True)
        if result.returncode == 127:
            raise IncompatibleImage('Missing tool: ' + tool)
        result.check_returncode()
        raw = result.stdout
        match = re.search(r'\d+(?:[.]\d+){1,3}', raw)
        if not match:
            raise ValueError('Unavailable compiler or interpreter: ' + tool)
        versions[tool] = match[0]
    if name == 'php':
        composer = catalog['composer']
        if not re.fullmatch(r'\d+\.\d+\.\d+', composer['version']) or not re.fullmatch('[a-f0-9]{64}', composer['sha256']):
            raise ValueError('Composer must be pinned by version and digest')
        versions.update(composer=composer['version'], sha256=composer['sha256'])
    return versions


class Trial:
    def __init__(self, root, record, catalog, *, budget=None, deadline=None, lock_fd=None, metadata=None):
        self.root = root
        self.src = root / 'source'
        self.commit = record['commit']
        self.log = root / 'dependencies.log'
        self.deps = root / 'dependencies'
        self.env = dict(PATH=os.environ['PATH'], HOME=str(root), SPK_WORKER_TARGET_PLATFORM=PLATFORM)
        self.deadline = deadline if deadline is not None else time.monotonic() + 3600
        self.budget = budget
        self.lock_fd = lock_fd
        self.metadata = metadata
        self.driver, self.plan = discover(self.src)
        self.image, self.versions = select_image(self.plan, catalog, root, budget)
        self.lock = PLATFORM + ''.join(';' + k + '=' + v for k, v in self.versions.items())
        self.submodules = {}
        self.trees = []
        save(root / 'plan.json', dict(entry=self.plan, image=self.image, versions=self.versions))

    def stage(self, tool=None):
        step = dict(autoToolchain=tool or self.plan['tool'], executor='shell',
                    workDirectory=self.plan['dir'], toolchainLock=self.lock,
                    command=self.plan.get('command', ''))
        return stage_auto_dependencies(self.src, 1, step, self.commit, self.env, self.deadline, self.log,
                                       composer_tree=self.composer_tree)

    def composer_tree(self, repo, commit):
        files = dependency_tree(self.root, repo, commit)
        self.trees.append(dict(repository=repo, commit=commit, files=len(files)))
        return files

    def submodule(self, rel):
        target = safe_dir(self.src, rel)
        entry = git(self.src, 'ls-tree', self.commit, '--', rel)
        link = re.fullmatch(r'160000 commit ([0-9a-f]{40})\t' + re.escape(rel), entry)
        if not link or any(target.iterdir()):
            raise ValueError('Expected an empty Git submodule pinned in the parent')
        key = git(self.src, 'config', '--blob', self.commit+':.gitmodules', '--get-regexp',
                  r'^submodule\..*\.path$', '^'+re.escape(rel)+'$')
        match = re.fullmatch(r'(submodule\.[a-zA-Z0-9_./-]+)\.path '+re.escape(rel), key)
        if not match:
            raise ValueError('Ambiguous submodule declaration')
        url = git(self.src, 'config', '--blob', self.commit+':.gitmodules', '--get-all', match[1]+'.url')
        if not re.fullmatch('https://github.com/'+GITHUB, url):
            raise ValueError('Unsupported submodule origin')
        repo = url.removeprefix('https://github.com/').removesuffix('.git')
        directory = self.root / ('module-' + str(len(self.submodules)))
        commit = checkout(directory, repo, link[1])
        shutil.copytree(directory, target, ignore=shutil.ignore_patterns('.git'), symlinks=True, dirs_exist_ok=True)
        self.submodules[rel] = dict(repository=repo, commit=commit)

    def prepare(self):
        self.deps.mkdir()
        self.driver.prepare(self)
        save(self.root / 'prepared.json', dict(modules=self.submodules, trees=self.trees, finished=time.time()))


def digest(path):
    with path.open('rb') as stream:
        return hashlib.file_digest(stream, 'sha256').hexdigest()


def source_bundle(ctx, path):
    """Archive only Git tracked inputs and verified gitlinks, never staging caches."""
    use_zip = getattr(ctx.driver, 'SOURCE_FORMAT', 'tar') == 'zip'
    with (zipfile.ZipFile(path, 'x') if use_zip else tarfile.open(path, 'x')) as archive:
        def add_tree(root, prefix, expected):
            if git(root, 'rev-parse', 'HEAD') != expected:
                raise ValueError("Checkout revision changed after fetch")
            if git(root, 'status', '--porcelain', '--untracked-files=no', '--ignore-submodules=all'):
                raise ValueError("Checkout changed after fetch")
            tracked = git(root, 'ls-files', '-z').split('\0')
            for name in tracked:
                if not name:
                    continue
                src = root / name
                if src.is_symlink() or src.is_file():
                    if use_zip:
                        if src.is_symlink():
                            raise ValueError("Cannot preserve source symlinks with this extractor")
                        archive.write(src, arcname=prefix + name)
                    else:
                        archive.add(src, arcname=prefix + name, recursive=False)
                elif not src.is_dir():
                    raise ValueError('Missing tracked source file')
        add_tree(ctx.src, '', ctx.commit)
        for index, rel in enumerate(ctx.submodules):
            add_tree(ctx.root / ('module-' + str(index)), rel + '/', ctx.submodules[rel]['commit'])


def regular_files(archive, directory):
    """Only normal, uniquely named payload files may leave the isolated builder."""
    total = 0
    seen = set()
    for member in archive:
        name = PurePosixPath(member.name)
        if name.is_absolute() or '..' in name.parts or '\\' in member.name:
            raise ValueError('Unsafe output name')
        if member.isdir():
            continue
        total += member.size
        if (not member.isfile() or member.issparse() or not name.parts or member.size < 0
                or total > 512*1024**2 or name in seen or len(seen) >= 100000):
            raise ValueError('Invalid delivery output: '+str(name)[:128])
        seen.add(name)
        out = directory / name
        out.parent.mkdir(parents=True, exist_ok=True)
        with out.open('xb') as dest, archive.extractfile(member) as data:
            shutil.copyfileobj(data, dest)
        out.chmod(0o755 if member.mode & 0o111 else 0o644)
    if not total:
        raise ValueError('Empty build output')
    return len(seen)


def mount(cmd, src, dst):
    if ',' in str(src):
        raise ValueError('Unsupported mount path')
    cmd.extend(['--mount', f'type=bind,src={src},dst={dst},readonly'])


def isolated(ctx, script, output, *, bundle=None, package=None):
    """Run project scripts and verification in separate disposable, offline containers."""
    build = bundle is not None
    name = 'sspks-trial-' + uuid.uuid4().hex
    cmd = container(ctx.image, ctx.budget) + ['--name', name]
    if ctx.budget:
        scope = ctx.root.parent.name.removeprefix('sspks-worker-')
        if re.fullmatch('[a-f0-9]{24}', scope):
            cmd.extend(['--label', CONTAINER_SCOPE_LABEL + '=' + scope])
    env = ['HOME=/tmp', 'GOTOOLCHAIN=local', 'GOPROXY=off', 'CARGO_INCREMENTAL=0',
           'CARGO_PROFILE_DEV_DEBUG=0', 'COMPOSER_DISABLE_NETWORK=1', 'MAVEN_CONFIG=/tmp/.m2']
    for key in env:
        cmd.extend(['--env', key])
    if build:
        cmd.extend(['--tmpfs', '/output:rw,exec,nosuid,nodev,size=2900m,uid=1000,gid=1000'])
        mount(cmd, bundle, '/input.tar')
        for dst in ('/deps', '/dependency-cache'):
            mount(cmd, ctx.deps, dst)
        if (ctx.deps/'manager.tgz').is_file():
            mount(cmd, ctx.deps/'manager.tgz', '/sspks-manager.tgz')
        mount(cmd, WORKER/'build-application.sh', '/build-application.sh')
        mount(cmd, WORKER/'sspks/build/sspks_tools.sh', '/sspks-tools.sh')
        extract = 'jar xf /input.tar' if getattr(ctx.driver, 'SOURCE_FORMAT', 'tar') == 'zip' else 'tar xf /input.tar'
        prefix = 'mkdir /tmp/src /output/verified; cd /tmp/src; ' + extract + '; cd -- ' + shlex.quote(ctx.plan['dir'])
        body = prefix + '\n' + script + '\n'
        # Keep the output channel away from all build commands.
        body = '(\n' + body + ') >&2\ntar -C /output/verified --hard-dereference -cf - .'
    else:
        cmd.extend(['--env', 'SPK_TRIAL_PROOF=' + ctx.proof])
        cmd.extend(['--tmpfs', '/app:rw,exec,nosuid,nodev,size=1500m,uid=1000,gid=1000'])
        mount(cmd, package, '/trial.spk')
        body = 'cd /app; tar xOf /trial.spk package.tgz | tar xzf -\n' + script
    cmd.extend([ctx.image, '-euo', 'pipefail', '-c', body])
    log = ctx.root / ('build.log' if build else 'runtime.log')
    require_active_attempt()
    timeout = min(1800 if build else 360, ctx.deadline - time.monotonic())
    if timeout <= 0:
        raise TimeoutError('Verification deadline expired')
    inherited = (ctx.lock_fd,) if ctx.lock_fd is not None else ()
    with log.open('wb') as stream, subprocess.Popen(
            cmd, stdout=output if build else stream, stderr=stream, start_new_session=True, pass_fds=inherited) as process:
        try:
            code = wait_for_build_process(process, timeout)
        except BaseException:
            stop_build_process(process)
            subprocess.run(['docker','stop','--timeout','5',name], timeout=20, capture_output=True)
            raise
        if code:
            raise subprocess.CalledProcessError(code, cmd)


def pack(ctx, bundle, work):
    payload = work / 'payload'
    payload.mkdir()
    with tarfile.open(bundle, 'r:') as source:
        count = regular_files(source, payload)
    select = getattr(ctx.driver, 'select_payload', None)
    if select:
        count -= select(payload, PLATFORM)
    if ctx.metadata is not None:
        metadata = ctx.metadata
        info = (metadata / 'INFO').read_text(encoding='utf-8')
        packages = re.findall(r'(?m)^package="([A-Za-z0-9_.-]+)"$', info)
        if len(packages) != 1:
            raise ValueError('Ambiguous verification package identifier')
        package_id = packages[0]
    else:
        metadata = work / 'meta'
        hooks = metadata / 'scripts'
        hooks.mkdir(parents=True)
        # Trial IDs never overlap production package IDs. Explicitly reject DSM installation.
        package_id = f'trial{uuid.uuid4().hex[:20]}'
        info = (f'package="{package_id}"\nversion="1.0.0-1"\narch="x86_64"\n'
                'displayname="Isolated trial"\nmaintainer="Worker"\nsspks_verification_only="yes"\n'
                'description="Isolated build verification"\nos_min_ver="7.2-64570"\n')
        (metadata/'INFO').write_text(info)
        for name in ('start-stop-status','preinst','preupgrade'):
            hook = hooks / name
            hook.write_text('#!/bin/sh\nexit 1\n')
            hook.chmod(0o755)
    spk = work / 'trial.spk'
    subprocess.run([sys.executable, '-IB', str(WORKER/'package-spk.py'), payload, metadata, spk],
                   check=True, timeout=300)
    with tarfile.open(spk, 'r:') as package:
        if package.extractfile('INFO').read() != info.encode():
            raise ValueError('SPK identity mismatch')
        with tarfile.open(fileobj=package.extractfile('package.tgz'), mode='r|gz') as contents:
            expected = {x.relative_to(payload).as_posix():x for x in payload.rglob('*') if x.is_file()}
            for file in contents:
                if file.isdir():
                    continue
                if not file.isfile() or file.name not in expected:
                    raise ValueError('Unexpected SPK content')
                if hashlib.file_digest(contents.extractfile(file), 'sha256').hexdigest() != digest(expected.pop(file.name)):
                    raise ValueError('SPK file mismatch')
            if expected:
                raise ValueError('SPK payload incomplete')
    dest = ctx.root / 'trial.spk'
    spk.replace(dest)
    return dict(sha256=digest(dest), bytes=dest.stat().st_size, files=count, packageId=package_id)


def build_verify(ctx, report):
    with tempfile.TemporaryDirectory(dir=ctx.root) as tmp:
        work = Path(tmp)
        report('building')
        source_bundle(ctx, work/'input.tar')
        bundle = work / 'build.tar'
        with bundle.open('xb') as out:
            isolated(ctx, ctx.driver.build(ctx), out, bundle=work/'input.tar')
        report('packaging', buildLog=digest(ctx.root/'build.log'))
        package = pack(ctx, bundle, work)
    report('verifying', **package)
    # An imported package may exit successfully before the probe assertions.
    # Require confirmation from inside this invocation, not just exit code 0.
    ctx.proof = 'SPK-PROBE-' + uuid.uuid4().hex
    isolated(ctx, ctx.driver.smoke(ctx), None, package=ctx.root/'trial.spk')
    with (ctx.root/'runtime.log').open('rb') as log:
        if sum(line.rstrip(b'\r\n') == ctx.proof.encode() for line in log) != 1:
            raise DeliveryFailure('Runtime exited without a unique completed probe')
    if digest(ctx.root/'trial.spk') != package['sha256']:
        raise ValueError('SPK changed during verification')
    report('passed', runtimeLog=digest(ctx.root/'runtime.log'), proof=ctx.proof)


def worker_revision():
    files = (WORKER/'runtime.list').read_text().splitlines()
    return hashlib.sha256(''.join(path + '=' + digest(WORKER/path) + '\n' for path in files).encode()).hexdigest()


def batch(projects, catalog, destination):
    """Always start in an empty private directory. No artifacts from prior trials are accepted."""
    if os.environ.get('SPK_CACHE_POOL'):
        raise ValueError('Cold trials require a separate Worker without a shared cache pool')
    if not isinstance(projects, list) or not 1 <= len(projects) <= 100:
        raise ValueError("Expected 1 to 100 source repositories")
    identities = []
    for row in projects:
        if isinstance(row, str):
            row = {'repository':row}
        if not isinstance(row, dict) or set(row) - {'repository','ref'}:
            raise ValueError("Only repository and optional commit are permitted")
        repo, ref = row['repository'], row.get('ref', 'HEAD')
        validate_source(repo, ref)
        identities.append((repo, ref))
    if len(set(identities)) != len(identities):
        raise ValueError("Repeated repository and revision")
    jobs, downloads = catalog.get('buildJobs', 1), catalog.get('downloadJobs', 3)
    if not (type(jobs) is int and type(downloads) is int and 1 <= jobs <= 4 and 1 <= downloads <= 8):
        raise ValueError("Invalid parallelism")
    destination.mkdir(mode=0o700)
    root = destination.resolve()
    revision = worker_revision()
    manifest = dict(id=uuid.uuid4().hex, worker=revision, started=time.time(), platform=PLATFORM,
                    catalog=hashlib.sha256(json.dumps(catalog, sort_keys=True).encode()).hexdigest())
    save(root/'batch.json', manifest)
    slots = threading.BoundedSemaphore(jobs)

    def job(index, identity):
        folder = root / f'{index:03d}'
        folder.mkdir(mode=0o700)
        row = dict(index=index, repository=identity[0], ref=identity[1], events=[])

        def report(state, **details):
            row.update(details, state=state)
            row['events'].append(dict(state=state, time=time.time()))
            save(folder/'result.json', row)
            print(folder.name, identity[0], state, flush=True)

        report('fetching')
        try:
            commit = checkout(folder/'source', *identity)
            report('planning', commit=commit)
            save(folder/'source.json', dict(repository=identity[0], ref=identity[1],
                                            commit=commit, received=time.time()))
            trial = Trial(folder, row, catalog)
            report('preparing', entry=trial.plan, image=trial.image, versions=trial.versions)
            trial.prepare()
            report('ready', modules=trial.submodules, dependencyLog=digest(trial.log) if trial.log.exists() else None)
            with slots:
                build_verify(trial, report)
        except (ValueError, OSError, RuntimeError, KeyError, TypeError, tarfile.TarError,
                subprocess.SubprocessError, zipfile.BadZipFile) as exc:
            reason = type(exc).__name__
            if isinstance(exc, subprocess.CalledProcessError):
                reason += ' exit ' + str(exc.returncode)
            elif not isinstance(exc, subprocess.SubprocessError):
                reason += ' ' + str(exc)[:300]
            report('failed', failedAt=row['state'], reason=reason)
        except Exception as exc:
            # A malformed manifest must not erase other repositories' results.
            # Do not persist unknown exception values, which may contain source data.
            report('failed', failedAt=row['state'], reason=type(exc).__name__)
        return row

    with concurrent.futures.ThreadPoolExecutor(max_workers=downloads, thread_name_prefix='spk-delivery') as pool:
        queued = [pool.submit(copy_context().run, job, i, source) for i, source in enumerate(identities, 1)]
        rows = [task.result() for task in queued]
    passed = sum(row['state']=='passed' for row in rows)
    same = revision == worker_revision()
    save(root/'result.json', dict(manifest, finished=time.time(), sameWorker=same, passed=passed, projects=rows))
    print(f"Verified {passed}/{len(rows)}. Unchanged Worker: {same}", flush=True)
    return 0 if same and passed == len(rows) else 1


def verify_projects(sources, catalog, destination):
    before = os.umask(0o077)
    try:
        return batch(json.loads(sources.read_bytes()), json.loads(catalog.read_bytes()), destination)
    finally:
        os.umask(before)
