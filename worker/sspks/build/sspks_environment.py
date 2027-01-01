"""Check tool locks before any project step; repair only from a frozen project policy."""
from __future__ import annotations

import re
import subprocess

from sspks.build.sspks_auto_dependencies import check, read_lock, remaining
from sspks.build.sspks_catalog import configure, expanded_candidates, selected_step
from sspks.build.sspks_dependencies import dependency_log
from sspks.build.sspks_requirements import script_requirements
from sspks.build.sspks_script_tools import IMAGE_ID, PROBES
from sspks.build.sspks_versions import matches, satisfies
from sspks.build.sspks_toolchain import managed_probe, parse_lock
from sspks.build.sspks_trial import family, generate, labels, LAYOUT
from sspks.runtime.sspks_core import DependencyArchiveError, worker_target_platform
from sspks.runtime.sspks_inventory import record_image, reuse_trial
from sspks.sources.sspks_image_recovery import backup, download_candidate, recover
from sspks.sources.sspks_images import inspect_cached_image
from sspks.sources.sspks_resources import retry_transient

COMMANDS = {
    **PROBES,
    **{tool: tool + " --version" for tool in (
        "node", "npm", "npx", "pnpm", "yarn", "deno", "bun", "pip", "pip3", "uv", "poetry", "cargo",
        "dotnet", "clang", "cc", "make", "cmake", "ruby", "swift", "swiftc", "dart")},
    "python_cmd": "python --version", "go": "go version", "rust": "rustc --version",
    "jdk": "javac -version", "java": "java -version", "maven": "mvn -B -v", "gradle": "gradle --offline --version",
    "scala": "scalac -version", "kotlin": "kotlinc -version", "gcc": "gcc -dumpfullversion -dumpversion",
    "gxx": "g++ -dumpfullversion -dumpversion", "clangxx": "clang++ --version", "cxx": "c++ --version",
    "zig": "zig version", "php": "php -r 'echo PHP_VERSION;'", "composer": "composer --no-ansi --no-plugins --version",
    "perl": "perl -e 'printf \"%vd\", $^V'", "lua": "lua -v",
}

# Neither the source tree nor command arguments enter the isolated sample container.
TRIALS = {
    "bash": "bash -n -c 'printf ok'",
    "python": """python3 -I -c 'compile("x=1", "trial", "exec")'""",
    "python_cmd": """python -E -c 'compile("x=1", "trial", "exec")'""",
    "node": """node -e 'new Function("return 1")()'""",
    "deno": """deno eval 'const n: number = 1'""",
    "bun": "bun -e 'const n = 1'",
    "go": "echo 'package trial' > t.go && go tool compile t.go",
    "rust": "echo 'pub const N:i32=1;' | rustc --crate-type=lib --emit=metadata -o trial.rmeta -",
    "jdk": "echo 'class Trial {}' > Trial.java && javac -J-Xmx128m -proc:none Trial.java",
    "kotlin": "echo 'class Sample' > Sample.kt && kotlinc -J-Xmx192m Sample.kt -d sample.jar",
    "scala": "echo 'object Simple {}' > Simple.scala && scalac Simple.scala",
    "dotnet": """dotnet new classlib -o trial --no-restore
echo '<configuration><packageSources><clear /></packageSources></configuration>' > NuGet.Config
dotnet restore trial --configfile NuGet.Config
dotnet build trial --no-restore -p:UseSharedCompilation=false""",
    **{tool: "echo 'int f(void){return 1;}' | " + compiler + " -x " + language + " -c - -o sample.o"
       for tool, compiler, language in (("gcc","gcc","c"), ("cc","cc","c"), ("clang","clang","c"),
                                        ("gxx","g++","c++"), ("cxx","c++","c++"), ("clangxx","clang++","c++"))},
    "zig": "echo 'export fn f() i32 { return 1; }' > t.zig && zig build-obj t.zig",
    "cmake": "echo 'set(N 1)' > trial.cmake && cmake -P trial.cmake",
    "make": "echo 'all: ; @true' | make -f -",
    "php": "echo '<?php echo 1;' | php -n -l",
    "ruby": "ruby -c -e 'n=1'",
    "perl": "perl -c -e 'my $n=1'",
    "lua": "lua -e 'assert(loadstring and loadstring(\"return 1\") or load(\"return 1\"))'",
    "swift": "swift -e 'let n: Int = 1'",
    "swiftc": "echo 'let n: Int = 1' | swiftc -typecheck -",
    "dart": "echo 'void main() {}' > trial.dart && dart compile kernel trial.dart -o trial.dill",
}


