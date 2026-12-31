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

# Explicit buildx cache flags always take precedence over platform defaults.
docker() {
    local argument slot
    local -a options
    if [[ ${1:-} != buildx || ${2:-} != build || ! -d /spk-cache-out ]]; then
        command docker "$@"
        return
    fi
    for argument in "$@"; do
        case "$argument" in
            --no-cache*|--cache-from*|--cache-to*) command docker "$@"; return ;;
        esac
    done
    shift 2
    slot=1
    while ! mkdir "/spk-cache-out/$slot" 2>/dev/null; do
        if ((slot >= 64)); then command docker buildx build "$@"; return; fi
        slot=$((slot+1))
    done
    options=(--cache-to "type=local,dest=/spk-cache-out/$slot,mode=max,ignore-error=true")
    if [[ -f "/spk-cache-in/$slot/index.json" ]]; then
        echo "Importing project layer cache (build $slot)." >&2
        options+=(--cache-from "type=local,src=/spk-cache-in/$slot")
    else
        echo "Starting new project layer cache (build $slot)." >&2
    fi
    command docker buildx build "${options[@]}" "$@"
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
            if [[ -d /spk-cache-out ]]; then export -f docker; fi
            wait_for_builder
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
            archives.set(path, root + '/registry' + path);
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
    pnpm install --frozen-lockfile --registry="$npm_config_registry" --store-dir "$mirror/store" --config.fetch-retries=0
)

build_maven() {
    arguments=(--batch-mode --offline)
    if [[ -d /dependency-cache ]]; then
        prepare_cache
        arguments+=("-Dmaven.repo.local=$dependency_copy")
    fi
    mvn "${arguments[@]}" package
}

build_npm() {
    arguments=(--offline)
    if [[ -d /dependency-cache ]]; then
        prepare_cache
        arguments+=(--cache "$dependency_copy")
    fi
    npm ci "${arguments[@]}"
    npm run "$node_script"
}

build_pnpm() {
    if [[ ${automatic_tool:-} == pnpm ]]; then
        install_locked_pnpm
        pnpm run "$node_script"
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

build_python() {
    arguments=(--no-index)
    if [[ ${automatic_tool:-} == python && -f /dependency-cache/.sspks-python.sha256 ]]; then
        # pip bootstraps the declared backend from the verified local wheelhouse only.
        export PIP_CONFIG_FILE=/dev/null PIP_ONLY_BINARY=:all:
    else
        arguments+=(--no-build-isolation)
    fi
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
