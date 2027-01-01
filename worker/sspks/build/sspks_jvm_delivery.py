"""Discover and exercise a standalone Spring Boot JAR without executing project code on the host."""
from __future__ import annotations

import os
from pathlib import Path
import re
import shutil

from sspks.build.sspks_maven import xml
from sspks.runtime.sspks_core import DependencyArchiveError


# JDK images include jar. On some emulated targets GNU tar cannot open nested paths.
SOURCE_FORMAT = "zip"

_NON_CODE = re.compile(r'//[^\n]*|/\*.*?(?:\*/|\Z)|""".*?(?:"""|\Z)|"(?:[^"\\]|\\.)*"|\'(?:[^\'\\]|\\.)*\'', re.S)
_GET = re.compile(r"@(?:[\w.]+\.)?GetMapping\b")
_STATIC_ROUTE = re.compile(r'\s*\(\s*(?:(?:path|value)\s*=\s*)?"([^"]{1,256})"\s*\)')
_PATH = re.compile(r"/(?:[a-zA-Z0-9_-]+(?:/[a-zA-Z0-9_-]+)*/?)?")


def _code(source: str) -> str:
    """Mask literals and comments without moving annotation offsets."""
    return _NON_CODE.sub(lambda m: " " * len(m[0]), source)


def _service(root: Path, files: list[Path]) -> str | None:
    model = xml((root / "pom.xml").read_text(encoding="utf-8-sig"))
    if model.findtext("packaging", "jar") != "jar":
        return None
    if not any((p.findtext("groupId", "").strip(), p.findtext("artifactId", "").strip())
               == ("org.springframework.boot", "spring-boot-maven-plugin")
               for p in model.findall("build/plugins/plugin")):
        return None
    mains = 0
    routes = set()
    for path in files:
        source = path.read_text(encoding="utf-8-sig")
        code = _code(source)
        if re.search(r"@(?:[\w.]+\.)?SpringBootApplication\b", code):
            mains += len(re.findall(r"\b(?:static\s+void|fun)\s+main\s*\(", code))
        if re.search(r"@(?:[\w.]+\.)?RequestMapping\b", code):
            # Never mistake a class-level prefix for a complete GET target.
            continue
        for annotation in _GET.finditer(code):
            route = _STATIC_ROUTE.match(source, annotation.end())
            if route and _PATH.fullmatch(route[1]):
                routes.add(route[1])
    if mains != 1 or not routes:
        return None
    if "/" in routes:
        return "/"
    return next(iter(routes)) if len(routes) == 1 else None


def plan(src: Path) -> dict | None:
    """A primary service wins over examples. Tied runnable modules require explicit selection."""
    modules = {}
    tested = set()
    budget = 32 * 1024 * 1024
    for folder, dirs, names in os.walk(src):
        dirs[:] = [d for d in dirs if d not in (".git", "target", "node_modules")]
        root = Path(folder)
        for name in names:
            path = root / name
            test = False
            if name == "pom.xml":
                module = root
            elif name.endswith((".java", ".kt")):
                parts = path.relative_to(src).parts
                idx = next((i for i in range(len(parts) - 3)
                            if parts[i] == "src" and parts[i + 1] in {"main", "test"}
                            and parts[i + 2] in {"java", "kotlin"}), None)
                if idx is None:
                    continue
                test = parts[idx + 1] == "test"
                module = src.joinpath(*parts[:idx])
            else:
                continue
            if path.is_symlink() or not path.is_file():
                raise DependencyArchiveError("Maven discovery requires regular files.")
            size = path.stat().st_size
            budget -= size
            if budget < 0 or size > 4 * 1024 * 1024:
                raise DependencyArchiveError("Maven discovery source limit exceeded.")
            files = modules.setdefault(module, [])
            if test:
                if re.search(r"@(?:[\w.]+\.)?Test\b", _code(path.read_text(encoding="utf-8-sig"))):
                    tested.add(module)
            elif name != "pom.xml":
                files.append(path)
    candidates = {root: route for root, files in modules.items() if files and (root / "pom.xml").is_file()
                  and (route := _service(root, files))}
    if not candidates:
        return None
    if len(candidates) > 1 and src not in candidates:
        tested_candidates = tested.intersection(candidates)
        if len(tested_candidates) != 1:
            raise DependencyArchiveError("Multiple Maven services. Select a module explicitly.")
        selected = tested_candidates.pop()
    else:
        selected = src if src in candidates else next(iter(candidates))
    result = {"tool": "maven", "dir": selected.relative_to(src).as_posix(), "image": "maven"}
    pom = xml((selected / "pom.xml").read_text(encoding="utf-8-sig"))
    level = pom.findtext("properties/maven.compiler.release") or pom.findtext("properties/java.version")
    if level:
        if not re.fullmatch(r"(1[.])?[0-9]{1,2}", level.strip()):
            raise DependencyArchiveError("JDK release requires a static compiler target.")
        result["requirements"] = [">=" + level.strip().removeprefix("1.")]
    if candidates[selected] != "/":
        result["probe"] = candidates[selected]
    return result