def sandbox(image, command, environment, deadline):
    check(IMAGE_ID.fullmatch(image), "Preflight requires a verified local image.")
    args = ["docker", "run", "--pull=never", "--rm", "--network=none", "--read-only",
            "--cap-drop=ALL", "--security-opt=no-new-privileges", "--user=65534:65534",
            "--pids-limit=96", "--memory=512m", "--cpus=1", "--tmpfs", "/tmp:rw,nosuid,nodev,size=128m",
            "--workdir=/tmp", "--env", "HOME=/tmp", "--env", "GOTOOLCHAIN=local", "--env", "GOPROXY=off",
            "--env", "COREPACK_ENABLE_NETWORK=0", "--env", "DOTNET_CLI_TELEMETRY_OPTOUT=1",
            "--platform", worker_target_platform(), *labels(environment), "--entrypoint=/bin/sh", image, "-c", command]
    result = subprocess.run(args, env=environment, capture_output=True, timeout=remaining(deadline))
    if result.returncode == 125 and any(reason in result.stderr.lower() for reason in
            (b"context deadline exceeded", b"temporarily unavailable", b"connection reset", b"i/o timeout")):
        raise TimeoutError("Docker is temporarily unavailable.")
    check(result.returncode == 0, "The isolated preflight or trial failed.")
    return result.stdout.decode("utf-8", "replace")


def probe(image, commands, environment, deadline):
    # Values from the repository are never interpolated. Only emit a tool name and one version line.
    script = []
    for tool, command in commands.items():
        extract = {"gradle": "grep '^Gradle '", "maven": "grep 'Apache Maven '",
                   "composer": "grep '^Composer version '"}.get(tool, '(IFS= read -r line; printf "%s\\n" "$line")')
        script.append(f'if v=$({command} 2>&1); then printf "{tool} "; printf "%s\\n" "$v" | {extract}; fi')
    output = sandbox(image, "\n".join(script), environment, deadline)
    versions = {}
    for line in output.splitlines():
        name, _, raw = line.partition(" ")
        if name in ("jdk", "java"):
            found = re.search(r'(?:(?:javac|java|openjdk)(?: version)?\s+"?)?([0-9]{1,8}(?:[.][0-9]{1,8}){0,3})', raw)
        else:
            found = (re.search(r"(?<![\d.])\d{1,8}(?:\.\d{1,8}){1,3}(?![\d.])", raw)
                     or re.fullmatch(r"v?\d{1,8}", raw.strip()))
        if name in commands and found:
            value = found[1] if name in ("jdk","java") else found[0].removeprefix("v")
            suffix = raw[found.end():]
            # Reject preview/nightly version numbers before comparison. Keep vendor suffixes
            # from git, buildx, Docker and Bash and standard Java update notation.
            if (re.match(r"(?i)[._-]?(?:alpha|beta|rc|ea|preview|dev|nightly|snapshot|[ab]\d)", suffix)
                    or (name in ("node","npm","python","python_cmd","rust","cargo","go") and
                        re.match(r"[-A-Za-z]",suffix))):
                continue
            versions[name] = value[2:] if name in ("jdk","java") and value.startswith("1.8.") else value
    return versions


def trial(image, tools, environment, deadline):
    """Only compile Worker-owned samples. Real project scripts are never used as retry probes."""
    sandbox(image, "set -e\n" + "\n".join(command for key, command in TRIALS.items() if key in tools),
            environment, deadline)


def demands(step, workspace, commit, environment, deadline):
    # Managers staged in the verified dependency archive are checked later inside the real step.
    pins = parse_lock(step)
    action = managed_probe(step)
    if action:
        tool = next(iter(pins))
        flag = {"long": "--version", "short": "-version", "version": "version"}[action]
        return {tool: [pins[tool]]}, {tool: f'"$(command -v {tool})" {flag}'}
    staged = {"npm", "pnpm", "yarn", "composer", "cmake"}
    needed = {name: [version] for name, version in pins.items() if name in COMMANDS and name not in staged}
    if step["autoToolchain"] == "script":
        def source(folder, name):
            if environment.get("SPK_WORKER_EMPTY_SOURCE") != "1":
                return read_lock(workspace, environment.get("SPK_WORKER_VERIFIED_TREE") or commit,
                                 folder, name, environment, deadline)

        script_requirements(step["command"], step.get("workDirectory") or ".", source, needed)
    return needed, {name: COMMANDS[name] for name in sorted(needed)}


def candidates(task, step):
    policy = task.get("environmentPlan") or {}
    if (task.get("replay") or step["autoToolchain"] not in ("script", "buildkit")
            or policy.get("enabled") is not True or policy.get("baseImage") != step["image"]):
        return None, False
    ids = policy.get("candidates")
    automatic = (policy.get("catalog") or {}).get("autoResolve") is True
    check(isinstance(ids, list) and (automatic or ids) and len(ids) <= 32 and all(
        isinstance(item, str) and IMAGE_ID.fullmatch(item) for item in ids)
        and len(set(ids)) == len(ids) and step["image"] not in ids, "Invalid pre-approved candidate IDs.")
    return ids, policy.get("generate") is True


