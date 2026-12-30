"""Check Docker's containerd image-store export without invoking Docker."""

import gzip
import hashlib
import io
import json
import os
from pathlib import Path
import tarfile
import tempfile
import time
import unittest
from unittest.mock import patch

from sspks.sources.sspks_images import docker_load_archive
from tests.test_image_recovery import write_entry


def digest(data):
    return "sha256:" + hashlib.sha256(data).hexdigest()


def path(descriptor):
    return "blobs/sha256/" + descriptor["digest"][7:]


def snapshot(*, tagged=True, corrupt=None, index=False, sparse=False):
    blobs = {}

    def blob(kind, data):
        descriptor = dict(mediaType="application/vnd.oci.image." + kind, digest=digest(data), size=len(data))
        blobs[path(descriptor)] = data
        return descriptor

    layers = []
    diffs = []
    for number in range(2):
        content = io.BytesIO()
        with tarfile.open(fileobj=content, mode="w") as layer:
            write_entry(layer, f"example{number}.txt", str(number).encode())
        diffs.append(digest(content.getvalue()))
        layers.append(blob("layer.v1.tar+gzip", gzip.compress(content.getvalue(), mtime=1)))
    if corrupt == "diff":
        diffs[1] = diffs[0]
    config = blob("config.v1+json", json.dumps({
        "os": "linux", "architecture": "amd64", "rootfs": {"type": "layers", "diff_ids": diffs},
    }).encode())
    manifest = blob("manifest.v1+json", json.dumps({
        "schemaVersion": 2, "mediaType": "application/vnd.oci.image.manifest.v1+json",
        "config": config, "layers": layers,
    }).encode())
    if corrupt == "config":
        blobs[path(config)] = blobs[path(config)].replace(b"amd64", b"arm64")
    if corrupt == "manifest":
        blobs[path(manifest)] += b" "
    if corrupt == "layer":
        # The compressed digest changes even though the unpacked layer stays identical.
        encoded = blobs[path(layers[1])]
        changed = encoded[:4] + b"\x02" + encoded[5:]
        assert gzip.decompress(changed) == gzip.decompress(encoded)
        blobs[path(layers[1])] = changed
    if index:
        att_config = blob("config.v1+json", b'{"architecture":"unknown","os":"unknown"}')
        proof = blob("proof", b'{"statement":true}')
        proof["mediaType"] = "application/vnd.in-toto+json"
        att = blob("manifest.v1+json", json.dumps({
            "schemaVersion": 2, "mediaType": manifest["mediaType"], "config": att_config, "layers": [proof],
        }).encode())
        att.update(platform={"os":"unknown","architecture":"unknown"}, annotations={
            "vnd.docker.reference.type":"attestation-manifest", "vnd.docker.reference.digest":manifest["digest"]})
        manifest["platform"] = {"os":"linux","architecture":"amd64"}
        if corrupt == "proof":
            blobs[path(proof)] = b'{"statement":fals}'
        if corrupt == "wrong-link":
            att["annotations"]["vnd.docker.reference.digest"] = config["digest"]
        if corrupt == "extra":
            att["platform"] = manifest["platform"]
        entries = [manifest, att]
        if sparse:
            for d in (att_config, proof, att):
                del blobs[path(d)]
            for arch in ("arm64", "arm", "s390x", "riscv64", "ppc64le"):
                entry = dict(manifest, digest=digest(arch.encode()), platform={"os":"linux","architecture":arch})
                link = {**att["annotations"], "vnd.docker.reference.digest": entry["digest"]}
                entries.extend([entry, dict(att, digest=digest(("proof-"+arch).encode()), annotations=link)])
            if corrupt == "urls":
                entries[2]["urls"] = ["https://example.invalid/layer"]
            if corrupt == "target":
                del blobs[path(manifest)]
        manifest = blob("index.v1+json", json.dumps({"schemaVersion": 2, "manifests":entries,
            "mediaType":"application/vnd.oci.image.index.v1+json"}).encode())
    index_entry = dict(manifest)
    if tagged:
        index_entry["annotations"] = {"io.containerd.image.name": "example.invalid/demo:v1",
                                      "org.opencontainers.image.ref.name": "v1"}
    stream = io.BytesIO()
    with tarfile.open(fileobj=stream, mode="w") as archive:
        write_entry(archive, "oci-layout", b'{"imageLayoutVersion":"1.0.0"}')
        write_entry(archive, "index.json", json.dumps({"schemaVersion": 2, "manifests": [index_entry]}).encode())
        write_entry(archive, "manifest.json", json.dumps([{
            "Config": path(config), "Layers": [path(layer) for layer in layers],
            "RepoTags": ["example.invalid/demo:v1"] if tagged else None,
        }]).encode())
        for name, data in blobs.items():
            write_entry(archive, name, data)
    stream.seek(0)
    return stream, manifest, blobs


