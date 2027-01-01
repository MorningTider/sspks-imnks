"""Automatic, non-publishable build mode for a pinned platform Git lease."""

from __future__ import annotations

import hashlib
import json
import os
from pathlib import Path
import re
import stat
import sys
import time
import zipfile

from sspks.build import sspks_delivery as delivery
from sspks.build import sspks_dependency_routes
from sspks.packaging.sspks_package import prepare_package_metadata, validate_spk
from sspks.runtime.sspks_core import (
    COMMIT, GITHUB_REPOSITORY, PINNED_IMAGE, record_build_output, require_execution_permit, worker_target_platform,
)

SCHEMA = 21
BUILDKIT_CAPABILITY = 22
DENY_INSTALL = '#!/bin/sh\nexit 1\n'


def _unique(pairs):
    result = dict(pairs)
    if len(result) != len(pairs):
        raise ValueError("Duplicate catalog field")
    return result


def catalog():
    """Never take a catalog path, executable, or image from the remote repository."""
    path = Path(os.environ.get('SPK_AUTO_VERIFY_CATALOG', ''))
    if not path.is_absolute() or path.resolve() != path:
        raise ValueError('An absolute local verification catalog is required')
    with os.fdopen(os.open(path, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK), 'rb') as stream:
        info = os.fstat(stream.fileno())
        if not stat.S_ISREG(info.st_mode) or info.st_mode & 0o022 or info.st_size > 65536:
            raise ValueError('The verification catalog must be a restricted regular file')
        data = json.loads(stream.read(65537), object_pairs_hook=_unique)
    images = data.get('images') if isinstance(data, dict) else None
    if not isinstance(images, dict) or not images or images.keys() - delivery.PROBES.keys():
        raise ValueError('Invalid automatic verification catalog')
    for refs in images.values():
        candidates = refs if isinstance(refs, list) else [refs]
        if not 1 <= len(candidates) <= 16 or any(
                not isinstance(ref, str) or not (PINNED_IMAGE.fullmatch(ref) or re.fullmatch(r'sha256:[a-f0-9]{64}', ref))
                for ref in candidates):
            raise ValueError('Only approved immutable images are accepted')
    if 'php' in images:
        composer = data.get('composer')
        if (not isinstance(composer, dict) or not re.fullmatch(r'\d+\.\d+\.\d+', str(composer.get('version')))
                or not re.fullmatch(r'[a-f0-9]{64}', str(composer.get('sha256')))):
            raise ValueError('Missing trusted Composer pin')
    return data


def available():
    if (not os.environ.get('SPK_AUTO_VERIFY_CATALOG') or sys.version_info < (3, 11)
            or worker_target_platform() != delivery.PLATFORM):
        return False
    try:
        catalog()
    except (OSError, ValueError, RecursionError, RuntimeError):
        print('Automatic verification disabled: check SPK_AUTO_VERIFY_CATALOG and its permissions.', flush=True)
        return False
    return True


def _inputs(task, pipeline):
    info = pipeline.get('packageInfo') or ''
    match = GITHUB_REPOSITORY.fullmatch(task.get('repository') or '')
    if (not match or task.get('source') not in ('BRANCH', 'TAG', 'DEFAULT_BRANCH') or task.get('replay')
            or task.get('environmentPlan') or task.get('releaseAssets')
            or not COMMIT.fullmatch(task.get('commitSha') or '') or task['commitSha'] == '0' * 40
            or not task.get('pipelineRevisionId') or task['pipelineRevisionId'] != pipeline.get('id')
            or not task.get('projectId') or task['projectId'] != pipeline.get('projectId')
            or task.get('image') != 'auto-verify' or pipeline.get('image') != 'auto-verify'
            or pipeline.get('schemaVersion') != SCHEMA or pipeline.get('template') != 'auto-verify'
            or pipeline.get('stages') or pipeline.get('serviceScript') != DENY_INSTALL
            or any(pipeline.get(key) for key in ('preUpgrade', 'postUpgrade', 'packageStep', 'cleanupAfterUpgrade'))
            or not re.search(r'(?m)^sspks_verification_only="yes"$', info)
            or not re.search(r'(?m)^arch="x86_64"$', info) or worker_target_platform() != delivery.PLATFORM):
        raise ValueError('An immutable public Git verification lease is required')
    repository = match[1] + '/' + match[2].removesuffix('.git')
    delivery.validate_source(repository, task['commitSha'])
    return repository


def execute(task, pipeline, version, workspace, log_stage, budget, lock_fd):
    repo = _inputs(task, pipeline)
    approved = catalog()
    metadata = prepare_package_metadata(workspace, pipeline, version)
    for hook in ('preinst', 'preupgrade'):
        target = metadata / 'scripts' / hook
        target.write_text(DENY_INSTALL, encoding='ascii')
        target.chmod(0o755)
    # Keep stage previews host-only. Never turn source, build or runtime output into control messages.
    phase = 'fetch-source'

    def log(message):
        with (workspace / (phase + '.log')).open('a', encoding='utf-8') as output:
            output.write(message + '\n')
        record_build_output((message + '\n').encode())

    def advance(name):
        nonlocal phase
        phase = name
        log_stage(phase)

    artifact = workspace / 'trial.spk'
    checksum = None

    def progress(state, **details):
        nonlocal checksum
        if state == 'building':
            require_execution_permit()
            advance('custom-stage-1')
        elif state == 'packaging':
            log('Offline build completed, log SHA-256 ' + details['buildLog'])
            (workspace / 'image-evidence').write_text(trial.image + '\n' + delivery.PLATFORM + '\n')
            advance('assemble-spk')
        elif state == 'verifying':
            checksum = details['sha256']
            log(f"SPK {details['packageId']} files={details['files']} bytes={details['bytes']} SHA-256={checksum}")
            advance('validate-spk')
            validate_spk(artifact, metadata, native=True)
        elif state == 'passed':
            log('Isolated runtime passed, log SHA-256 ' + details['runtimeLog'])
            log(f"SPK_AUTO_VERIFY {commit} {checksum} {details['proof']}")

    try:
        deadline = time.monotonic() + budget['buildSeconds']
        commit = delivery.checkout(workspace / 'source', repo, task['commitSha'])
        log('Fresh Git checkout ' + commit)
        advance('prepare-toolchain')
        trial = delivery.Trial(workspace, {'commit':commit}, approved, budget=budget,
                               deadline=deadline, lock_fd=lock_fd, metadata=metadata)
        selection = {key: trial.plan[key] for key in ('entry', 'mode', 'target', 'name', 'kind', 'system')
                     if key in trial.plan}
        log(json.dumps(dict(tool=trial.plan['tool'], directory=trial.plan['dir'], image=trial.image,
                            versions=trial.versions, platform=delivery.PLATFORM, selection=selection,
                            catalog=hashlib.sha256(json.dumps(approved, sort_keys=True).encode()).hexdigest()),
                       ensure_ascii=True, separators=(',', ':')))
        advance('prepare-dependencies')
        try:
            trial.prepare()
        finally:
            for message in sspks_dependency_routes.repair_summary():
                log(message)
        log(f"Fresh dependencies prepared, gitlinks={len(trial.submodules)}, trees={len(trial.trees)}, cacheScope=attempt")
        delivery.build_verify(trial, progress)
        return artifact
    except (KeyError, TypeError, AttributeError, IndexError, delivery.DeliveryFailure, OverflowError, zipfile.BadZipFile) as error:
        raise ValueError('Automatic verification failed in ' + phase) from error