def select(task, step, index, workspace, commit, environment, deadline, log, session=None):
    required, commands = demands(step, workspace, commit, environment, deadline)
    allowed, compose = candidates(task, step)
    sources, upgrades = configure(task["environmentPlan"] if allowed is not None else None, step, required, commands, COMMANDS)
    measured = {}

    def inspect(image):
        info = inspect_cached_image(image, environment=environment, timeout=remaining(deadline))
        if info and info[2] == worker_target_platform() and (not IMAGE_ID.fullmatch(image) or info[1] == image):
            return info[1]

    def attempt(action):
        return retry_transient(action, deadline, lambda _: log(f"Environment preflight: {index} RETRY"),
                               (subprocess.TimeoutExpired, TimeoutError))

    def measure(image):
        actual = attempt(lambda: probe(image, commands, environment, deadline))
        measured[image] = actual
        gaps = {key for key, specs in required.items() if not matches(actual.get(key), specs)}
        if image == original:
            for tool in sorted(gaps):
                expected = " ".join(required[tool]) or "required"
                if re.fullmatch(r"[0-9<>=.,|~^*xX +!-]{1,160}", expected) or expected == "required":
                    log(f"Environment mismatch: {index} {tool} {actual.get(tool, 'missing')} {expected}")
        return gaps

    original = attempt(lambda: inspect(step["image"]))
    check(original, "Preflight could not verify the pinned execution image.")
    missing = measure(original)
    if not missing:
        check(not upgrades, "The original image must match its approved tool lock.")
        return step
    log(f"Environment preflight: {index} MISMATCH")
    reason = "Missing or incompatible tools: " + ", ".join(sorted(missing)) + "."
    log(reason)

    def recovery_log(message):
        log("Environment recovery: " + message)

    donors, covered = {}, set()
    choices = expanded_candidates(allowed, task, step, required, missing, environment,
                                  workspace, deadline, log) if allowed is not None else ()
    for image in choices:
        if session and session.rollback and not session.was_source(index, image):
            continue
        present = attempt(lambda: inspect(image))
        if not present:
            restored = recover(image, environment, workspace, deadline, recovery_log)
            if not restored and image in sources:
                restored = download_candidate(sources[image], image, environment, workspace, deadline, recovery_log)
            if restored:
                present = attempt(lambda: inspect(image))
        if not present:
            continue
        try:
            gaps = measure(image)
            if not gaps:
                attempt(lambda: trial(image, required, environment, deadline))
                target, mode, used = image, "DIRECT", [image]
                break
        except DependencyArchiveError:
            log(f"Environment preflight: candidate {image} failed its isolated checks.")
            continue
        if not compose:
            continue
        for tool in sorted(missing - gaps - covered):
            name = family(tool)
            siblings = {key for key in required if family(key) == name}
            if name in LAYOUT and not gaps.intersection(siblings):
                donors[name] = image
                covered.update(siblings)
        extra = missing - gaps - covered
        if extra and not extra.intersection({"bash", "git", "buildx", "docker"}):
            try:
                attempt(lambda: sandbox(image, "test -d /opt/sspks-kit", environment, deadline))
            except DependencyArchiveError:
                continue
            donors["kit" + str(len(donors))] = image
            covered.update(extra)
    else:
        check(compose and missing <= covered, reason + " No compatible approved environment.")
        cached = session.composed(index, donors) if session else None
        if cached and reuse_trial(cached, original, donors, environment):
            target = cached
        else:
            check(not session or not session.rollback, "Previous environment no longer available.")
            target = generate(original, donors, environment, deadline)
        check(inspect(target) and not measure(target), "Generated environment does not satisfy all tool locks.")
        attempt(lambda: trial(target, required, environment, deadline))
        mode, used = "COMPOSED", list(dict.fromkeys(donors.values()))
    if session:
        session.selected(index, target, donors if mode == "COMPOSED" else {}, log)
    for image in used:
        record_image(image, image, environment)
        if environment.get("SPK_WORKER_TASK_ID"):
            backup(image, environment, deadline, lambda message: log("Environment recovery: " + message))
    log(f"Environment selection: {index} {mode} {target} " + ",".join(used))
    selected = selected_step(step, target, upgrades, measured[target], index, log)
    # Authorization belongs to the approved input. Cache layers still key on the actual image.
    if step.get("autoToolchain") == "buildkit":
        selected["_preflightBaseImage"] = step["image"]
    return selected


def preflight(task, stages, workspace, commit, environment, deadline, session=None):
    # A large build report truncates phase previews from the left. Keep the approval evidence at the tail.
    selections = []

    def log(line):
        if line.startswith(("Environment selection: ", "Environment catalog: ", "Environment upgrade: ")):
            selections.append(line)
        else:
            dependency_log(workspace / "prepare-toolchain.log", line)

    result = []
    for index, step in enumerate(stages, 1):
        if not step.get("autoToolchain"):
            result.append(step)
            continue
        try:
            result.append(select(task, step, index, workspace, commit, environment, deadline, log, session))
            log(f"Environment preflight: {index} OK")
        except DependencyArchiveError as error:
            log(f"Environment preflight: {index} BLOCKED")
            log(str(error))
            raise
        except (ValueError, AttributeError, TypeError, OSError, subprocess.SubprocessError) as error:
            log(f"Environment preflight: {index} BLOCKED")
            raise DependencyArchiveError("Cannot verify the requested environment or its manifests.") from error
    if session:
        session.evidence = selections
    else:
        for selection in selections:
            dependency_log(workspace / "prepare-toolchain.log", selection)
    return result