def prepare(ctx) -> None:
    if any(ctx.deps.iterdir()):
        raise DependencyArchiveError("Maven delivery requires an empty dependency directory.")
    cache = ctx.stage()
    marker = cache / ".sspks-auto-v1" if cache else None
    if not marker or not marker.is_file() or marker.read_text(encoding="ascii").strip() != "maven":
        raise DependencyArchiveError("No verified Maven dependency stage.")
    shutil.copytree(cache, ctx.deps, dirs_exist_ok=True)


def build(ctx) -> str:
    """Offline lifecycle, including upstream tests. Emit exactly one executable JAR."""
    return r"""
export MAVEN_CONFIG=/tmp/.m2
export MAVEN_OPTS="-Xmx768m -Duser.home=/tmp"
if [[ -e target || -L target ]]; then
    echo "Refusing pre-existing Maven output in the checkout" >&2
    exit 1
fi
mkdir -p /tmp/maven-repo
cp -R /deps/. /tmp/maven-repo/
mvn --batch-mode --offline -Dmaven.repo.local=/tmp/maven-repo package
selected=
for candidate in target/*.jar; do
    [[ -f "$candidate" && ! -L "$candidate" ]] || continue
    jarfile="$PWD/$candidate"
    manifest=$(mktemp -d /tmp/manifests.XXXXXX)
    (cd "$manifest" && jar xf "$jarfile" META-INF/MANIFEST.MF)
    file="$manifest/META-INF/MANIFEST.MF"
    [[ -f "$file" ]] && grep -q '^Main-Class: ' "$file" || continue
    [[ -z "$selected" ]] || { echo "Multiple executable JARs" >&2; exit 1; }
    selected=$candidate
done
[[ -n "$selected" ]] || { echo "No executable JAR" >&2; exit 1; }
cp -- "$selected" /output/verified/application.jar
"""


def smoke(ctx) -> str:
    """Check two separate JVM processes against loopback using only the package."""
    path = ctx.plan.get("probe", "/")
    if not _PATH.fullmatch(path) or len(path) > 256:
        raise DependencyArchiveError("Expected a literal loopback GET path.")
    return r"""
test -s application.jar
for cycle in 1 2; do
    java -Duser.home=/tmp -Xmx512m -jar application.jar --server.address=127.0.0.1 --server.port=18181 > /tmp/server.log 2>&1 &
    pid=$!
    ready=0
    for n in {1..90}; do
        kill -0 "$pid" 2>/dev/null || break
        status=$(curl --noproxy '*' -s --max-time 3 --max-filesize 4194304 -o /tmp/response -w '%{http_code}' http://127.0.0.1:18181__GET_PATH__) || status=
        if [[ "$status" = 200 && -s /tmp/response ]]; then ready=1; break; fi
        sleep 1
    done
    if [[ "$ready" != 1 ]]; then
        tail -20 /tmp/server.log >&2
        exit 1
    fi
    kill -TERM "$pid"
    wait "$pid" || [[ "$?" = 143 ]]
    echo "JAR service cycle $cycle HTTP 200 ($(wc -c </tmp/response) bytes)"
done
echo "$SPK_TRIAL_PROOF"
""".replace("__GET_PATH__", path)
