"""Idle Worker sample download. No project, untrusted path, cache, build script or artifact."""

import hashlib
import json
import re
import subprocess
import time
import zlib

from sspks.build import sspks_auto_dependencies as auto, sspks_dependency_routes as routes
from sspks.runtime.sspks_core import DependencyArchiveError
from sspks.runtime.sspks_transport import WorkerApiError
from sspks.sources.sspks_network import catalog_available
from sspks.sources.sspks_resources import POLICY


# Keep paths local. An authenticated claim only selects a pre-approved ecosystem and endpoint.
_WHEEL = "4721f391ed90541fddacab5acf947aa0d3dc7d27b2e1e8eda2be8970586c3274"
_COMMIT = "7fd1a60b01f91b314f59955a4e4d4e80d8edf11d"
_MAVEN = ("/maven2/junit/junit/4.13.2/junit-4.13.2.jar",
          "8e495b634469d64fb8acfa3495a065cbacc8a0fff55ce1e31007be4c16dc57d3")
_NUGET_FILE = "/v3-flatcontainer/newtonsoft.json/13.0.3/newtonsoft.json.13.0.3.nupkg"
_NUGET_CATALOG = "/v3/catalog0/data/2023.03.08.07.46.17/newtonsoft.json.13.0.3.json"
_SAMPLES = {
    "npm": (auto.NPM, "/is-number/-/is-number-7.0.0.tgz",
            "7b75c1057198cf97696909a9bee176c9c5e9bcb5b03bf3ecef2f484defadd51e"),
    "python": (auto.WHEELS, "/packages/b7/ce/149a00dd41f10bc29e5921b496af8b574d8413afcd5e30dfa0ed46c2cc5e/"
               "six-1.17.0-py2.py3-none-any.whl", _WHEEL),
    "pypi": ("pypi.org", "/pypi/six/1.17.0/json", None),
    "maven": (auto.CENTRAL, *_MAVEN),
    "maven-check": (auto.CENTRAL_MIRROR, *_MAVEN),
    "go": (auto.GO, "/rsc.io/quote/@v/v1.5.2.zip",
           "643fcf8ef4e4cbb8f910622c42df3f9a81f3efe8b158a05825a81622c121ca0a"),
    "cargo": ("static.crates.io", "/crates/itoa/itoa-1.0.11.crate",
              "49f1f14873335454500d59611f1cf4a4b0f786f9ac11f4312a78e4cf2566695b"),
    "nuget-files": ("api.nuget.org", _NUGET_FILE,
                    "872fc189e638ab1056555b03aaa38f68bcb54286e221aa646eb1129babf63c77"),
    "nuget": ("api.nuget.org", _NUGET_CATALOG, None),
    "packagist": (auto.PACKAGIST, "/p2/composer/composer.json", None),
    "composer": (auto.COMPOSER, "/download/2.8.9/composer.phar",
                 "8e8829ec2b97fcb05158236984bc252bef902e7b8ff65555a1eeda4ec13fb82b"),
    "github-tree": (auto.GITHUB, f"/repos/octocat/Hello-World/git/trees/{_COMMIT}?recursive=1", None),
    "github-zip": (auto.CODELOAD, f"/octocat/Hello-World/zip/{_COMMIT}",
                   "586399d9b308be2f280c41fb0d45b9d7c0d53878ae4f99961b7dd0086a679522"),
}
_LIMIT = 4 * 1024 * 1024
_UUID = re.compile(r"[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}")
_next_check = 0


def _read(host, path, deadline):
    data = bytearray()

    def append(chunk):
        auto.check(len(data) + len(chunk) <= _LIMIT, "Oversized sample")
        data.extend(chunk)

    auto.fetch(host, path, deadline, _LIMIT, append)
    return data


