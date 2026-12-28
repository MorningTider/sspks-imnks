#!/usr/bin/env bash
set -euo pipefail

if [[ $# -ne 1 ]]; then
    echo "Usage: bash package-systemd.sh /path/to/output-directory" >&2
    exit 2
fi

mkdir -p "$1"
output_dir=$(cd "$1" && pwd)
repo_dir=$(git -C "$(dirname "${BASH_SOURCE[0]}")" rev-parse --show-toplevel)
revision=$(git -C "$repo_dir" rev-parse HEAD)
workspace=$(mktemp -d)
trap 'rm -rf "$workspace"' EXIT
mkdir "$workspace/source" "$workspace/release"
release_dir="$workspace/release"
suffix=
if [[ ${SSPKS_STAGE_WORKTREE:-0} == 1 ]]; then
    # 与 macOS 暂存方式一致。复用本次已验证的工作区产物，不将未提交内容标记为正式提交。
    source_dir="$repo_dir"
    suffix="-worktree"
    [[ -s "$source_dir/web/dist/index.html" ]]
else
    git -C "$repo_dir" archive "$revision" server web worker deploy compose.yaml | tar -xf - -C "$workspace/source"
    source_dir="$workspace/source"
    mvn -f "$source_dir/server/pom.xml" package
    (
        cd "$source_dir/web"
        npm ci
        npm run build
    )
fi

python3 -B "$source_dir/deploy/common/check-release.py" --artifacts
jars=("$source_dir"/server/target/spk-platform-*.jar)
[[ ${#jars[@]} == 1 && -s "${jars[0]}" ]]
cp "${jars[0]}" "$release_dir/platform.jar"
source "$source_dir/deploy/common/stage-worker.sh"
stage_worker "$source_dir/worker" "$release_dir"
deployment_paths=(
    systemd/upgrade-systemd.sh
    systemd/sspks-platform.service
    systemd/sspks-build-worker.service
    systemd/sspks-build-worker.timer
    systemd/sspks-worker-pool.conf
    tools/sspks_backup.py
    tools/sspks_agent.py
    tools/sspks_recovery.py
    tools/sspks_test_plan.py
    tools/verify_dsm_menu.mjs
    nginx/channel-device-mtls.conf
    nginx/channel-gateway-mtls.conf
    systemd/sspks-backup.service
    systemd/sspks-backup.timer
    nginx/nginx-public-source.conf
    nginx/nginx-platform-https.conf
    nginx/nginx-legacy-source.conf
    nginx/nginx-acceptance-source.conf
    tools/verify-dsm-source.py
    tools/import-legacy.py
)
deployment_files=()
for file in "${deployment_paths[@]}"; do
    deployment_files+=("${file##*/}")
    cp "$source_dir/deploy/$file" "$release_dir/"
done
COPYFILE_DISABLE=1 tar --no-xattrs -czf "$release_dir/web.tar.gz" -C "$source_dir/web/dist" .
printf '%s\n' "$revision" > "$release_dir/revision"

cp "$source_dir/server/src/main/resources/device/"{inventory,paths}.sh "$source_dir/server/src/main/resources/acceptance/execute.py" "$release_dir/"
release_files=(platform.jar web.tar.gz revision inventory.sh paths.sh execute.py "${worker_files[@]}" "${deployment_files[@]}")
archive="sspks-systemd-${revision:0:12}${suffix}.tar.gz"
(
    cd "$release_dir"
    python3 -IB sspks_upgrade_contract.py --check-runtime
    shasum -a 256 "${release_files[@]}" > SHA256SUMS
    shasum -a 256 -c SHA256SUMS
    COPYFILE_DISABLE=1 tar --no-xattrs -czf "$workspace/$archive" "${release_files[@]}" SHA256SUMS
)
cp "$workspace/$archive" "$output_dir/$archive"
printf '%s\n' "$output_dir/$archive"
