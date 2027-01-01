#!/usr/bin/env bash
# Run inside a build container with a writable project checkout.
set -euo pipefail

if [[ $# -ne 3 ]]; then
    echo "Usage: build-application.sh TEMPLATE ARTIFACT_PATH OUTPUT_DIRECTORY" >&2
    exit 2
fi

template=$1
artifact=$2
output=$3
if [[ ${SPK_STAGE_TEST_ONLY:-} == 1 ]]; then
    if [[ "$template" != custom || "${SPK_STAGE_EXECUTOR:-shell}" != shell || -n "$artifact" ]]; then
        echo "Test steps require a Bash script and an empty artifact path." >&2
        exit 2
    fi
    /bin/bash -n /stage-command
    exec /bin/bash -e /stage-command
fi

case "$artifact" in
    ""|/*|..|../*|*/../*|*/..)
        echo "The artifact path must be relative to the project directory." >&2
        exit 2
        ;;
esac

prepare_cache() {
    dependency_copy=$(mktemp -d /output/dependency-cache.XXXXXXXX)
    cp -R /dependency-cache/. "$dependency_copy/"
    chmod -R u+rwX "$dependency_copy"
}

if [[ "$template" == npm || "$template" == pnpm ]]; then
    node_script=${SPK_STAGE_NODE_SCRIPT:-build}
    if [[ ! "$node_script" =~ ^[A-Za-z0-9][A-Za-z0-9:._-]{0,63}$ ]]; then
        echo "Use a package.json script name." >&2
        exit 2
    fi
fi

build_compose() {
    if [[ "$artifact" == input:* ]]; then
        if [[ ! "$artifact" =~ ^input:([a-z][a-z0-9-]{0,31})/([^/].*)$ ]]; then
            echo "Invalid Compose input reference." >&2
            exit 2
        fi
        input_dir="/stage-inputs/${BASH_REMATCH[1]}"
        input_file="$input_dir/${BASH_REMATCH[2]}"
        resolved=$(realpath "$input_file")
        if [[ "$resolved" != "$input_dir/"* || -L "$input_file" ]]; then
            echo "Compose input must be a regular file inside the selected step output." >&2
            exit 2
        fi
        if [[ "$input_file" == "$input_dir/sspks-bundle/compose.yaml" ]]; then
            local inputs="$input_dir/sspks-bundle/inputs"
            if [[ -d "$inputs" ]]; then
                [[ ! -L "$inputs" && ! -L "$input_dir/sspks-bundle" ]] || exit 2
                mkdir -p "$output"
                cp -R -- "$inputs" "$output/inputs"
            fi
            local archive="$input_dir/sspks-bundle/image.tar.gz"
            if [[ -e "$archive" ]]; then
                [[ -f "$archive" && ! -L "$archive" && ! -L "$input_dir/sspks-bundle" ]] || exit 2
                mkdir -p "$output"
                cp -- "$archive" "$output/image.tar.gz"
            fi
        fi
        artifact="$input_file"
    fi
    if [[ ! -f "$artifact" || -L "$artifact" ]]; then
        echo "The Compose artifact must be a regular file." >&2
        exit 1
    fi
}

# PATH also reaches subprocesses that never import exported Bash functions.
install_buildx_client() {
    local cli directory pnpm=0
    if [[ ${SPK_BUILDKIT_PNPM:-} == 1 && -f /sspks-buildkit-pnpm.py ]]; then pnpm=1; fi
    [[ -d /spk-cache-out || $pnpm == 1 ]] || return 0
    cli=$(type -P docker)
    [[ "$cli" == /* ]] || return 1
    directory=$(mktemp -d "${output%/*}/buildx-client.XXXXXXXX")
    printf '#!/bin/bash\nset -euo pipefail\nreadonly cli=%q pnpm=%s\n' "$cli" "$pnpm" > "$directory/docker"
    cat >> "$directory/docker" <<'CLIENT'
if [[ ${1:-} != buildx || ${2:-} != build ]]; then exec "$cli" "$@"; fi

use_project_cache() {
    [[ -d /spk-cache-out ]] || return 1
    local argument
    for argument in "$@"; do
        case "$argument" in
            --no-cache*|--cache-from*|--cache-to*) return 1 ;;
        esac
    done
    for ((slot=1; slot<=64; slot++)); do
        if mkdir "/spk-cache-out/$slot" 2>/dev/null; then return 0; fi
    done
    return 1
}

if use_project_cache "$@"; then
    options=(--cache-to "type=local,dest=/spk-cache-out/$slot,mode=max,ignore-error=true")
    if [[ -f "/spk-cache-in/$slot/index.json" ]]; then
        echo "Importing project layer cache (build $slot)." >&2
        options+=(--cache-from "type=local,src=/spk-cache-in/$slot")
    else
        echo "Starting new project layer cache (build $slot)." >&2
    fi
    shift 2
    set -- buildx build "${options[@]}" "$@"
fi
if [[ $pnpm == 1 ]]; then exec python3 -I /sspks-buildkit-pnpm.py "$cli" "$@"; fi
exec "$cli" "$@"
CLIENT
    chmod 700 "$directory/docker"
    export PATH="$directory:$PATH"
}

# The isolated builder may still be opening its socket. Never retry the project script.
wait_for_builder() {
    local attempt details
    for attempt in 1 2 3; do
        if details=$(docker buildx inspect --bootstrap "$BUILDX_BUILDER" 2>&1); then
            printf '%s\n' "$details"
            return 0
        fi
        printf '%s\n' "$details" >&2
        case "$details" in
            *"127.0.0.1:1234"*"connection refused"*|*"127.0.0.1:1234"*"connection reset by peer"*) ;;
            *) return 1 ;;
        esac
        if [[ $attempt == 3 ]]; then return 1; fi
        echo "Waiting for the isolated BuildKit endpoint ($attempt/2)." >&2
        sleep "$attempt"
    done
}

build_custom() {
    case "${SPK_STAGE_EXECUTOR:-shell}" in
        shell)
            /bin/bash -n /stage-command
            /bin/bash -e /stage-command
            ;;
        buildkit-shell)
            /bin/bash -n /stage-command
            export DOCKER_CONFIG=/tmp/spk-docker
            mkdir -m 700 "$DOCKER_CONFIG"
            if [[ -n ${https_proxy:-} ]]; then
                printf '{"proxies":{"default":{"httpProxy":"%s","httpsProxy":"%s","noProxy":"localhost,127.0.0.1"}}}\n' \
                    "$http_proxy" "$https_proxy" > "$DOCKER_CONFIG/config.json"
            fi
            docker buildx create --name spk-job --driver remote tcp://127.0.0.1:1234
            export BUILDX_BUILDER=spk-job
            wait_for_builder
            install_buildx_client
            /bin/bash -e /stage-command
            ;;
        python) python3 /stage-command ;;
        *) echo "Unknown custom script executor." >&2; exit 2 ;;
    esac
}

# Only automatic mounts carry the marker. Legacy archive layouts remain untouched.
automatic_cache() {
    [[ -n ${SPK_TOOLCHAIN_LOCK:-} && -f /dependency-cache/.sspks-auto-v1 && ! -L /dependency-cache/.sspks-auto-v1 ]] || return 0
    read -r automatic_tool < /dependency-cache/.sspks-auto-v1
    case "$automatic_tool" in
        npm|pnpm|yarn)
            export COREPACK_ENABLE_NETWORK=0
            if [[ "$automatic_tool" == yarn ]]; then
                printf '%s\n' 'yarn-offline-mirror "/dependency-cache/mirror"' > "$HOME/.yarnrc"
            fi
            ;;
        python|pip)
            export PIP_NO_INDEX=1 PIP_FIND_LINKS=/dependency-cache PIP_DISABLE_PIP_VERSION_CHECK=1
            ;;
        dotnet)
            export RestoreSources=/dependency-cache/nuget DOTNET_CLI_TELEMETRY_OPTOUT=1
            ;;
        go)
            export GOPROXY=file:///dependency-cache/go GOTOOLCHAIN=local GOVCS='*:off'
            export GOMODCACHE GOCACHE
            GOMODCACHE=$(mktemp -d /output/go-modules.XXXXXXXX)
            GOCACHE=$(mktemp -d /output/go-build.XXXXXXXX)
            ;;
        cargo)
            export CARGO_HOME
            CARGO_HOME=$(mktemp -d /output/cargo.XXXXXXXX)
            cat > "$CARGO_HOME/config.toml" <<'CARGO'
[net]
offline = true
[source.crates-io]
replace-with = "sspks"
[source.sspks]
directory = "/dependency-cache/vendor"
CARGO
            ;;
        gradle)
            export GRADLE_USER_HOME
            GRADLE_USER_HOME=$(mktemp -d /output/gradle.XXXXXXXX)
            mkdir "$GRADLE_USER_HOME/init.d"
            cat > "$GRADLE_USER_HOME/init.d/sspks.gradle" <<'GRADLE'
beforeSettings { settings ->
    settings.pluginManagement.repositories.maven { url = new URI("file:///dependency-cache/") }
    settings.dependencyResolutionManagement.repositories.maven { url = new URI("file:///dependency-cache/") }
}
settingsEvaluated { settings ->
    if (settings.dependencyResolutionManagement.repositoriesMode.get().name() == "PREFER_PROJECT") {
        allprojects {
            repositories.maven { url = new URI("file:///dependency-cache/") }
        }
    }
}
beforeProject { project ->
    project.buildscript.repositories.maven { url = new URI("file:///dependency-cache/") }
}
GRADLE
            ;;
    esac
}

# pnpm uses registry metadata for supply-chain checks. Serve only validated entries on
# container loopback, with Docker's network still set to none. No registry proxy or redirects.
install_locked_pnpm() (
    mirror=$(mktemp -d /output/pnpm.XXXXXXXX)
    node - "$mirror/port" <<'NODE' &
const fs = require('node:fs');
const http = require('node:http');
const root = '/dependency-cache';
const packages = JSON.parse(fs.readFileSync(root + '/registry.json', 'utf8'));
const archives = new Map();
const server = http.createServer((req, res) => {
    let path;
    try { path = decodeURIComponent(req.url); } catch { return res.writeHead(400).end(); }
    if (req.method !== 'GET') return res.writeHead(405).end();
    if (archives.has(path)) {
        const file = archives.get(path);
        res.writeHead(200, {'Content-Type': 'application/octet-stream', 'Content-Length': fs.statSync(file).size});
        return fs.createReadStream(file).pipe(res);
    }
    const key = path.slice(1);
    if (!Object.hasOwn(packages, key)) return res.writeHead(404).end();
    res.writeHead(200, {'Content-Type': 'application/json'}).end(JSON.stringify(packages[key]));
});
server.listen(0, '127.0.0.1', () => {
    const port = String(server.address().port);
    for (const pkg of Object.values(packages)) {
        for (const release of Object.values(pkg.versions)) {
            const path = release.dist.tarball;
            if (!path.startsWith('/') || path.includes('..')) throw Error('Invalid dependency path.');
            const file = root + '/registry' + path;
            if (fs.existsSync(file)) archives.set(path, file);
            release.dist.tarball = 'http://127.0.0.1:' + port + path;
        }
    }
    fs.writeFileSync(process.argv[2], port);
});
NODE
    server=$!
    trap 'kill "$server" 2>/dev/null || true; wait "$server" 2>/dev/null || true' EXIT
    for ((n=0; n<100; n++)); do
        if [[ -s "$mirror/port" ]]; then break; fi
        sleep 0.05
    done
    port=$(cat "$mirror/port")
    [[ "$port" =~ ^[0-9]+$ ]] || exit 2
    export npm_config_registry="http://127.0.0.1:$port/" pnpm_config_registry="http://127.0.0.1:$port/"
    pnpm install --frozen-lockfile --registry="$npm_config_registry" --store-dir "$mirror/store" --config.fetch-retries=0 "$@"
)

build_maven() {
    arguments=(--batch-mode --offline)
    if [[ -d /dependency-cache ]]; then
        prepare_cache
        arguments+=("-Dmaven.repo.local=$dependency_copy")
    fi
    mvn "${arguments[@]}" package
}

# Only an explicit request for the built-in action can select it. Existing scripts take precedence.
node_operation() {
    node_operation_mode=
    if [[ "$node_script" != sspks:package && "$node_script" != sspks:app ]]; then return; fi
    local mode
    mode=$(node - "$node_script" <<'NODE'
const pkg = JSON.parse(require('fs').readFileSync('package.json', 'utf8'));
const scripts = pkg.scripts || {};
if (Object.prototype.hasOwnProperty.call(scripts, process.argv[2])) process.exit(0);
if (process.argv[2] === 'sspks:package') console.log('package');
else {
    const targets = ['build','compile'].filter(name => typeof scripts[name] === 'string');
    if (targets.length !== 1 || !scripts.start) throw Error('Application needs one build target and a start script.');
    console.log(targets[0]);
}
NODE
    )
    if [[ -n "$mode" ]]; then
        if [[ "$artifact" != app || "${automatic_tool:-}" != "$template" ]]; then
            echo "Node runtime artifacts require an automatic toolchain and the app output." >&2
            exit 2
        fi
        node_operation_mode=$mode
    fi
}

node_app_entry() {
    node - <<'NODE'
const scripts = JSON.parse(require('node:fs').readFileSync('package.json', 'utf8')).scripts;
const nested = /^node --run ([\w:.-]+)$/.exec(scripts.start);
const start = nested ? scripts[nested[1]] : scripts.start;
const launch = /^node (?:--import=([\w@/-]+) )?((?:\.\/)?(?:[\w-][\w.-]*\/)*[\w-][\w.-]*\.[cm]?[jt]s)$/.exec(start);
if (!launch) throw Error('Expected a single static Node entry.');
console.log(launch[2], launch[1] || '');
NODE
}

# Never export the checkout wholesale. Copy only published paths or a declared server entry,
# its local imports and one compiled frontend. The resulting artifact contains no symlinks.
node_runtime() {
    local launch=
    if [[ "$node_operation_mode" != package ]]; then launch=$(node_app_entry); fi
    mkdir app
    node - "$launch" <<'NODE'
const fs = require('node:fs');
const path = require('node:path');
const pkg = JSON.parse(fs.readFileSync('package.json','utf8'));
const copied = new Set();
const sources = [];
function include(name, dependency=false) {
    name = path.normalize(name).replace(/\/$/, '');
    if (!name || name === '.' || path.isAbsolute(name) || name.split('/').includes('..'))
        throw Error('Invalid runtime path.');
    if (copied.has(name)) return;
    const blocked = /^\.|^(?:tests?|__tests__|coverage|fixtures?|secrets?|credentials)(?:\.|$)|\.(?:pem|key|pfx|p12|crt|env|map)$|\.(?:spec|test)\.[cm]?[jt]sx?$/i;
    if (name.split('/').some(part => blocked.test(part))) return;
    if (!dependency && ['app','node_modules'].includes(name.split('/')[0])) throw Error('Invalid source path.');
    const stat = fs.lstatSync(name);
    if (stat.isSymbolicLink() || fs.realpathSync(name) !== path.resolve(name)) throw Error('Runtime symlink refused.');
    copied.add(name);
    if (stat.isDirectory()) {
        for (const entry of fs.readdirSync(name)) include(path.join(name, entry), dependency);
        return;
    }
    if (!stat.isFile()) throw Error('Nonregular runtime file.');
    fs.mkdirSync(path.dirname('app/' + name), {recursive:true});
    fs.copyFileSync(name, 'app/' + name, fs.constants.COPYFILE_EXCL);
    if (!dependency && /\.[cm]?[jt]s$/.test(name)) sources.push(name);
}
include('package.json');
if (Array.isArray(pkg.files) && pkg.files.length) {
    for (const file of pkg.files) {
        if (!/^(?:\.\/)?[a-zA-Z0-9_][\w./-]*$/.test(file)) throw Error('Unsupported npm files pattern.');
        include(file);
    }
} else {
    const frontend = ['dist','build'].filter(name => fs.existsSync(name + '/index.html'));
    if (frontend.length !== 1) throw Error('One compiled frontend required.');
    include(frontend[0]);
    sources.length = 0;
    const server = path.dirname(process.argv[2].split(' ')[0]);
    include(server);
    for (const source of sources) {
        if (fs.statSync(source).size > 2*1024*1024) throw Error('Large source needs explicit npm files.');
        const text = fs.readFileSync(source,'utf8');
        for (const [, ref] of text.matchAll(/(?:require\(\s*|from\s+|import\(\s*)['"](\.{1,2}\/[-\w./]+)['"]/g)) {
            const relative = path.join(path.dirname(source), ref);
            const file = ['', '.ts', '.js', '.json', '/index.js'].map(ext => relative+ext).find(f=>fs.existsSync(f));
            if (file) include(file);
        }
        for (const [, asset] of text.matchAll(/['"]\.\/([\w/-]+\.(?:db|sqlite|sql))['"]/g))
            if (fs.existsSync(asset)) include(asset);
        // Include statically named migration directories and templated SQL filenames.
        for (const [, dir] of text.matchAll(/['"]\.\/([\w/-]+\/[\w-]+)['"]/g)) {
            if (fs.existsSync(dir) && fs.statSync(dir).isDirectory())
                for (const file of fs.readdirSync(dir))
                    if (/\.(?:[cm]?[jt]s|sql)$/.test(file)) include(path.join(dir, file));
        }
        for (const [, dir, prefix] of text.matchAll(/\x60\.\/([\w/-]+)\/([\w-]*)\$\{\w+\}\.sql\x60/g)) {
            if (fs.existsSync(dir) && fs.statSync(dir).isDirectory())
                for (const file of fs.readdirSync(dir))
                    if (file.startsWith(prefix) && file.endsWith('.sql')) include(path.join(dir, file));
        }
    }
}
if (fs.existsSync('node_modules')) include('node_modules', true);
NODE
    check_node_runtime "$launch"
}

# Resolve only against the final artifact. Never import project code or start a service.
check_node_runtime() (
    cd app
    unset NODE_OPTIONS NODE_PATH
    node --input-type=module - "$node_operation_mode" "$1" <<'NODE'
import fs from 'node:fs';
import path from 'node:path';
import {execFileSync} from 'node:child_process';
import {createRequire} from 'node:module';
import {fileURLToPath} from 'node:url';
const resolve = createRequire(import.meta.url).resolve;
const pkg = JSON.parse(fs.readFileSync('package.json', 'utf8'));
const [entry, preload] = process.argv[3].split(' ');
const files = new Set();
const regular = name => fs.statSync(name, {throwIfNoEntry:false})?.isFile();
function verify(name, label, main=false) {
    if (typeof name !== 'string' || !name || path.isAbsolute(name) || name.split('/').includes('..'))
        throw Error('Invalid ' + label);
    const file = path.resolve(name);
    const resolved = main ? resolve(file) : file;
    if (!resolved.startsWith(process.cwd() + '/') || !regular(resolved))
        throw Error('Missing ' + label + ' in runtime artifact.');
    if (!files.has(resolved)) {
        execFileSync(process.execPath, ['--check', resolved], {stdio:['ignore','ignore','inherit']});
        files.add(resolved);
    }
}
if (process.argv[2] === 'package') verify(pkg.main ?? 'index.js', 'package main', true);
else verify(entry, 'application entry');
for (const bin of typeof pkg.bin === 'string' ? [pkg.bin] : Object.values(pkg.bin || {}))
    verify(bin, 'CLI entry');

const deps = new Set(Object.keys(pkg.dependencies || {}));
if (preload) deps.add(preload);
function available(name, ref) {
    const base = path.resolve('node_modules', name) + '/';
    const local = file => file.startsWith(base) && regular(file);
    try { if (local(resolve(ref))) return true; } catch {}
    try { return local(fileURLToPath(import.meta.resolve(ref))); } catch { return false; }
}
// A dependency can expose subpaths only. Check actual static references, not guessed exports.
const subpaths = new Map();
for (const name of deps) {
    if (!/^(?:@[\w.-]+\/)?[\w-][\w.-]*$/.test(name) || !regular('node_modules/' + name + '/package.json'))
        throw Error('Missing production dependency: ' + name);
    if (!available(name, name)) subpaths.set(name, new Set());
}
function references(dir) {
    for (const item of fs.readdirSync(dir, {withFileTypes:true})) {
        if (item.name === 'node_modules') continue;
        const file = path.join(dir, item.name);
        if (item.isDirectory()) { references(file); continue; }
        if (!/\.[cm]?[jt]s$/.test(file) || fs.statSync(file).size > 2*1024*1024) continue;
        const text = fs.readFileSync(file,'utf8');
        for (const [, ref, name] of text.matchAll(/(?:require\(\s*|from\s+|import(?:\(\s*|\s+))['"](((?:@[\w.-]+\/)?[\w.-]+)\/[\w./-]+)['"]/g))
            subpaths.get(name)?.add(ref);
    }
}
if (subpaths.size) references('.');
for (const [name, refs] of subpaths)
    if (!refs.size || name === preload || [...refs].some(ref => !available(name, ref)))
        throw Error('Cannot resolve production dependency in runtime artifact: ' + name);
console.log('Verified Node runtime entries:', files.size, 'production dependencies:', deps.size);
NODE
)

build_npm() {
    arguments=(--offline)
    if [[ -d /dependency-cache ]]; then
        prepare_cache
        arguments+=(--cache "$dependency_copy")
    fi
    node_operation
    if [[ ${node_operation_mode:-} == package ]]; then
        local projected="$dependency_copy/npm-runtime"
        (cd "$projected" && npm ci "${arguments[@]}" --omit=dev --ignore-scripts --no-bin-links)
        if [[ -d "$projected/node_modules" ]]; then
            [[ ! -e node_modules && ! -L node_modules ]] || exit 2
            mv "$projected/node_modules" .
        fi
        node_runtime
    else
        npm ci "${arguments[@]}"
        npm run "${node_operation_mode:-$node_script}"
        if [[ -n ${node_operation_mode:-} ]]; then
            npm prune --omit=dev --ignore-scripts "${arguments[@]}"
            node_runtime
        fi
    fi
}

build_pnpm() {
    if [[ ${automatic_tool:-} == pnpm ]]; then
        node_operation
        install_locked_pnpm
        pnpm run "${node_operation_mode:-$node_script}"
        if [[ -n ${node_operation_mode:-} ]]; then
            local production
            production=$(mktemp -d /output/production.XXXXXXXX)
            cp package.json pnpm-lock.yaml "$production/"
            (cd "$production" && install_locked_pnpm --prod --ignore-scripts --config.node-linker=hoisted)
            mv node_modules "$production/development"
            mv "$production/node_modules" .
            node_runtime
        fi
        return
    fi
    arguments=(--offline --frozen-lockfile)
    if [[ -d /dependency-cache ]]; then
        prepare_cache
        arguments+=(--store-dir "$dependency_copy")
    fi
    pnpm install "${arguments[@]}"
    pnpm run "$node_script"
}

check_python_wheels() (
    wheel_check_dir=$(mktemp -d /tmp/sspks-wheel-check.XXXXXXXX)
    trap 'rm -rf -- "$wheel_check_dir"' EXIT
    unset PIP_FIND_LINKS
    echo "Checking Python runtime dependencies from output wheels only."
    python3 -IB -m pip --isolated --disable-pip-version-check --no-cache-dir install \
        --no-index --no-deps --only-binary=:all: --ignore-installed --no-compile \
        --target "$wheel_check_dir/runtime" "$PWD/$artifact"/*.whl

    # Older pip has no --python. Expose its code without its distribution metadata or
    # the image's site-packages. -S also prevents loading .pth files from the output.
    cd "$wheel_check_dir"
    ln -s "$(python3 -IB -c 'import pip; print(pip.__path__[0])')" pip
    python3 -IBS - --isolated --disable-pip-version-check check <<'PY'
import os
import runpy
import sys
sys.path.extend([os.getcwd(), os.path.abspath("runtime")])
runpy.run_module("pip", run_name="__main__")
PY
)

build_python() {
    if [[ ${automatic_tool:-} == python && -f /dependency-cache/.sspks-python.sha256 ]]; then
        # pip bootstraps the declared backend from the verified local wheelhouse only.
        export PIP_CONFIG_FILE=/dev/null PIP_ONLY_BINARY=:all:
        python3 -IB -m pip wheel --no-index --find-links /dependency-cache --wheel-dir "$artifact" .
        check_python_wheels
        return
    fi
    arguments=(--no-index --no-build-isolation)
    if [[ -d /dependency-cache ]]; then
        arguments+=(--find-links /dependency-cache)
    fi
    python3 -m pip wheel "${arguments[@]}" --wheel-dir "$artifact" .
}

# Only reuse the selected Node installation's own headers when all three version fields agree.
# Never consult the checkout or override explicit toolchain settings.
use_node_headers() {
    [[ -z ${npm_config_nodedir:-} && -z ${npm_package_config_node_gyp_nodedir:-} ]] || return 0
    local prefix
    if prefix=$(node - <<'NODE'
const path = require("node:path");
const fs = require("node:fs");
const prefix = path.dirname(path.dirname(process.execPath));
const header = path.join(prefix, "include/node/node_version.h");
if (!path.isAbsolute(prefix) || !fs.existsSync(header)) process.exit(1);
const text = fs.readFileSync(header, "utf8");
const fields = [...text.matchAll(/^#define\s+NODE_(MAJOR|MINOR|PATCH)_VERSION\s+([0-9]+)\s*$/gm)];
const values = Object.fromEntries(fields.map(([, k, v]) => [k, v]));
if (fields.length !== 3 || [values.MAJOR,values.MINOR,values.PATCH].join(".") !== process.versions.node) process.exit(1);
process.stdout.write(prefix);
NODE
    ); then
        export npm_config_nodedir="$prefix" npm_package_config_node_gyp_nodedir="$prefix"
        echo "Using matching Node.js headers from the selected toolchain." >&2
    fi
}

automatic_cache
if [[ "$template" == npm || "$template" == pnpm ]]; then use_node_headers; fi
case "$template" in
    compose)
        build_compose
        ;;
    custom)
        build_custom
        ;;
    maven)
        build_maven
        ;;
    npm)
        build_npm
        ;;
    pnpm)
        build_pnpm
        ;;
    python)
        build_python
        ;;
    *)
        echo "Unknown application build template: $template" >&2
        exit 2
        ;;
esac

if [[ ! -f "$artifact" && ! -d "$artifact" ]]; then
    echo "The configured build artifact was not produced: $artifact" >&2
    exit 1
fi

mkdir -p "$output"
cp -R -- "$artifact" "$output/"
