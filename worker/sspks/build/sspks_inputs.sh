# 仅从宿主入口加载，创建源码树和本次步骤的挂载参数。
# 不依赖宿主机安装 GNU coreutils。与 Worker 共用解释器，解析所有符号链接。
resolve_worker_path() {
    "${SPK_HOST_PYTHON:-python3}" -I -c 'import pathlib, sys; print(pathlib.Path(sys.argv[1]).resolve(strict=True))' "$1"
}

prepare_step_inputs() {
    mkdir "$job/source" "$job/output"
    buildkit_step=false
    if [[ ${6:-} == custom && ${SPK_WORKER_STAGE_EXECUTOR:-} == buildkit-shell ]]; then
        buildkit_step=true
        check_buildkit
        if [[ "$empty_source" == 1 || -n ${SPK_WORKER_VERIFIED_TREE:-} ]]; then
            echo "BuildKit source steps require a Git checkout of the exact commit; only a source tree is available." >&2
            exit 2
        fi
        # Export only this commit and its tree, never the Worker's Git config, credentials or other refs.
        git init -q --template= "$job/source"
        git -C "$job/source" -c protocol.file.allow=always fetch --depth=1 --no-tags "file://$(resolve_worker_path "$checkout")" "$commit"
        git -C "$job/source" -c advice.detachedHead=false checkout --quiet --detach "$commit"
    elif [[ "$empty_source" != 1 ]]; then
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
        working_directory=$(resolve_worker_path "$job/source/$7")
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
                if grep -Eq '/sspks-(native|compose)\.py' "$SPK_WORKER_STAGE_COMMAND"; then
                    template_options+=(--mount "type=bind,src=$script_dir/sspks/packaging/sspks_recipe.py,dst=/sspks_recipe.py,readonly")
                fi
                if grep -Fq '/sspks-native.py' "$SPK_WORKER_STAGE_COMMAND"; then
                    template_options+=(--mount "type=bind,src=$script_dir/sspks/packaging/sspks_native.py,dst=/sspks-native.py,readonly")
                fi
                if grep -Fq '/sspks-compose.py' "$SPK_WORKER_STAGE_COMMAND"; then
                    template_options+=(--mount "type=bind,src=$script_dir/sspks/packaging/sspks_compose.py,dst=/sspks-compose.py,readonly"
                                       --env "SPK_PROJECT_SCOPE=${SPK_PROJECT_SCOPE:-}")
                fi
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
            values_input=$(resolve_worker_path "$SPK_WORKER_VALUES_INPUT")
            if [[ ${SPK_WORKER_TEST_ONLY:-} != 1 || ! -f "$values_input" ||
                  "$values_input" != "$(resolve_worker_path "$checkout")/"* ]]; then
                echo "Script values input must be within the current attempt." >&2
                exit 2
            fi
            template_options+=(
                --env SPK_INPUTS=/workflow-values.json
                --mount "type=bind,src=$values_input,dst=/workflow-values.json,readonly"
            )
        fi
        if [[ -n ${SPK_WORKER_SCRIPT_OUTPUT_DIRECTORY:-} ]]; then
            output_directory=$(resolve_worker_path "$SPK_WORKER_SCRIPT_OUTPUT_DIRECTORY")
            if [[ ${SPK_WORKER_TEST_ONLY:-} != 1 || ! -d "$output_directory" ||
                  "$output_directory" != "$(resolve_worker_path "$checkout")/"* ]]; then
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
            cache_directory=$(resolve_worker_path "$SPK_WORKER_STAGE_DEPENDENCIES")
            if [[ ! -d "$cache_directory" || "$cache_directory" != "$(resolve_worker_path "$checkout")/"* ]]; then
                echo "The verified dependency archive must be staged within the current attempt." >&2
                exit 2
            fi
            template_options+=(--mount "type=bind,src=$cache_directory,dst=/dependency-cache,readonly")
        elif [[ -n ${SPK_WORKER_DEPENDENCY_ROOT:-} ]]; then
            cache_root=$(resolve_worker_path "$SPK_WORKER_DEPENDENCY_ROOT")
            cache_directory="$cache_root/${image##*sha256:}/$6"
            if [[ -e "$cache_directory" ]]; then
                cache_directory=$(resolve_worker_path "$cache_directory")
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
        if [[ -n ${SPK_WORKER_TOOLCHAIN:-} ]]; then
            template_options+=(--env "SPK_TOOLCHAIN_LOCK=$SPK_WORKER_TOOLCHAIN"
                              --mount "type=bind,src=$script_dir/sspks/build/sspks_tools.sh,dst=/sspks-tools.sh,readonly")
            if [[ ${SPK_WORKER_SCRIPT_TOOLS:-} == 1 ]]; then
                template_options+=(--env SPK_SCRIPT_TOOLS=1)
                if [[ -n ${SPK_WORKER_PROBE:-} ]]; then
                    template_options+=(--env "SPK_MANAGED_PROBE=$SPK_WORKER_PROBE")
                fi
            fi
            if [[ -n ${SPK_WORKER_MANAGER:-} ]]; then
                manager=$(resolve_worker_path "$SPK_WORKER_MANAGER")
                [[ -f "$manager" && "$manager" == "$(resolve_worker_path "$checkout")/"* ]] || exit 2
                template_options+=(--env "SPK_MANAGER_NATIVE=${SPK_WORKER_MANAGER_NATIVE:-0}" --mount "type=bind,src=$manager,dst=/sspks-manager.tgz,readonly")
            fi
            build_command=(/sspks-tools.sh "$6" "$8" /output/payload)
        fi
    else
        if [[ ! -f "$job/source/.spk/build.sh" || -L "$job/source/.spk" || -L "$job/source/.spk/build.sh" ]]; then
            echo "The selected commit must provide .spk/build.sh." >&2
            exit 2
        fi
        if [[ -n "$recipe_digest_file" ]]; then
            recipe_checksum=$("${SPK_HOST_PYTHON:-python3}" -I -c '
import hashlib, sys
with open(sys.argv[1], "rb") as source:
    digest = hashlib.sha256()
    for block in iter(lambda: source.read(1024 * 1024), b""):
        digest.update(block)
    print(digest.hexdigest())
' "$job/source/.spk/build.sh")
        fi
    fi
}
