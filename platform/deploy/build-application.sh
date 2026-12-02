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
case "$artifact" in
    ""|/*|..|../*|*/../*|*/..)
        echo "The artifact path must be relative to the project directory." >&2
        exit 2
        ;;
esac

case "$template" in
    maven)
        mvn --batch-mode package
        ;;
    npm)
        npm ci
        npm run build
        ;;
    pnpm)
        pnpm install --frozen-lockfile
        pnpm run build
        ;;
    python)
        python3 -m pip wheel --no-build-isolation --wheel-dir "$artifact" .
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
