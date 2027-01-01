#!/usr/bin/env python3
"""Run fresh application workflows on a private loopback platform, without publishing."""

import argparse
import hashlib
import http.cookiejar
import json
import os
from pathlib import Path
from contextlib import closing
import re
import secrets
import shutil
import socket
import sqlite3
import subprocess
import sys
import threading
import time
import urllib.error
import urllib.parse
import urllib.request


REPO = Path(__file__).resolve().parents[1]
PROJECTS = '/api/admin/upstream/projects'


class Client:
    def __init__(self, origin, password):
        self.origin = origin
        self.opener = urllib.request.build_opener(urllib.request.ProxyHandler({}),
            urllib.request.HTTPCookieProcessor(http.cookiejar.CookieJar()))
        self.token = self.call('/api/public/csrf')
        self.call('/api/login', form={'username': 'admin', 'password': password})
        self.token = self.call('/api/public/csrf')

    def call(self, route, payload=None, form=None, method=None):
        req = urllib.request.Request(self.origin + route, method=method)
        if payload is not None or form is not None:
            req.add_header(self.token['headerName'], self.token['token'])
            if form is not None:
                req.data = urllib.parse.urlencode(form).encode()
            else:
                req.add_header('Content-Type', 'application/json')
                req.data = json.dumps(payload).encode()
        try:
            with self.opener.open(req, timeout=65) as response:
                result = json.load(response)
        except urllib.error.HTTPError as error:
            raise RuntimeError(f'{route} HTTP {error.code}: {error.read(600)!r}') from None
        if result['code'] != '0':
            raise RuntimeError(result.get('msg'))
        return result['data']


def snapshot(path):
    with path.open('rb') as stream:
        return hashlib.file_digest(stream, 'sha256').hexdigest()


def read_stages(content):
    if not content or not content.startswith('SPK build archive '):
        return {}
    try:
        preview = json.loads(content.partition('\n')[2])['preview']
        stages = json.loads(preview.partition('\n')[2])
        if isinstance(stages, dict) and all(isinstance(v, str) for v in stages.values()):
            return stages
    except (KeyError, AttributeError, TypeError, ValueError):
        pass
    return {}


def evidence(root, row):
    with closing(sqlite3.connect((root / "data/platform.db").as_uri() + "?mode=ro", uri=True)) as db:
        db.row_factory = sqlite3.Row
        task = db.execute("""SELECT t.id AS buildId, t.commit_sha AS commitSha, t.ref_name AS ref,
            t.state AS buildState, t.artifact_id AS artifactId, a.state AS artifactState,
            a.sha256, a.size_bytes AS sizeBytes, a.package_id AS packageId, r.template
            FROM spk_build_tasks t LEFT JOIN spk_artifacts a ON a.id=t.artifact_id
            JOIN spk_build_pipeline_revisions r ON r.id=t.pipeline_revision_id
            WHERE t.project_id=? AND t.id=?""", (row['projectId'], row['buildId'])).fetchone()
        if not task:
            return False
        row.update(dict(task))
        for log in db.execute("""SELECT l.attempt_id, l.output FROM spk_build_attempt_logs l
                JOIN spk_build_attempt_phases p ON p.task_id=l.task_id AND p.attempt_id=l.attempt_id
                WHERE l.task_id=? AND p.position=-1 AND p.stage='attempt-succeeded'""", (row['buildId'],)):
            stages = read_stages(log['output'])
            receipts = re.findall(r'^SPK_AUTO_VERIFY ([a-f0-9]{40}) ([a-f0-9]{64}) (SPK-PROBE-[a-f0-9]{32})$',
                                  stages.get('validate-spk', ''), re.MULTILINE)
            if (len(receipts) != 1 or receipts[0][:2] != (row['commitSha'], row['sha256'])
                    or 'Fresh Git checkout ' + row['commitSha'] not in stages.get('fetch-source', '').splitlines()):
                continue
            try:
                row['environment'] = json.loads(stages['prepare-toolchain'].strip().splitlines()[-1])
            except (KeyError, IndexError, ValueError):
                continue
            row['runtime'] = stages['validate-spk'].splitlines()[0]
            row['dependencies'] = stages.get('prepare-dependencies', '').strip()
            row['downloadSummary'] = stages.get('claimed', '').strip()[:3000]
            row['proof'] = receipts[0][2]
            package = root / 'data' / 'artifacts' / (row['artifactId'] + '.spk')
            if not package.is_file() or package.stat().st_size != row['sizeBytes']:
                return False
            row['storedSha256'] = snapshot(package)
            row['attempt'] = log['attempt_id']
            phases = db.execute("""SELECT stage,elapsed_millis FROM spk_build_attempt_phases
                WHERE task_id=? AND attempt_id=? ORDER BY position""", (row['buildId'], row['attempt']))
            row['elapsedMs'] = dict(phases.fetchall())
            required = ['fetch-source','prepare-toolchain','prepare-dependencies','custom-stage-1',
                        'assemble-spk','validate-spk','upload-spk']
            return (row['buildState'] == 'SUCCEEDED' and row['artifactState'] == 'VERIFICATION_ONLY'
                    and row['storedSha256'] == row['sha256'] and row['template'] == 'auto-verify'
                    and [key for key in row['elapsedMs'] if key in required] == required)
    return False


