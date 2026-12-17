# 从宿主输出区校验并交付单个制品，禁止覆盖已有文件。
export_step_output() {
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
            "${SPK_HOST_PYTHON:-python3}" "$script_dir/package-spk.py" "$job/output/payload" "$9" "$artifact" || exit 42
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
}
