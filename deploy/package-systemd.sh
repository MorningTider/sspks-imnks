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
    git -C "$repo_dir" archive "$revision" server web worker deploy | tar -xf - -C "$workspace/source"
    source_dir="$workspace/source"
    mvn -f "$source_dir/server/pom.xml" package
    (
        cd "$source_dir/web"
        npm ci
        npm run build
    )
fi

jars=("$source_dir"/server/target/spk-platform-*.jar)
[[ ${#jars[@]} == 1 && -s "${jars[0]}" ]]
cp "${jars[0]}" "$release_dir/platform.jar"
worker_files=(build-worker.py sspks_core.py sspks_resources.py sspks_downloads.py sspks_pool.py sspks_monitor.py sspks_git_acquire.py sspks_git_batches.py sspks_git_cache.py sspks_package.py sspks_upgrade.py sspks_upgrade_rehearsal.py sspks_upgrade_contract.py sspks_database.py sspks_compose.py sspks_native.py sspks_recipe.py sspks_dependencies.py sspks_steps.py sspks_toolchain.py sspks_script_tools.py sspks_auto_dependencies.py sspks_maven.py sspks_tools.sh sspks_transport.py sspks_sources.py sspks_workspace.py sspks_images.py sspks_inputs.sh sspks_containers.sh sspks_outputs.sh build-spk.sh build-application.sh package-spk.py)
worker_files+=(sspks_app_probe.py sspks_probe_{steps,http,pg}.py)
worker_files+=(sspks_acceptance.py sspks_accept_discovery.py sspks_accept_openapi.py sspks_accept_plan.py sspks_accept_runtime.py sspks_accept_sandbox.py sspks_accept_services.py acceptance-extensions.json)
worker_assets=(default-package-icon-64.png default-package-icon-256.png)
deployment_files=(
    upgrade-systemd.sh
    sspks-platform.service
    sspks-build-worker.service
    sspks-build-worker.timer
    sspks-worker-pool.conf
    sspks_backup.py
    sspks_agent.py
    sspks_recovery.py
    sspks_test_plan.py
    verify_dsm_menu.mjs
    channel-device-mtls.conf
    channel-gateway-mtls.conf
    sspks-backup.service
    sspks-backup.timer
    nginx-public-source.conf
    nginx-platform-https.conf
    nginx-legacy-source.conf
    nginx-acceptance-source.conf
    verify-dsm-source.py
    import-legacy.py
)
for file in "${worker_files[@]}" "${worker_assets[@]}"; do
    cp "$source_dir/worker/$file" "$release_dir/"
done
for file in "${deployment_files[@]}"; do
    cp "$source_dir/deploy/$file" "$release_dir/"
done
COPYFILE_DISABLE=1 tar --no-xattrs -czf "$release_dir/web.tar.gz" -C "$source_dir/web/dist" .
printf '%s\n' "$revision" > "$release_dir/revision"

cp "$source_dir/server/src/main/resources/device/"{inventory,paths}.sh "$source_dir/server/src/main/resources/acceptance/execute.py" "$release_dir/"
cp "$source_dir/server/src/main/resources/upgrade-contracts.json" "$source_dir/deploy/bookorbit/"{verify_schema_upgrade,native_probe}.py "$release_dir/"
release_files=(platform.jar web.tar.gz revision inventory.sh paths.sh execute.py upgrade-contracts.json verify_schema_upgrade.py native_probe.py "${worker_files[@]}" "${worker_assets[@]}" "${deployment_files[@]}")
archive="sspks-systemd-${revision:0:12}${suffix}.tar.gz"
(
    cd "$release_dir"
    python3 -B sspks_upgrade_contract.py --check-runtime
    shasum -a 256 "${release_files[@]}" > SHA256SUMS
    shasum -a 256 -c SHA256SUMS
    COPYFILE_DISABLE=1 tar --no-xattrs -czf "$workspace/$archive" "${release_files[@]}" SHA256SUMS
)
cp "$workspace/$archive" "$output_dir/$archive"
printf '%s\n' "$output_dir/$archive"