def _metadata(ecosystem, body, entry):
    data = json.loads(body, object_pairs_hook=routes._unique)
    if ecosystem == "pypi":
        return any(item["digests"]["sha256"] == _WHEEL for item in data["urls"])
    if ecosystem == "packagist":
        return any(p["version"] == "2.8.9" and p["source"]["reference"] == "b4e6bff2db7ce756ddb77ecee958a0f41f42bd9d"
                   for p in data["packages"]["composer/composer"])
    if ecosystem == "github-tree":
        return data["sha"] == _COMMIT and data["tree"][0]["sha"] == "980a0d5f19a64b4b30a87d4206aade58726b60e3"
    return (ecosystem == "nuget" and data["@id"] == entry and data["id"].lower() == "newtonsoft.json"
            and data["version"] == "13.0.3" and data["packageSize"] == 2441966
            and data["packageHashAlgorithm"].upper() == "SHA512"
            and data["packageHash"] == "mbJSvHfRxfX3tR/U6n1WU+mWHXswYc+SB/hkOpx8yZZe68hNZGfymJu0cjsaJEkVzCMqePiU6LdIyogqfIn7kg==")


def _sample(ecosystem, deadline):
    host, path, expected = _SAMPLES[ecosystem]
    # A missing binding must never silently probe the official origin.
    routes.require(len(routes.ordered(host, None, path)) == 1)
    entry = None
    if ecosystem == "nuget":
        registration = "/v3/registration5-gz-semver2/newtonsoft.json/13.0.3.json"
        doc = json.loads(_read(host, registration, deadline), object_pairs_hook=routes._unique)
        entry = doc["catalogEntry"]
        auto.check(routes.reference(host, entry)[0] == path and
                   routes.reference(host, doc["packageContent"])[0] == _NUGET_FILE, "Unexpected sample")
    body = _read(host, path, deadline)
    digest = hashlib.sha256(body).hexdigest()
    ok = digest == expected if expected else _metadata(ecosystem, body, entry)
    return {"outcome": "VERIFIED" if ok else "INVALID", "bytes": len(body), "digest": digest}


def verify(claim):
    """Use the actual network catalog, local credentials and registry transport. Return no raw errors."""
    started = time.monotonic()
    result = {"outcome": "POLICY", "bytes": 0}
    stats = []
    try:
        snapshot, ecosystem = claim["dependencySources"], claim["ecosystem"]
        group, = snapshot["groups"]
        seconds = claim["fileSeconds"]
        inherited = ecosystem == "nuget-files" and group["ecosystem"] == "nuget"
        if ((inherited or group["ecosystem"] == ecosystem) and ecosystem in _SAMPLES and len(group["routes"]) == 1
                and type(seconds) is int and 5 <= seconds <= 300):
            with POLICY.bind({"network": claim["network"]}), routes.bind(snapshot) as stats:
                result = _sample(ecosystem, started + seconds)
    except auto.DependencyNotFound:
        result["outcome"] = "MISSING"
    except (auto.DependencyFetchUnavailable, TimeoutError):
        result["outcome"] = "UNAVAILABLE"
    except routes.DependencyAccessError:
        result["outcome"] = "ACCESS" if stats else "POLICY"
    except (DependencyArchiveError, ValueError, KeyError, TypeError, AttributeError, IndexError, RecursionError, zlib.error):
        if stats:
            result["outcome"] = "INVALID"
    if len(stats) == 1:
        result["proxy"] = stats[0]["proxy"]
    result["elapsedMillis"] = int((time.monotonic() - started) * 1000)
    return result


def poll(request, password):
    """Lower priority than real claims. Old servers need no configuration changes."""
    global _next_check
    now = time.monotonic()
    if now < _next_check:
        return
    _next_check = now + 10
    route = "/dependency-probes"
    try:
        fields = ["dependencyCatalogV2=true"] if catalog_available() else []
        claim = request(password, route + "/claim", fields, timeout=5)
        if not claim:
            return
        identifier, lease = claim["id"], claim["leaseId"]
        if not _UUID.fullmatch(identifier) or not _UUID.fullmatch(lease):
            return
        outcome = verify(claim)
        fields = [f"leaseId={lease}", *(f"{key}={value}" for key, value in outcome.items())]
        request(password, f"{route}/{identifier}/finish", fields, timeout=5)
    except WorkerApiError as error:
        if error.status in (403, 404):
            _next_check = now + 90
        else:
            print(f"Dependency probe rejected (HTTP {error.status})", flush=True)
    except (OSError, ValueError, subprocess.SubprocessError, TypeError, KeyError):
        print("Dependency probe did not complete", flush=True)
