#!/usr/bin/env bash
set -euo pipefail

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
target_platform=linux/amd64

inspect_build_image() {
    local reference=$1 details configuration platform
    local format='{{.Id}} {{.Os}}/{{.Architecture}}'
    details=$(docker image inspect --format "$format" "$reference") || return 1
    read -r configuration platform <<< "$details"
    if [[ "$platform" != "$target_platform" ]]; then
        details=$(docker image inspect --platform "$target_platform" --format "$format" "$reference" 2>/dev/null) ||
            return 1
        read -r configuration platform <<< "$details"
    fi
    [[ "$configuration" =~ ^sha256:[0-9a-f]{64}$ && "$platform" == "$target_platform" ]] || return 1
    printf '%s %s\n' "$configuration" "$platform"
}

if ! image_details=$(inspect_build_image "$image"); then
    echo "Cannot verify the local $target_platform variant of the pinned build image." >&2
    exit 43
fi
if [[ "$image" == sha256:* && "${image_details%% *}" != "$image" ]]; then
    echo "A bare image ID must match the build image configuration digest." >&2
    exit 43
fi
container_user="$(id -u):$(id -g)"
security_options=$(docker info --format '{{json .SecurityOptions}}')
if [[ "$security_options" == *'"name=rootless"'* ]]; then
    # 无根 Docker 将容器的 UID 0 映射到宿主 Worker 账号。
    container_user=0:0
fi

