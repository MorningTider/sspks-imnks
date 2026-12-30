"""Build a private runner from two or more administrator-pinned local images, offline."""
from __future__ import annotations

from contextlib import ExitStack, contextmanager
import io
import re
import subprocess
import tarfile

from sspks.build.sspks_auto_dependencies import check, remaining
from sspks.build.sspks_script_tools import IMAGE_ID
from sspks.runtime.sspks_core import IDENTIFIER, worker_target_platform
from sspks.runtime.sspks_inventory import composition_key, register_trial

# Only fixed Linux tool layouts. Do not copy a project checkout, run a Dockerfile or install packages.
LAYOUT = {"node": ("/usr/local", ("node", "npm", "npx")),
          "python": ("/usr/local", ("python3", "python", "pip3", "pip")),
          "jdk": ("/opt/java/openjdk", ("java", "javac", "jar", "javadoc", "jlink")),
          "dotnet": ("/usr/share/dotnet", ("dotnet",)),
          "go": ("/usr/local/go", ("go", "gofmt"))}


FAMILIES = {"npm": "node", "npx": "node", "python_cmd": "python", "pip": "python",
            "pip3": "python", "java": "jdk"}


def family(tool):
    return FAMILIES.get(tool, tool)


def _layout(slot):
    if re.fullmatch("kit[0-9]{1,2}", slot):
        # A relocatable kit may contain multiple compilers, headers and shared libraries.
        return "/opt/sspks-kit", ()
    return LAYOUT.get(slot)


def labels(environment):
    args = []
    scope = environment.get("SPK_WORKER_CONTAINER_SCOPE", "")
    if re.fullmatch("[a-f0-9]{24}", scope):
        args = ["--label", "com.morningtider.sspks.worker=" + scope, "--label", "com.morningtider.sspks.role=step"]
        for key in ("task", "project"):
            value = environment.get("SPK_WORKER_" + key.upper() + "_ID", "")
            if IDENTIFIER.fullmatch(value):
                args += ["--label", f"com.morningtider.sspks.{key}={value}"]
    return args


def docker(environment, deadline, *args, data=None):
    return subprocess.run(["docker", *args], env=environment, timeout=remaining(deadline),
                          capture_output=True, check=True, input=data).stdout.decode("ascii").strip()


@contextmanager
def stopped(image, environment, deadline):
    check(IMAGE_ID.fullmatch(image), "A tool source requires an exact local image ID.")
    container = docker(environment, deadline, "create", "--network=none", "--pull=never",
                       "--platform", worker_target_platform(), *labels(environment), "--entrypoint=/bin/sh", image)
    check(re.fullmatch("[0-9a-f]{64}", container), "Docker did not identify the temporary environment.")
    try:
        yield container
    finally:
        # This ID was just created and never started. No pre-existing volume or name is accepted.
        subprocess.run(["docker", "rm", "-v", container], env=environment, timeout=10, check=True,
                       stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)


def layout_archive(tools):
    data = io.BytesIO()
    with tarfile.open(fileobj=data, mode="w") as out:
        for name in ("opt/sspks-tools/bin", *("opt/sspks-tools/" + tool for tool in tools)):
            entry = tarfile.TarInfo(name)
            entry.type, entry.mode = tarfile.DIRTYPE, 0o755
            out.addfile(entry)
        for tool in tools:
            for command in _layout(tool)[1]:
                entry = tarfile.TarInfo("opt/sspks-tools/bin/" + command)
                entry.type, entry.mode = tarfile.SYMTYPE, 0o777
                entry.linkname = f"../{tool}/bin/{command}"
                out.addfile(entry)
    return data.getvalue()


def transfer(source, tool, target, environment, deadline):
    # Pipe the trusted Docker archive directly between stopped containers. Never unpack on the host.
    with subprocess.Popen(["docker", "cp", source + ":" + _layout(tool)[0] + "/.", "-"],
                          env=environment, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL) as archive:
        try:
            subprocess.run(["docker", "cp", "-", target + ":/opt/sspks-tools/" + tool], env=environment,
                           stdin=archive.stdout, capture_output=True, check=True, timeout=remaining(deadline))
            check(archive.wait(timeout=remaining(deadline)) == 0, "Tool source could not be copied.")
        finally:
            if archive.poll() is None:
                archive.kill()


def generate(base, donors, environment, deadline):
    """Compose by ID; a Worker receipt and image label must agree before any later reclamation."""
    task = environment.get("SPK_WORKER_TASK_ID", "")
    check(IDENTIFIER.fullmatch(task) and donors and all(_layout(k) for k in donors),
          "Unidentified task or unsupported tool layout.")
    with ExitStack() as stack:
        target = stack.enter_context(stopped(base, environment, deadline))
        docker(environment, deadline, "cp", "-", target + ":/", data=layout_archive(donors))
        roots = ["/opt/sspks-tools/" + k for k in donors]
        def paths(*suffixes):
            return ":".join(root + "/" + suffix for root in roots for suffix in suffixes)
        changes = ["LABEL com.morningtider.sspks.trial=" + task,
                   "ENV PATH=/opt/sspks-tools/bin:" + paths("bin") + ":/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin",
                   "ENV LD_LIBRARY_PATH=" + paths("lib", "lib64"),
                   "ENV LIBRARY_PATH=" + paths("lib", "lib64"),
                   "ENV CPATH=" + paths("include"),
                   "ENV PKG_CONFIG_PATH=" + paths("lib/pkgconfig", "lib64/pkgconfig", "share/pkgconfig"),
                   "ENV CMAKE_PREFIX_PATH=" + ":".join(roots)]
        for tool, image in donors.items():
            with stopped(image, environment, deadline) as source:
                transfer(source, tool, target, environment, deadline)
            if tool == "jdk":
                changes.append("ENV JAVA_HOME=/opt/sspks-tools/jdk")
            if tool == "dotnet":
                changes.append("ENV DOTNET_ROOT=/opt/sspks-tools/dotnet")
            if tool == "go":
                changes.append("ENV GOROOT=/opt/sspks-tools/go")
        options = [option for change in changes for option in ("--change", change)]
        image = docker(environment, deadline, "commit", *options, target)
        check(IMAGE_ID.fullmatch(image) and image not in (base, *donors.values()), "Invalid generated image.")
        register_trial(image, environment, composition_key(base, donors))
        return image
