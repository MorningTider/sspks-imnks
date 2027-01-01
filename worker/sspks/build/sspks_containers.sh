# 统一检查镜像、隔离参数和子进程退出码，所有资源由宿主入口回收。
check_buildkit() {
    local image=${SPK_BUILDKIT_IMAGE:-} network=${SPK_BUILDKIT_NETWORK:-none}
    local proxy=${SPK_BUILDKIT_PROXY:-} memory=${SPK_BUILDKIT_MEMORY_GIB:-2}
    local client_memory=${SPK_BUILDKIT_CLIENT_MEMORY_GIB:-1}
    local config=${SPK_BUILDKIT_CONFIG:-}
    if [[ ! ${SPK_BUILDKIT_SNAPSHOTTER:-native} =~ ^(native|overlayfs|auto)$ ]]; then
        echo "SPK_BUILDKIT_SNAPSHOTTER must be native, overlayfs or auto." >&2
        return 1
    fi
    if [[ -n $config && ( $config != /* || $config == *,* || ! -f $config || ! -r $config ) ]]; then
        echo "SPK_BUILDKIT_CONFIG requires a readable absolute path without commas." >&2
        return 1
    fi
    if [[ ! $image =~ ^([a-z0-9][a-z0-9./:_-]*@)?sha256:[0-9a-f]{64}$ ||
          ! $memory =~ ^([1-9]|[1-5][0-9]|6[0-4])$ ||
          $(docker image inspect --format '{{.Config.User}} {{.Os}}/{{.Architecture}}' "$image") != "1000:1000 $target_platform" ]]; then
        echo "BuildKit requires a local digest-pinned $target_platform rootless image (UID/GID 1000) and 1–64 GiB." >&2
        return 1
    fi
    if [[ ! $client_memory =~ ^([1-9]|1[0-6])$ ]]; then
        echo "SPK_BUILDKIT_CLIENT_MEMORY_GIB must be between 1 and 16." >&2
        return 1
    fi
    if [[ $network == none && -z $proxy ]]; then
        return 0
    fi
    local format='{{.Driver}} {{.Internal}} {{.EnableIPv6}} {{if eq (index .Options "com.docker.network.bridge.gateway_mode_ipv4") "isolated"}}isolated{{else}}{{index .Options "com.docker.network.bridge.inhibit_ipv4"}}{{end}}'
    local network_settings
    network_settings=$(docker network inspect --format "$format" "$network") || return 1
    if [[ ! $network =~ ^[a-zA-Z0-9][a-zA-Z0-9_.-]+$ ||
          ! $proxy =~ ^http://[a-zA-Z0-9][a-zA-Z0-9.-]*:[0-9]{1,5}$ ||
          ( $network_settings != "bridge true false isolated" && $network_settings != "bridge true false true" ) ]]; then
        echo "BuildKit egress requires an internal isolated IPv4 bridge and its allowlisting HTTP proxy." >&2
        return 1
    fi
}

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

verify_step_image() {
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
}

prepare_limits() {
    worker_labels=()
    if [[ -n ${SPK_WORKER_CONTAINER_SCOPE:-} ]]; then
        if [[ ! $SPK_WORKER_CONTAINER_SCOPE =~ ^[0-9a-f]{24}$ ]]; then
            echo "Invalid worker container ownership label." >&2
            exit 2
        fi
        worker_labels=(--label "com.morningtider.sspks.worker=$SPK_WORKER_CONTAINER_SCOPE")
        local project=${SPK_WORKER_PROJECT_ID:-} task=${SPK_WORKER_TASK_ID:-}
        if [[ -n $project ]]; then
            [[ $project =~ ^[0-9a-f-]{36}$ ]] || exit 2
            worker_labels+=(--label "com.morningtider.sspks.project=$project")
        fi
        if [[ -n $task ]]; then
            [[ $task =~ ^[0-9a-f-]{36}$ ]] || exit 2
            worker_labels+=(--label "com.morningtider.sspks.task=$task")
        fi
    fi

    network=none
    builder_cpus=${SPK_BUILDKIT_CPUS:-2}
    builder_pids=${SPK_BUILDKIT_PIDS:-512}
    container_pids=${SPK_CONTAINER_PIDS:-128}
    if [[ ! $builder_cpus =~ ^[12]$ || ! $builder_pids =~ ^[1-9][0-9]{1,2}$ || ! $container_pids =~ ^[1-9][0-9]{1,2}$ ]] ||
       (( builder_pids < 16 || builder_pids > 512 || container_pids < 16 || container_pids > 128 )); then
        echo "Invalid container resource budget." >&2
        exit 1
    fi
    local cpu=${SPK_STEP_CPU_PERCENT:-100} memory_mib=${SPK_STEP_MEMORY_MIB:-1024}
    tmp_mib=${SPK_STEP_TMP_MIB:-256}
    local file_mib=${SPK_STEP_FILE_MIB:-512}
    if [[ ! $cpu =~ ^[1-9][0-9]{1,2}$ || ! $memory_mib =~ ^[1-9][0-9]{1,3}$ ||
          ! $tmp_mib =~ ^[1-9][0-9]{0,2}$ || ! $file_mib =~ ^[1-9][0-9]{0,2}$ ]] ||
       (( cpu > 100 || memory_mib < 64 || memory_mib > 1024 || tmp_mib < 8 || tmp_mib > 256 || file_mib > 512 )); then
        echo "Invalid step budget." >&2
        exit 2
    fi
    client_cpus=1
    if ((cpu < 100)); then client_cpus="0.$cpu"; fi
    file_limit=$((file_mib * 1048576))
    client_memory="${memory_mib}m"
}

# 使用实际挂载做预检。只对 Docker 明确拒绝创建的请求重试，绝不重放 start。
checked_create() {
    local attempt status reason code result message
    for attempt in 1 2 3; do
        if result=$(docker create "$@" 2>"$job/create-error"); then
            printf '%s\n' "$result"
            return 0
        else
            status=$?
        fi
        message=$(<"$job/create-error")
        case "$message" in
            *"bind source path does not exist"*)
                code=45; reason="Docker cannot see the bind source. Check the Worker temporary directory and Docker file sharing." ;;
            *"Cannot connect to the Docker daemon"*|*"dial unix "*"connect: connection refused"*)
                code=46; reason="Docker daemon is unavailable before container creation." ;;
            *"no space left on device"*|*"disk quota exceeded"*)
                code=47; reason="Docker storage capacity or quota exhausted." ;;
            *)
                cat "$job/create-error" >&2
                return "$status" ;;
        esac
        printf 'Container preflight %s/3: %s\n' "$attempt" "$reason" >&2
        if [[ $code == 47 || $attempt == 3 ]]; then
            # 创建结果写在宿主工作区，项目容器无法写入。不能仅凭日志文字或退出码推断可重试。
            if [[ -n ${SPK_WORKER_IMAGE_EVIDENCE:-} ]]; then
                (set -o noclobber; printf '%s\n' "$code" > "$SPK_WORKER_IMAGE_EVIDENCE.preflight") || return 1
            fi
            return "$code"
        fi
        sleep "0.$((attempt * 3))"
    done
}

start_builder() {
    template_options+=(--env "SPK_SOURCE_COMMIT=$commit" --env "SPK_SOURCE_REF=${SPK_WORKER_SOURCE_REF:-}")
    if [[ -n ${SPK_WORKER_PNPM_INPUT:-} ]]; then
        local mirror
        mirror=$(resolve_worker_path "$SPK_WORKER_PNPM_INPUT")
        if [[ ! -d "$mirror" || "$mirror" != "$(resolve_worker_path "$checkout")/"* || ! -f "$mirror/runner.cjs" ]]; then
            echo "Invalid verified pnpm input." >&2
            exit 2
        fi
        template_options+=(--mount "type=bind,src=$mirror,dst=/sspks-pnpm,readonly"
                          --mount "type=bind,src=$script_dir/sspks/build/sspks_buildkit_pnpm.py,dst=/sspks-buildkit-pnpm.py,readonly"
                          --env SPK_BUILDKIT_PNPM=1)
    fi
    if [[ -n ${SPK_LAYER_EXPORT:-} ]]; then
        template_options+=(--mount "type=bind,src=$SPK_LAYER_EXPORT,dst=/spk-cache-out")
        if [[ -n ${SPK_LAYER_IMPORT:-} ]]; then
            template_options+=(--mount "type=bind,src=$SPK_LAYER_IMPORT,dst=/spk-cache-in,readonly")
        fi
    fi
    proxy_options=()
    if [[ -n ${SPK_BUILDKIT_PROXY:-} ]]; then
        proxy_options=(--env "http_proxy=$SPK_BUILDKIT_PROXY" --env "https_proxy=$SPK_BUILDKIT_PROXY"
                       --env "HTTP_PROXY=$SPK_BUILDKIT_PROXY" --env "HTTPS_PROXY=$SPK_BUILDKIT_PROXY"
                       --env "NO_PROXY=localhost,127.0.0.1" --env "no_proxy=localhost,127.0.0.1")
        template_options+=("${proxy_options[@]}")
    fi
    builder_mounts=()
    if [[ "$container_user" == 0:0 ]]; then
        # The outer rootless engine maps IDs 0..65536. Keep its UID/GID 0 outside the inner mapping.
        printf 'user:1:999\nuser:1001:64536\n' > "$job/buildkit-subids"
        chmod 644 "$job/buildkit-subids"
        builder_mounts=(--mount "type=bind,src=$job/buildkit-subids,dst=/etc/subuid,readonly"
                        --mount "type=bind,src=$job/buildkit-subids,dst=/etc/subgid,readonly")
    fi
    builder_args=()
    if [[ -n ${SPK_BUILDKIT_CONFIG:-} ]]; then
        builder_mounts+=(--mount "type=bind,src=$SPK_BUILDKIT_CONFIG,dst=/etc/buildkit/worker.toml,readonly")
        builder_args+=(--config /etc/buildkit/worker.toml)
    fi
    memory="${SPK_BUILDKIT_MEMORY_GIB:-2}g"
    if [[ -z ${SPK_STEP_MEMORY_MIB:-} ]]; then client_memory="${SPK_BUILDKIT_CLIENT_MEMORY_GIB:-1}g"; fi
    snapshotter=${SPK_BUILDKIT_SNAPSHOTTER:-native}
    builder=$(checked_create --pull never --platform "$target_platform" --user 1000:1000 \
        --label com.morningtider.sspks.role=builder \
        ${worker_labels[@]+"${worker_labels[@]}"} ${proxy_options[@]+"${proxy_options[@]}"} \
        ${builder_mounts[@]+"${builder_mounts[@]}"} \
        --network "${SPK_BUILDKIT_NETWORK:-none}" --memory "$memory" --memory-swap "$memory" \
        --cpus "$builder_cpus" --pids-limit "$builder_pids" --log-driver local --log-opt max-size=1m --log-opt max-file=1 --log-opt compress=false \
        --security-opt seccomp=unconfined --security-opt apparmor=unconfined \
        "$SPK_BUILDKIT_IMAGE" --addr tcp://127.0.0.1:1234 --oci-worker-snapshotter="$snapshotter" \
        --oci-worker-no-process-sandbox ${builder_args[@]+"${builder_args[@]}"})
    docker start "$builder" >/dev/null
    network="container:$builder"
    echo "Starting isolated BuildKit ($SPK_BUILDKIT_IMAGE, $memory, $snapshotter snapshotter, client $client_memory)." >&2
}

create_step_container() {
    if [[ -n ${SPK_WORKER_PACKAGE_VERSION:-} ]]; then
        template_options+=(--env "SPK_PACKAGE_VERSION=$SPK_WORKER_PACKAGE_VERSION")
    fi
    if [[ -n ${SPK_WORKER_RESOURCES:-} ]]; then
        local resources
        resources=$(resolve_worker_path "$SPK_WORKER_RESOURCES")
        if [[ ! -d "$resources" || ! "${resources##*/}" =~ ^stage-[0-9]+-resources$ ||
              "${resources%/*}" != "$(resolve_worker_path "$checkout")" ]]; then
            echo "Invalid resource input path." >&2
            exit 2
        fi
        template_options+=(--mount "type=bind,src=$resources,dst=/sspks-resources,readonly"
                           --env "SPK_RESOURCES=/sspks-resources")
    fi
    if [[ -n ${SPK_WORKER_RELEASE_ASSETS:-} ]]; then
        local manifest
        manifest=$(resolve_worker_path "$SPK_WORKER_RELEASE_ASSETS")
        if [[ ! -f "$manifest" || "$manifest" != "$(resolve_worker_path "$checkout")/sspks-release-assets.json" ]]; then
            echo "Invalid release manifest path." >&2
            exit 2
        fi
        template_options+=(--mount "type=bind,src=$manifest,dst=/sspks-release-assets.json,readonly"
                           --env "SPK_RELEASE_ASSETS=/sspks-release-assets.json")
    fi
    container=$(checked_create \
        --label com.morningtider.sspks.role=step \
        ${worker_labels[@]+"${worker_labels[@]}"} \
        --pull never \
        --env "SPK_WORKER_TARGET_PLATFORM=$target_platform" \
        --platform "$target_platform" \
        --network "$network" \
        --read-only \
        --cap-drop ALL \
        --security-opt no-new-privileges \
        --user "$container_user" \
        --cpus "$client_cpus" \
        --memory "$client_memory" \
        --memory-swap "$client_memory" \
        --pids-limit "$container_pids" \
        --ulimit "fsize=$file_limit:$file_limit" \
        --log-driver local --log-opt max-size=1m --log-opt max-file=1 --log-opt compress=false \
        --tmpfs "/tmp:rw,nosuid,nodev,size=${tmp_mib}m" \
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
}

record_termination() {
    [[ -n ${SPK_WORKER_IMAGE_EVIDENCE:-} ]] || return 0
    (set -o noclobber; printf '%s\n' "$1" > "$SPK_WORKER_IMAGE_EVIDENCE.termination") || :
}

run_step_container() {
    build_seconds=${SPK_WORKER_BUILD_SECONDS:-900}
    if [[ ! $build_seconds =~ ^[1-9][0-9]{0,3}$ ]] || (( build_seconds > 3600 )); then
        echo "Invalid build timeout." >&2
        exit 1
    fi
    # 从启动时读取输出，保留超时或取消前已产生的日志。
    docker start --attach "$container" >&2 &
    attached=$!
    deadline=$((SECONDS + build_seconds))
    while kill -0 "$attached" 2>/dev/null; do
        if (( SECONDS >= deadline )); then
            record_termination process-timeout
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
        local state
        state=$(docker inspect --format '{{.State.Status}} {{.State.OOMKilled}}' "$container" 2>/dev/null) || state=
        case "$state" in
            "exited true"|"dead true")
                record_termination container-oom
                echo "Docker reports that the build container was killed for excess memory use." >&2 ;;
            "paused false"|"dead false"|"restarting false") echo "Unexpected build container state: ${state%% *}." >&2 ;;
        esac
        if [[ -n ${builder:-} ]]; then
            state=$(docker inspect --format '{{.State.Status}} {{.State.OOMKilled}}' "$builder" 2>/dev/null) || state=
            case "$state" in
                "exited true"|"dead true") record_termination builder-oom ;;
            esac
        fi
        echo "Build container failed: $result (docker start: $attach_status)." >&2
        exit 1
    fi
}
