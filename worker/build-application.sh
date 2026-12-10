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

case "$template" in
    compose)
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
            artifact="$input_file"
        fi
        if [[ ! -f "$artifact" || -L "$artifact" ]]; then
            echo "The Compose artifact must be a regular file." >&2
            exit 1
        fi
        ;;
    custom)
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
                docker buildx inspect --bootstrap "$BUILDX_BUILDER"
                /bin/bash -e /stage-command
                ;;
            python) python3 /stage-command ;;
            *) echo "Unknown custom script executor." >&2; exit 2 ;;
        esac
        ;;
    maven)
        arguments=(--batch-mode --offline)
        if [[ -d /dependency-cache ]]; then
            prepare_cache
            arguments+=("-Dmaven.repo.local=$dependency_copy")
        fi
        mvn "${arguments[@]}" package
        ;;
    npm)
        arguments=(--offline)
        if [[ -d /dependency-cache ]]; then
            prepare_cache
            arguments+=(--cache "$dependency_copy")
        fi
        npm ci "${arguments[@]}"
        npm run "$node_script"
        ;;
    pnpm)
        arguments=(--offline --frozen-lockfile)
        if [[ -d /dependency-cache ]]; then
            prepare_cache
            arguments+=(--store-dir "$dependency_copy")
        fi
        pnpm install "${arguments[@]}"
        pnpm run "$node_script"
        ;;
    python)
        arguments=(--no-index --no-build-isolation)
        if [[ -d /dependency-cache ]]; then
            arguments+=(--find-links /dependency-cache)
        fi
        python3 -m pip wheel "${arguments[@]}" --wheel-dir "$artifact" .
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