@patch.dict(os.environ, SPK_WORKER_MIN_FREE_BYTES="1", SPK_WORKER_TARGET_PLATFORM="linux/amd64")
class ContainerdRecoveryTest(unittest.TestCase):
    def test_rebuild_keeps_exact_manifest_and_removes_tag_annotations(self):
        for tagged in (True, False):
            with self.subTest(tagged=tagged), tempfile.TemporaryDirectory() as directory:
                stream, manifest, blobs = snapshot(tagged=tagged)
                output = Path(directory) / "safe.tar"
                deadline = time.monotonic() + 20
                self.assertIsNone(docker_load_archive(stream, output, manifest["digest"], deadline))
                with tarfile.open(output) as restored:
                    index = json.load(restored.extractfile("index.json"))
                    self.assertEqual(index["manifests"], [manifest])
                    self.assertNotIn("annotations", index)
                    self.assertIsNone(json.load(restored.extractfile("manifest.json"))[0]["RepoTags"])
                    self.assertNotIn("repositories", restored.getnames())
                    for name, data in blobs.items():
                        self.assertEqual(restored.extractfile(name).read(), data)
                # Loading a backup performs the same inspection as creating it.
                with output.open("rb") as verified:
                    self.assertIsNone(docker_load_archive(verified, Path(directory) / "restore.tar",
                                                         manifest["digest"], deadline))

    def test_invalid_content_never_produces_a_loadable_backup(self):
        for corrupt in ("config", "layer", "diff", "manifest", "manifest-id"):
            with self.subTest(corrupt=corrupt), tempfile.TemporaryDirectory() as directory:
                stream, manifest, _ = snapshot(corrupt=corrupt)
                expected = digest(b"unrelated") if corrupt == "manifest-id" else manifest["digest"]
                output = Path(directory) / "safe.tar"
                with self.assertRaises(ValueError):
                    docker_load_archive(stream, output, expected, time.monotonic() + 20)
                self.assertFalse(output.exists())

    def test_pinned_index_with_build_proof_roundtrip(self):
        with tempfile.TemporaryDirectory() as directory:
            stream, index, blobs = snapshot(index=True)
            out = Path(directory)/"safe.tar"
            deadline = time.monotonic()+10
            self.assertIsNone(docker_load_archive(stream,out,index["digest"],deadline))
            with tarfile.open(out) as restored:
                self.assertEqual(json.load(restored.extractfile("index.json"))["manifests"],[index])
                for name, data in blobs.items():
                    self.assertEqual(restored.extractfile(name).read(),data)
            with out.open("rb") as raw:
                self.assertIsNone(docker_load_archive(raw,out,index["digest"],deadline,verify_only=True))
            for invalid in ("extra","wrong-link","proof","layer","manifest"):
                with self.subTest(invalid=invalid), self.assertRaises(ValueError):
                    raw, key, _ = snapshot(index=True,corrupt=invalid)
                    docker_load_archive(raw,out,key["digest"],deadline,verify_only=True)

    def test_sparse_registry_index_preserves_pin_and_checks_target(self):
        with tempfile.TemporaryDirectory() as directory:
            out = Path(directory)/"image.tar"
            deadline = time.monotonic() + 15
            raw, index, _ = snapshot(index=True, sparse=True)
            self.assertIsNone(docker_load_archive(raw, out, index["digest"], deadline))
            with tarfile.open(out) as archive:
                self.assertEqual(json.load(archive.extractfile("index.json"))["manifests"], [index])
                self.assertEqual(len(json.load(archive.extractfile(path(index)))["manifests"]), 12)
            with out.open("rb") as data:
                self.assertIsNone(docker_load_archive(data, out, index["digest"], deadline, verify_only=True))
            for invalid in ("urls", "target", "wrong-link", "extra", "layer"):
                with self.subTest(invalid=invalid), self.assertRaises((ValueError, KeyError)):
                    raw, key, _ = snapshot(index=True, sparse=True, corrupt=invalid)
                    docker_load_archive(raw, out, key["digest"], deadline, verify_only=True)
