#!/usr/bin/env bash
set -euo pipefail

script_dir=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)
source "$script_dir/sspks/build/sspks_inputs.sh"
source "$script_dir/sspks/build/sspks_containers.sh"
source "$script_dir/sspks/build/sspks_outputs.sh"
target_platform=${SPK_WORKER_TARGET_PLATFORM:-linux/amd64}
if [[ "$target_platform" != linux/amd64 && "$target_platform" != linux/arm64 ]]; then
    echo "Unsupported Worker target platform." >&2
    exit 2
fi

if [[ "$target_platform" == linux/arm64 && ! $(uname -m) =~ ^(aarch64|arm64)$ ]]; then
    echo "An ARM64 Worker target requires an ARM64 host." >&2
    exit 2
fi

if [[ $# == 1 && $1 == --check-runtime ]]; then
    exit 0
fi

if [[ $# == 1 && $1 == --check-buildkit ]]; then
    check_buildkit
    exit
fi

if [[ $# -ne 4 && $# -ne 5 ]] && (( $# < 9 || ($# - 9) % 2 != 0 )); then
    echo "Usage: build-spk.sh CHECKOUT COMMIT_SHA IMAGE_DIGEST_OR_ID OUTPUT_SPK [RECIPE_DIGEST_FILE [TEMPLATE WORK_DIRECTORY ARTIFACT_PATH DSM_METADATA_DIRECTORY [INPUT_STEP INPUT_DIRECTORY]...]]" >&2
    exit 2
fi

if [[ $(id -u) -eq 0 ]]; then
    echo "Run builds under the dedicated non-root worker account." >&2
    exit 2
fi

checkout=$1
commit=$2
image=$3
destination=$4
recipe_digest_file=${5:-}

if [[ ! $commit =~ ^[0-9a-f]{40}$ ]] ||
    [[ ! $image =~ ^[a-z0-9][a-z0-9./:_-]*@sha256:[0-9a-f]{64}$ && ! $image =~ ^sha256:[0-9a-f]{64}$ ]]; then
    echo "Use a full Git commit SHA and a digest-pinned image." >&2
    exit 2
fi

if [[ -e "$destination" || -L "$destination" ]]; then
    echo "The output must be a new file." >&2
    exit 2
fi

empty_source=${SPK_WORKER_EMPTY_SOURCE:-0}
source_object=$commit
archive_options=(--format=tar)
if [[ "$empty_source" == 1 ]]; then
    if [[ $# -lt 9 || "$commit" != 0000000000000000000000000000000000000000 ]] ||
        { [[ ${SPK_WORKER_WORKSPACE_PIPELINE:-} == 1 ]] && [[ ${SPK_WORKER_PAYLOAD_ONLY:-} != 1 ]]; } ||
        { [[ ${SPK_WORKER_WORKSPACE_PIPELINE:-} != 1 ]] && [[ "$6" != custom || ${SPK_WORKER_TEST_ONLY:-} != 1 || "$7" != . ]]; }; then
        echo "Independent workspaces require a configured build step or a root-level script." >&2
        exit 2
    fi
elif [[ -n ${SPK_WORKER_VERIFIED_TREE:-} ]]; then
    source_object=$SPK_WORKER_VERIFIED_TREE
    if [[ ! $source_object =~ ^[0-9a-f]{40}$ ]] ||
        [[ $(git -C "$checkout" cat-file -t "$source_object") != tree ]]; then
        echo "The verified source tree is missing." >&2
        exit 2
    fi
    archive_options+=("--mtime=${SPK_WORKER_VERIFIED_MTIME:?Missing fixed source timestamp}")
else
    git -C "$checkout" cat-file -e "$commit^{commit}"
fi

verify_step_image
job=$(mktemp -d "${TMPDIR:-/tmp}/sspks-job.XXXXXXXX")
job=$(resolve_worker_path "$job")
container=
builder=
attached=
cleanup() {
    if [[ -n "$container" ]]; then
        docker rm -f "$container" >/dev/null 2>&1 || true
    fi
    if [[ -n "$builder" ]]; then
        docker rm -fv "$builder" >/dev/null 2>&1 || true
    fi
    if [[ -n "$attached" ]]; then
        kill "$attached" 2>/dev/null || true
        wait "$attached" 2>/dev/null || true
    fi
    rm -rf -- "$job"
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

prepare_step_inputs "$@"
prepare_limits
if $buildkit_step; then
    start_builder
fi
create_step_container
run_step_container
if [[ ${SPK_WORKER_TEST_ONLY:-} != 1 ]]; then
    export_step_output "$@"
fi