job=$(mktemp -d "${TMPDIR:-/tmp}/sspks-job.XXXXXXXX")
job=$(realpath "$job")
container=
attached=
cleanup() {
    if [[ -n "$attached" ]]; then
        kill "$attached" 2>/dev/null || true
        wait "$attached" 2>/dev/null || true
    fi
    if [[ -n "$container" ]]; then
        docker rm -f "$container" >/dev/null 2>&1 || true
    fi
    rm -rf -- "$job"
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

mkdir "$job/source" "$job/output"
if [[ "$empty_source" != 1 ]]; then
    git -C "$checkout" archive "${archive_options[@]}" "$source_object" | tar -xf - -C "$job/source"
fi
source_mount="type=bind,src=$job/source,dst=/source,readonly"
template_options=()
container_directory=/source
entrypoint=/bin/sh
build_command=(/source/.spk/build.sh /output/package.spk)
if [[ $# -ge 9 ]]; then
    if [[ -n "$recipe_digest_file" ]]; then
        echo "Platform templates require a pipeline revision for provenance." >&2
        exit 2
    fi
    script_dir=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)
    working_directory=$(realpath "$job/source/$7")
    if [[ ! -d "$working_directory" ||
        ( "$working_directory" != "$job/source" && "$working_directory" != "$job/source/"* ) ]]; then
        echo "The build directory must be within the source checkout." >&2
        exit 2
    fi
    mkdir "$job/output/payload"
    source_mount="type=bind,src=$job/source,dst=/source"
    template_options=(--env HOME=/tmp --mount "type=bind,src=$script_dir/build-application.sh,dst=/build-application.sh,readonly")
    case "$6" in
        npm|pnpm)
            if [[ -n "${SPK_WORKER_NODE_SCRIPT:-}" ]]; then
                template_options+=(--env "SPK_STAGE_NODE_SCRIPT=$SPK_WORKER_NODE_SCRIPT")
            fi
            ;;
        maven|python|compose) ;;
        custom)
            test -f "${SPK_WORKER_STAGE_COMMAND:?Missing stage command}"
            template_options+=(
                --env "SPK_STAGE_EXECUTOR=${SPK_WORKER_STAGE_EXECUTOR:-shell}"
                --mount "type=bind,src=$SPK_WORKER_STAGE_COMMAND,dst=/stage-command,readonly"
            )
            if [[ ${SPK_WORKER_TEST_ONLY:-} == 1 ]]; then
                template_options+=(--env SPK_STAGE_TEST_ONLY=1)
            fi
            ;;
        *) echo "Unknown application build template." >&2; exit 2 ;;
    esac
    if [[ -n ${SPK_WORKER_VALUES_INPUT:-} ]]; then
        values_input=$(realpath "$SPK_WORKER_VALUES_INPUT")
        if [[ ${SPK_WORKER_TEST_ONLY:-} != 1 || ! -f "$values_input" ||
              "$values_input" != "$(realpath "$checkout")/"* ]]; then
            echo "Script values input must be within the current attempt." >&2
            exit 2
        fi
        template_options+=(
            --env SPK_INPUTS=/workflow-values.json
            --mount "type=bind,src=$values_input,dst=/workflow-values.json,readonly"
        )
    fi
    if [[ -n ${SPK_WORKER_SCRIPT_OUTPUT_DIRECTORY:-} ]]; then
        output_directory=$(realpath "$SPK_WORKER_SCRIPT_OUTPUT_DIRECTORY")
        if [[ ${SPK_WORKER_TEST_ONLY:-} != 1 || ! -d "$output_directory" ||
              "$output_directory" != "$(realpath "$checkout")/"* ]]; then
            echo "Script output directory must be within the current attempt." >&2
            exit 2
        fi
        template_options+=(
            --env SPK_OUTPUT=/script-output/file
            --env SPK_OUTPUTS=/script-output/values.json
            --mount "type=bind,src=$output_directory,dst=/script-output"
        )
    fi
    if [[ -n ${SPK_WORKER_STAGE_INPUT:-} ]]; then
        test -d "$SPK_WORKER_STAGE_INPUT"
        template_options+=(--env SPK_STAGE_INPUT=/stage-input --mount "type=bind,src=$SPK_WORKER_STAGE_INPUT,dst=/stage-input,readonly")
    fi
    inputs=("$@")
    for ((index = 9; index < ${#inputs[@]}; index += 2)); do
        key=${inputs[index]}
        directory=${inputs[index + 1]}
        if [[ ! "$key" =~ ^[a-z][a-z0-9-]{0,31}$ || ! -d "$directory" ]]; then
            echo "Invalid pipeline input mount." >&2
            exit 2
        fi
        template_options+=(--mount "type=bind,src=$directory,dst=/stage-inputs/$key,readonly")
    done
    if [[ -n ${SPK_WORKER_STAGE_DEPENDENCIES:-} ]]; then
        cache_directory=$(realpath "$SPK_WORKER_STAGE_DEPENDENCIES")
        if [[ ! -d "$cache_directory" || "$cache_directory" != "$(realpath "$checkout")/"* ]]; then
            echo "The verified dependency archive must be staged within the current attempt." >&2
            exit 2
        fi
        template_options+=(--mount "type=bind,src=$cache_directory,dst=/dependency-cache,readonly")
    elif [[ -n ${SPK_WORKER_DEPENDENCY_ROOT:-} ]]; then
        cache_root=$(realpath "$SPK_WORKER_DEPENDENCY_ROOT")
        cache_directory="$cache_root/${image##*sha256:}/$6"
        if [[ -e "$cache_directory" ]]; then
            cache_directory=$(realpath "$cache_directory")
            if [[ ! -d "$cache_directory" || "$cache_directory" != "$cache_root/"* ]]; then
                echo "Dependency cache must be a directory inside the configured root." >&2
                exit 2
            fi
            template_options+=(--mount "type=bind,src=$cache_directory,dst=/dependency-cache,readonly")
        fi
    fi
    container_directory="/source${working_directory#"$job/source"}"
    entrypoint=/bin/bash
    build_command=(/build-application.sh "$6" "$8" /output/payload)
else
    if [[ ! -f "$job/source/.spk/build.sh" || -L "$job/source/.spk" || -L "$job/source/.spk/build.sh" ]]; then
        echo "The selected commit must provide .spk/build.sh." >&2
        exit 2
    fi
    if [[ -n "$recipe_digest_file" ]]; then
        recipe_checksum=$(sha256sum "$job/source/.spk/build.sh")
    fi
fi

worker_labels=()
if [[ -n ${SPK_WORKER_CONTAINER_SCOPE:-} ]]; then
    if [[ ! $SPK_WORKER_CONTAINER_SCOPE =~ ^[0-9a-f]{24}$ ]]; then
        echo "Invalid worker container ownership label." >&2
        exit 2
    fi
    worker_labels=(--label "com.morningtider.sspks.worker=$SPK_WORKER_CONTAINER_SCOPE")
fi

container=$(docker create \
    ${worker_labels[@]+"${worker_labels[@]}"} \
    --pull never \
    --platform "$target_platform" \
    --network none \
    --read-only \
    --cap-drop ALL \
    --security-opt no-new-privileges \
    --user "$container_user" \
    --cpus 1 \
    --memory 1g \
    --memory-swap 1g \
    --pids-limit 128 \
    --ulimit fsize=536870912:536870912 \
    --log-driver local --log-opt max-size=1m --log-opt max-file=1 --log-opt compress=false \
    --tmpfs /tmp:rw,nosuid,nodev,size=256m \
    --mount "$source_mount" \
    ${template_options[@]+"${template_options[@]}"} \
    --mount "type=bind,src=$job/output,dst=/output" \
    --workdir "$container_directory" \
    --entrypoint "$entrypoint" \
    "$image" "${build_command[@]}")

if [[ -n ${SPK_WORKER_IMAGE_EVIDENCE:-} ]]; then
    actual_image=$(docker inspect --format '{{.Image}}' "$container")
    if [[ ! $actual_image =~ ^sha256:[0-9a-f]{64}$ ]] ||
        ! actual_details=$(inspect_build_image "$actual_image"); then
        echo "Cannot verify the $target_platform image of the created container." >&2
        exit 43
    fi
    read -r actual_image actual_platform <<< "$actual_details"
    if [[ "$actual_details" != "$image_details" ]]; then
        echo "The created container image differs from the pinned build image." >&2
        exit 43
    fi
    (set -o noclobber; printf '%s\n%s\n' "$actual_image" "$actual_platform" > "$SPK_WORKER_IMAGE_EVIDENCE")
    printf 'Build container image: %s (%s); requested: %s\n' "$actual_image" "$actual_platform" "$image" >&2
fi

build_seconds=${SPK_WORKER_BUILD_SECONDS:-900}
if [[ ! $build_seconds =~ ^[1-9][0-9]{0,2}$ ]] || (( build_seconds > 900 )); then
    echo "Invalid build timeout." >&2
    exit 1
fi
# 从启动时读取输出，保留超时或取消前已产生的日志。
docker start --attach "$container" >&2 &
attached=$!
deadline=$((SECONDS + build_seconds))
while kill -0 "$attached" 2>/dev/null; do
    if (( SECONDS >= deadline )); then
        echo "Build container exceeded $build_seconds seconds." >&2
        exit 1
    fi
    sleep 1
done
attach_status=0
wait "$attached" || attach_status=$?
attached=
result=$(docker inspect --format '{{.State.Running}} {{.State.ExitCode}}' "$container")
if [[ "$result" != 'false 0' || $attach_status -ne 0 ]]; then
    echo "Build container failed: $result (docker start: $attach_status)." >&2
    exit 1
fi

if [[ ${SPK_WORKER_TEST_ONLY:-} == 1 ]]; then
    exit 0
fi

artifact="$job/output/package.spk"
if [[ $# -ge 9 ]]; then
    if [[ -L "$job/output/payload" ]]; then
        echo "The build output directory must not be a symlink." >&2
        exit 1
    fi
    if [[ ${SPK_WORKER_PAYLOAD_ONLY:-} == 1 ]]; then
        artifact="$job/application-payload.tar"
        tar -cf "$artifact" -C "$job/output/payload" .
    else
        artifact="$job/platform-package.spk"
        python3 "$script_dir/package-spk.py" "$job/output/payload" "$9" "$artifact" || exit 42
    fi
fi
if [[ ! -f "$artifact" || -L "$artifact" || ! -s "$artifact" ]]; then
    echo "The build must produce a regular, nonempty artifact." >&2
    exit 1
fi

# 硬链接以原子方式拒绝覆盖，暂存文件与目标位于同一文件系统。
pending=$(mktemp "${destination}.part.XXXXXXXX")
trap 'rm -f -- "$pending"; cleanup' EXIT
cat "$artifact" > "$pending"
ln -- "$pending" "$destination"

if [[ -n "$recipe_digest_file" ]]; then
    printf '%s\n' "${recipe_checksum%% *}" >"$recipe_digest_file"
fi