def worker(root, index, env, stop):
    home = root / f'node-{index}'
    with (home / 'worker.log').open('a') as output:
        while not stop.is_set():
            run = subprocess.run([sys.executable, '-IB', str(root / 'worker' / 'build-worker.py')],
                cwd=home, env=dict(env, SPK_WORKER_NAME=home.name, CREDENTIALS_DIRECTORY=str(home),
                                   SPK_WORKER_INSTANCE_ROOT=str(home), TMPDIR=str(home)),
                stdout=output, stderr=subprocess.STDOUT, stdin=subprocess.DEVNULL)
            stop.wait(3 if run.returncode else 1)


def run(args):
    names = json.loads(args.projects.read_text())
    if (not isinstance(names, list) or not 1 <= len(names) <= 100
            or not all(isinstance(n, str) and re.fullmatch(r'[\w.-]+/[\w.-]+', n) for n in names)
            or len(set(n.lower() for n in names)) != len(names)):
        raise ValueError('A unique list of public owner/repo names is required')
    root = args.destination.resolve()
    root.mkdir(mode=0o700)
    (root/'worker').mkdir()
    shutil.copyfile(args.jar, root / 'worker' / 'platform.jar')
    shutil.copyfile(args.catalog, root / 'catalog.json')
    install = REPO / 'worker'
    for item in ['runtime.list', *(install/'runtime.list').read_text().splitlines()]:
        target = root / 'worker' / item
        target.parent.mkdir(parents=True, exist_ok=True)
        shutil.copy(install / item, target)
    (root / 'data').mkdir()
    (root / 'worker' / 'build-spk.sh').chmod(0o755)
    with socket.socket() as sock:
        sock.bind(('127.0.0.1', 0))
        port = sock.getsockname()[1]
    env = {key: value for key, value in os.environ.items() if key in (
        'PATH','HOME','LANG','LC_ALL','DOCKER_HOST','DOCKER_CONTEXT','JAVA_HOME',
        'SPK_GIT_HTTPS_PROXY','SPK_TOOLCHAIN_HTTPS_PROXY','SPK_BUILD_IMAGE_REGISTRIES',
        'SPK_DEPENDENCY_HTTPS_PROXY','SPK_APPROVED_PROXIES','SPK_DEPENDENCY_REPOSITORIES')}
    env.update(SPK_WORKER_API_PORT=str(port), SPK_WORKER_TARGET_PLATFORM='linux/amd64',
               SPK_BUILD_TIMEOUT_SECONDS='3600', SPK_BUILDKIT_MEMORY_GIB='4',
               SPK_BUILDKIT_CLIENT_MEMORY_GIB='4', SPK_AUTO_VERIFY_CATALOG=str(root / 'catalog.json'))
    credentials = []
    for i in range(args.workers):
        home = root / f'node-{i}'
        home.mkdir()
        key = secrets.token_hex(32)
        credentials.append(f'{home.name}={key}')
        (home / 'worker-password').write_text(key)
    admin = secrets.token_hex(30)
    stop = threading.Event()
    jobs = []
    start = time.monotonic()
    report = {'started':time.time(), 'jarSha256':snapshot(root/'worker'/'platform.jar'),
              'catalogSha256':snapshot(root/'catalog.json'),
              'worker':{item:snapshot(root/'worker'/item) for item in (install/'runtime.list').read_text().splitlines()}, 'projects':[]}
    def save():
        (root / 'report.tmp').write_text(json.dumps(report, indent=2, ensure_ascii=False))
        (root / 'report.tmp').replace(root / 'report.json')
    save()
    with (root / 'platform.log').open('w') as log:
        server = subprocess.Popen(['java','-Xmx1024m','-jar','worker/platform.jar','--server.address=127.0.0.1'],
            env=dict(env, ADMIN_PASSWORD=admin, SPK_WORKER_REGISTRATIONS=','.join(credentials),
                     SPK_SYNOLOGY_DEPENDENCIES_ENABLED='false', PORT=str(port)),
            cwd=root, stdin=subprocess.DEVNULL, stdout=log, stderr=subprocess.STDOUT)
        try:
            while True:
                if server.poll() is not None or time.monotonic() - start > 90:
                    raise RuntimeError('Local platform startup failed')
                try:
                    api = Client(f'http://127.0.0.1:{port}', admin)
                    break
                except urllib.error.URLError:
                    time.sleep(1)
            settings = '/api/admin/platform/settings/automation'
            policy = api.call(settings)
            policy.update(maxConcurrentBuilds=args.workers, maxBuildsPerHost=args.workers, queueMinutes=180)
            policy['runtime'].update(buildSeconds=3600, builderGiB=4, clientGiB=4)
            api.call(settings, policy, method='PUT')
            print('Platform ready', root, flush=True)
            for i in range(args.workers):
                job = threading.Thread(target=worker, args=(root,i,env,stop))
                job.start()
                jobs.append(job)
            pending = {}
            for name in names:
                row = {'repository':name}
                report['projects'].append(row)
                try:
                    created = api.call(PROJECTS+'/auto-verify', {'repository':'https://github.com/'+name})
                    row.update(projectId=created['projectId'], runId=created['run']['id'],
                               state=created['run']['state'])
                    pending[row['runId']] = row
                    print(name, row['runId'], flush=True)
                    if args.repeat:
                        row = dict(repository=name, projectId=created['projectId'])
                        report['projects'].append(row)
                        repeated = api.call(f"{PROJECTS}/{row['projectId']}/workflow/runs", form={})
                        row.update(runId=repeated['id'], state=repeated['state'])
                        pending[row['runId']] = row
                        print(name, row['runId'], flush=True)
                except RuntimeError as error:
                    row.update(state='REJECTED', error=str(error))
                    print(name, row['error'], flush=True)
                save()
            while pending:
                if server.poll() is not None or time.monotonic() - start > args.timeout:
                    raise TimeoutError('Platform stopped or verification deadline reached')
                for run_id, row in list(pending.items()):
                    project = row['projectId']
                    flow = api.call(f"{PROJECTS}/{project}/workflow/runs/{row['runId']}")
                    row.update(state=flow['state'], nodes=flow['nodes'], buildId=flow['buildId'] or
                               next((node['buildId'] for node in flow['nodes'] if node.get('buildId')), None))
                    if row['state'] in ('SUCCEEDED','FAILED'):
                        row.update(verified=evidence(root,row) and row['state']=='SUCCEEDED')
                        print(row['repository'],row['state'],row['verified'],flow['message'],flush=True)
                        del pending[run_id]
                save()
                if pending:
                    time.sleep(5)
            report['finished'] = time.time()
            report['sameWorker'] = all(snapshot(root/'worker'/p) == sha for p,sha in report['worker'].items())
            report['sameServer'] = snapshot(root/'worker'/'platform.jar') == report['jarSha256']
            report['sameCatalog'] = snapshot(root/'catalog.json') == report['catalogSha256']
            save()
            unique = ('runId', 'buildId', 'attempt', 'artifactId', 'proof')
            return 0 if (report['sameWorker'] and report['sameServer'] and report['sameCatalog']
                         and all(row.get('verified') for row in report['projects']) and
                         all(len({r[k] for r in report['projects']}) == len(names) * (2 if args.repeat else 1) for k in unique)) else 1
        finally:
            stop.set()
            for job in jobs:
                job.join()
            if server.poll() is None:
                server.terminate()
                server.wait(timeout=60)
            for i in range(args.workers):
                (root / f'node-{i}' / 'worker-password').unlink(missing_ok=True)


if __name__ == '__main__':
    os.umask(0o077)
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('jar', type=Path)
    parser.add_argument('projects', type=Path)
    parser.add_argument('catalog', type=Path)
    parser.add_argument('destination', type=Path)
    parser.add_argument('--workers', type=int, choices=(1,2,3,4), default=2)
    parser.add_argument('--repeat', action='store_true', help='Start another independent run of every new workflow')
    parser.add_argument('--timeout', type=int, default=7200)
    sys.exit(run(parser.parse_args()))
