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
            docker buildx inspect --bootstrap "$BUILDX_BUILDER"
            /bin/bash -e /stage-command
            ;;
        python) python3 /stage-command ;;
        *) echo "Unknown custom script executor." >&2; exit 2 ;;
    esac
}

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
    arguments=(--offline --frozen-lockfile)
    if [[ -d /dependency-cache ]]; then
        prepare_cache
        arguments+=(--store-dir "$dependency_copy")
    fi
    pnpm install "${arguments[@]}"
    pnpm run "$node_script"
}

build_python() {
    arguments=(--no-index --no-build-isolation)
    if [[ -d /dependency-cache ]]; then
        arguments+=(--find-links /dependency-cache)
    fi
    python3 -m pip wheel "${arguments[@]}" --wheel-dir "$artifact" .
}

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
