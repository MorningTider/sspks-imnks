# Shared by the macOS and systemd release builders. Keep the source layout intact.
stage_worker() {
    local source=$1 target=$2 file
    # Check production sources before either distribution can be emitted.
    python3 -B "$source/../deploy/tests/test_worker_generic.py" -q
    worker_files=(runtime.list)
    cp "$source/runtime.list" "$target/"
    while IFS= read -r file; do
        [[ "$file" =~ ^(sspks/([a-z_]+/)?)?[a-zA-Z0-9_-]+\.(py|sh|json|png|cjs)$ ]] || return 1
        [[ -f "$source/$file" && ! -L "$source/$file" ]] || { echo "Missing Worker file: $file" >&2; return 1; }
        if [[ "$file" == */* ]]; then mkdir -p "$target/${file%/*}"; fi
        cp "$source/$file" "$target/$file"
        worker_files+=("$file")
    done < "$source/runtime.list"
}
