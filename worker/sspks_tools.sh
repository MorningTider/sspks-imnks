#!/usr/bin/env bash
# Probe the actual client container before any project script runs.
set -euo pipefail
work=$PWD
cd /tmp
IFS=';' read -r -a tools <<< "$SPK_TOOLCHAIN_LOCK"
if [[ ${SPK_SCRIPT_TOOLS:-} == 1 ]]; then
    # Keep the approved script's environment and archive layout unchanged.
    unset SPK_TOOLCHAIN_LOCK SPK_SCRIPT_TOOLS
else
    export COREPACK_ENABLE_NETWORK=0 GOTOOLCHAIN=local
fi
if [[ -n ${SPK_TOOLCHAIN_LOCK:-} && -f /sspks-manager.tgz ]]; then
    directory=$(mktemp -d /output/tools.XXXXXXXX)
    tar -xzf /sspks-manager.tgz --no-same-owner --no-same-permissions --strip-components=1 -C "$directory"
    mkdir "$directory/commands"
    case ";$SPK_TOOLCHAIN_LOCK;" in
        *';pnpm='*)
            program=pnpm
            entry=bin/pnpm.cjs
            if [[ ${SPK_MANAGER_NATIVE:-} == 1 ]]; then entry=pnpm; fi
            ;;
        *';yarn='*) program=yarn; entry=bin/yarn.js ;;
        *';npm='*) program=npm; entry=bin/npm-cli.js ;;
        *) exit 2 ;;
    esac
    ln -s "$directory/$entry" "$directory/commands/$program"
    chmod +x "$directory/$entry"
    export PATH="$directory/commands:$PATH"
fi

probe() {
    case "$1" in
        node|npm|pnpm|yarn|cargo|git|bash|docker) "$1" --version ;;
        buildx) docker buildx version ;;
        python) python3 --version ;;
        jdk) javac -version ;;
        maven) mvn -B -v ;;
        gradle) gradle --offline --version ;;
        go) go version ;;
        rust) rustc --version ;;
        *) exit 2 ;;
    esac
}

for pair in "${tools[@]:1}"; do
    name=${pair%=*}
    expected=${pair#*=}
    if ! result=$(probe "$name" 2>&1); then
        echo "Missing or unusable locked tool: $name $expected. ${result:0:250}" >&2
        exit 2
    fi
    if [[ "$name" == gradle ]]; then result=$(grep '^Gradle ' <<< "$result"); fi
    if [[ "$name" == maven ]]; then result=$(grep 'Apache Maven ' <<< "$result" | sed -E 's/\x1B\[[0-9;]*m//g'); fi
    if [[ ! "$result" =~ ([0-9]+(\.[0-9]+)+) ]]; then
        echo "Could not verify version of $name." >&2
        exit 2
    fi
    actual=${BASH_REMATCH[1]}
    if [[ "$name" == jdk && "$actual" == 1.8.* ]]; then actual=${actual#1.}; fi
    if [[ "$actual" != "$expected" && "$actual" != "$expected".* ]]; then
        echo "Tool version mismatch: $name $actual, expected $expected." >&2
        exit 2
    fi
    echo "Verified $name $actual"
done
cd "$work"
exec /bin/bash /build-application.sh "$@"
