#!/usr/bin/env bash
# Apply a trusted platform release to an existing systemd installation.
set -euo pipefail

if [[ $# -ne 1 || ! -f "$1" ]]; then
    echo "Usage: $0 /path/to/sspks-platform-release.tar.gz" >&2
    exit 2
fi

release_archive=$(realpath "$1")
platform_port=${SERVER_PORT:-${PORT:-8090}}
health_attempts=${SPK_RELEASE_HEALTH_ATTEMPTS:-30}
[[ $health_attempts =~ ^[1-9][0-9]{0,3}$ ]] && (( health_attempts <= 1800 )) || exit 2
[[ $platform_port =~ ^[1-9][0-9]{0,4}$ ]] && (( platform_port <= 65535 )) || exit 2
base_url="http://127.0.0.1:$platform_port"
install_dir=/opt/sspks-platform
platform_unit=sspks-platform.service
worker_unit=sspks-build-worker.service
timer_unit=sspks-build-worker.timer

cd "$install_dir"
install_dir=$(pwd -P)
test -f platform.jar
test -d web
exec 9>.upgrade.lock
flock -n 9

umask 077
rollback_dir=$(mktemp -d "$install_dir/release.XXXXXX")
incoming="$rollback_dir/incoming"
worker_files=(build-worker.py build-spk.sh)
worker_assets=(default-package-icon-64.png default-package-icon-256.png)
worker_update=false
mkdir "$incoming"
tar --no-same-owner -xzf "$release_archive" -C "$incoming"
required_files=(platform.jar web.tar.gz revision)
packaged_worker=false
if [[ -f "$incoming/runtime.list" || -e "$incoming/sspks" ]]; then
    packaged_worker=true
    worker_update=true
    worker_files=(runtime.list build-worker.py build-spk.sh build-application.sh package-spk.py sspks_acceptance.py sspks_upgrade_contract.py)
    test -s "$incoming/runtime.list"
    test -d "$incoming/sspks"
    test ! -L "$incoming/sspks"
    while IFS= read -r file; do
        [[ "$file" == sspks/* ]] || continue
        [[ "$file" =~ ^sspks/([A-Za-z_]+/)?[a-zA-Z0-9_-]+\.(py|sh|json|png)$ ]]
        required_files+=("$file")
    done < "$incoming/runtime.list"
    required_files+=("${worker_files[@]}")
else
    # 旧发行包只有平铺文件，没有运行清单。

    if [[ -e "$incoming/build-application.sh" || -e "$incoming/package-spk.py" ]]; then
        worker_files+=(build-application.sh package-spk.py)
    fi
    if [[ -e "$incoming/default-package-icon-64.png" || -e "$incoming/default-package-icon-256.png" ]]; then
        worker_files=(build-worker.py build-spk.sh build-application.sh package-spk.py "${worker_assets[@]}")
    fi
    if [[ -f "$incoming/build-worker.py" ]] && grep -q '^from sspks_core import' "$incoming/build-worker.py"; then
        worker_files+=(sspks_core.py sspks_package.py sspks_dependencies.py sspks_steps.py sspks_transport.py sspks_sources.py sspks_workspace.py sspks_images.py)
    fi
    if [[ -f "$incoming/sspks_database.py" ]]; then
        worker_files+=(sspks_database.py)
    fi
    if [[ -f "$incoming/sspks_upgrade.py" ]]; then
        worker_files+=(sspks_upgrade.py)
    fi
    if [[ -f "$incoming/sspks_package.py" ]] && grep -q 'sspks_upgrade_contract' "$incoming/sspks_package.py"; then
        worker_files+=(sspks_upgrade_contract.py upgrade-contracts.json verify_schema_upgrade.py native_probe.py)
    fi
    if [[ -f "$incoming/sspks_upgrade_contract.py" ]] && grep -q 'sspks_app_probe' "$incoming/sspks_upgrade_contract.py"; then
        if grep -q 'ACCEPTANCE_FILES' "$incoming/sspks_upgrade_contract.py"; then
            worker_files+=(sspks_acceptance.py sspks_accept_discovery.py sspks_accept_plan.py sspks_accept_runtime.py sspks_accept_sandbox.py sspks_accept_services.py acceptance-extensions.json)
        fi
        if grep -q 'sspks_accept_openapi.py' "$incoming/sspks_upgrade_contract.py"; then
            worker_files+=(sspks_accept_openapi.py)
        fi
        if grep -q 'sspks_app_probe.MODULES' "$incoming/sspks_upgrade_contract.py"; then
            worker_files+=(sspks_app_probe.py sspks_probe_{steps,http,pg}.py)
        else
            worker_files+=(sspks_app_probe.py)
            for probe in "$incoming"/sspks_probe_*.py; do
                [[ -f "$probe" ]] && worker_files+=("${probe##*/}")
            done
        fi
    fi
    if [[ -f "$incoming/sspks_package.py" ]] && grep -q 'sspks_upgrade_rehearsal' "$incoming/sspks_package.py"; then
        worker_files+=(sspks_upgrade_rehearsal.py)
    fi
    if [[ -f "$incoming/sspks_recipe.py" ]]; then
        worker_files+=(sspks_recipe.py)
    fi
    if [[ -f "$incoming/sspks_native.py" ]]; then
        worker_files+=(sspks_native.py)
    fi
    if [[ -f "$incoming/sspks_compose.py" ]]; then
        worker_files+=(sspks_compose.py)
    fi
    if [[ -f "$incoming/build-worker.py" ]] && grep -q 'sspks_monitor' "$incoming/build-worker.py"; then
        worker_files+=(sspks_monitor.py)
    fi
    if [[ -f "$incoming/build-worker.py" ]] && grep -q 'sspks_resources' "$incoming/build-worker.py"; then
        worker_files+=(sspks_resources.py sspks_downloads.py sspks_pool.py sspks_git_acquire.py sspks_git_batches.py sspks_git_cache.py)
    fi
    if [[ -f "$incoming/build-worker.py" ]] && grep -q 'sspks_toolchain' "$incoming/build-worker.py"; then
        worker_files+=(sspks_toolchain.py sspks_auto_dependencies.py sspks_maven.py sspks_tools.sh)
    fi
    if [[ -f "$incoming/sspks_toolchain.py" ]] && grep -q 'sspks_script_tools' "$incoming/sspks_toolchain.py"; then
        worker_files+=(sspks_script_tools.py)
    fi
    if [[ -f "$incoming/build-spk.sh" ]] && grep -q 'sspks_inputs.sh' "$incoming/build-spk.sh"; then
        worker_files+=(sspks_inputs.sh sspks_containers.sh sspks_outputs.sh)
    fi
    if [[ -e "$incoming/build-worker.py" || -e "$incoming/build-spk.sh" || ${#worker_files[@]} -gt 2 ]]; then
        required_files+=("${worker_files[@]}")
        worker_update=true
    fi
fi
# 备份脚本按当前 JAR 的管道协议提交密文，与其他运行文件一并校验和回退。
runtime_files=()
if [[ "$worker_update" == true ]]; then
    runtime_files+=("${worker_files[@]}")
fi
if [[ -f "$incoming/sspks_recovery.py" ]]; then
    required_files+=(sspks_recovery.py)
    runtime_files+=(sspks_recovery.py)
fi
if [[ -f "$incoming/sspks_backup.py" ]]; then
    required_files+=(sspks_backup.py)
    runtime_files+=(sspks_backup.py)
fi
(
    cd "$incoming"
    for file in "${required_files[@]}"; do
        test -f "$file"
        test ! -L "$file"
        awk -v expected="$file" '$2 == expected { found=1 } END { exit !found }' SHA256SUMS
    done
    sha256sum --strict -c SHA256SUMS
    if [[ "$packaged_worker" == true ]]; then
        test -z "$(find sspks ! -type f ! -type d -print -quit)"
        diff -u <(grep '^sspks/' runtime.list | LC_ALL=C sort) <(find sspks -type f | LC_ALL=C sort)
        # 解包使用 077，运行账号仍需遍历包目录并读取模块、配置和只读挂载的工具。
        find sspks -type d -exec chmod 755 {} +
        find sspks -type f ! -name '*.sh' -exec chmod 644 {} +
        find sspks -type f -name '*.sh' -exec chmod 755 {} +
        for script in sspks/build/*.sh; do bash -n "$script"; done
    fi
    if [[ -f sspks_backup.py ]]; then
        python3 -c 'import ast, pathlib; ast.parse(pathlib.Path("sspks_backup.py").read_text())'
    fi
    grep -qxE '[0-9a-f]{40}' revision
    mkdir new-web
    tar --no-same-owner -xzf web.tar.gz -C new-web
    test -s new-web/index.html
    chmod -R a+rX new-web
    if [[ "$worker_update" == true ]]; then
        if [[ -f sspks_upgrade_contract.py ]]; then
            python3 -B sspks_upgrade_contract.py --check-runtime
        fi
        python3 -B build-worker.py --help >/dev/null
        bash -n build-spk.sh
        if grep -q 'sspks_inputs.sh' build-spk.sh; then
            bash build-spk.sh --check-runtime
        fi
        if [[ -f build-application.sh ]]; then
            bash -n build-application.sh
            python3 -c 'import ast, pathlib; ast.parse(pathlib.Path("package-spk.py").read_text())'
        fi
    fi
)

expected_asset=$(grep -oE 'assets/index-[^" ]+\.js' "$rollback_dir/incoming/new-web/index.html")
test -s "$rollback_dir/incoming/new-web/$expected_asset"
expected_asset_hash=$(sha256sum < "$rollback_dir/incoming/new-web/$expected_asset")
install -m 644 "$incoming/revision" "$rollback_dir/next-revision"
if [[ -f revision ]]; then
    cp -p revision "$rollback_dir/previous-revision"
fi
# 在升级锁内先备齐文件。空间不足或读写失败时，不能把截断的副本当作可回滚版本。
cp -p platform.jar "$rollback_dir/previous.jar.tmp"
cmp -s platform.jar "$rollback_dir/previous.jar.tmp"
mv "$rollback_dir/previous.jar.tmp" "$rollback_dir/previous.jar"
if [[ "$packaged_worker" == true && -f "$incoming/sspks/config/migrate.py" ]]; then
    python3 -IB "$incoming/sspks/config/migrate.py" "$rollback_dir/previous.jar" \
        --installed "$install_dir/sspks/config" --stage "$incoming/sspks/config"
    python3 -IB "$incoming/sspks_upgrade_contract.py" --check-runtime
fi
install -m 644 "$incoming/platform.jar" "$rollback_dir/next.jar"
if [[ ${#runtime_files[@]} -gt 0 ]]; then
    for file in "${runtime_files[@]}"; do
        if [[ -f "$file" ]]; then
            cp -p "$file" "$rollback_dir/previous-$file"
        fi
        if [[ "$file" == runtime.list || "$file" == *.png || "$file" == *.json || "$file" == sspks_backup.py || "$file" == sspks_recovery.py ]]; then
            install -m 644 "$incoming/$file" "$rollback_dir/next-$file"
        else
            install -m 755 "$incoming/$file" "$rollback_dir/next-$file"
        fi
    done
fi

timer_was_active=false
if systemctl is-active --quiet "$timer_unit"; then
    timer_was_active=true
fi
platform_stopped=false
runtime_swap_started=false
timer_restored=false
completed=false

finish() {
    status=$?
    trap - EXIT
    set +e
    if [[ "$platform_stopped" == true && "$completed" == false ]]; then
        rollback_ok=true
        systemctl stop "$platform_unit" || rollback_ok=false
        if [[ ! -e "$rollback_dir/next.jar" ]]; then
            mv -f "$rollback_dir/previous.jar" platform.jar || rollback_ok=false
        fi
        if [[ -d "$rollback_dir/previous-web" ]]; then
            if [[ -d web ]]; then
                mv web "$rollback_dir/failed-web" || rollback_ok=false
            fi
            [[ ! -e web ]] && mv "$rollback_dir/previous-web" web || rollback_ok=false
        fi
        # 用同一文件系统上的重命名结果判断进度，覆盖刚移动完成就被中断的情况。
        if [[ "$packaged_worker" == true && ! -e "$incoming/sspks" ]]; then
            mv sspks "$rollback_dir/failed-sspks" || rollback_ok=false
        fi
        if [[ -d "$rollback_dir/previous-sspks" ]]; then
            [[ ! -e sspks ]] && mv "$rollback_dir/previous-sspks" sspks || rollback_ok=false
        fi
        if [[ "$runtime_swap_started" == true ]]; then
            for file in "${runtime_files[@]}"; do
                [[ ! -e "$rollback_dir/next-$file" ]] || continue
                if [[ -f "$rollback_dir/previous-$file" ]]; then
                    mv -f "$rollback_dir/previous-$file" "$file" || rollback_ok=false
                else
                    rm -f "$file" || rollback_ok=false
                fi
            done
        fi
        if [[ ! -e "$rollback_dir/next-revision" ]]; then
            if [[ -f "$rollback_dir/previous-revision" ]]; then
                mv -f "$rollback_dir/previous-revision" revision || rollback_ok=false
            else
                rm -f revision || rollback_ok=false
            fi
        fi
        # 回退不完整时不启动混合版本，也不恢复定时器领取新任务。
        if [[ "$rollback_ok" == true ]]; then
            systemctl start "$platform_unit" || rollback_ok=false
        fi
        if [[ "$rollback_ok" == true ]]; then
            rollback_ok=false
            for ((attempt=0; attempt<health_attempts; attempt++)); do
                if curl --noproxy '*' -fsS --max-time 2 "$base_url/api/health" 2>/dev/null | grep -q '"status":"UP"'; then
                    rollback_ok=true
                    break
                fi
                sleep 1
            done
            if [[ "$rollback_ok" == true ]]; then
                echo "Release failed. Restored previous application files from $rollback_dir" >&2
            else
                echo "Previous files restored but the service did not recover." >&2
                status=1
            fi
        else
            echo "Release and rollback failed. Inspect the service and files in $rollback_dir." >&2
            status=1
        fi
    fi
    if [[ "$timer_was_active" == true && "$timer_restored" == false && "${rollback_ok:-true}" == true ]]; then
        if ! systemctl start "$timer_unit"; then
            echo "Could not restore $timer_unit. Inspect systemd for its startup error." >&2
            status=1
        fi
    fi
    exit "$status"
}
trap finish EXIT

if [[ "$timer_was_active" == true ]]; then
    systemctl stop "$timer_unit"
fi
# 仅池模式定义了排空信号。旧单实例仍按原方式等待任务完成。
if systemctl is-active --quiet "$worker_unit" &&
   systemctl show -p DropInPaths --value "$worker_unit" | grep -Eq '/sspks-worker-pool[.]conf( |$)'; then
    systemctl reload "$worker_unit"
fi
for ((attempt=0; attempt<60; attempt++)); do
    worker_state=$(systemctl show -p ActiveState --value "$worker_unit")
    if [[ "$worker_state" == inactive || "$worker_state" == failed ]]; then
        break
    fi
    sleep 1
done
if [[ "$worker_state" != inactive && "$worker_state" != failed ]]; then
    echo "The build worker is still active." >&2
    exit 1
fi

systemctl stop "$platform_unit"
platform_stopped=true
mv -f "$rollback_dir/next.jar" platform.jar
mv web "$rollback_dir/previous-web"
mv "$incoming/new-web" web
if [[ ${#runtime_files[@]} -gt 0 ]]; then
    if [[ "$packaged_worker" == true ]]; then
        if [[ -e sspks ]]; then
            mv sspks "$rollback_dir/previous-sspks"
        fi
        mv "$incoming/sspks" sspks
    fi
    runtime_swap_started=true
    for file in "${runtime_files[@]}"; do
        mv -f "$rollback_dir/next-$file" "$file"
    done
fi
systemctl start "$platform_unit"

for ((attempt=0; attempt<health_attempts; attempt++)); do
    if curl --noproxy '*' -fsS --max-time 2 "$base_url/api/health" \
        | grep -q '"status":"UP"' &&
        curl --noproxy '*' -fsS --max-time 2 "$base_url/" \
        | grep -Fq "$expected_asset" &&
        served_asset_hash=$(curl --noproxy '*' -fsS --max-time 5 "$base_url/$expected_asset" | sha256sum) &&
        [[ "$served_asset_hash" == "$expected_asset_hash" ]]; then
        mv -f "$rollback_dir/next-revision" revision
        if [[ "$timer_was_active" == true ]]; then
            if ! systemctl start "$timer_unit"; then
                echo "The build worker timer did not restart. Reverting the release." >&2
                exit 1
            fi
            timer_restored=true
        fi
        completed=true
        echo "Platform release $(cat revision) is healthy."
        echo "Previous application files: $rollback_dir"
        exit 0
    fi
    sleep 1
done
echo "The new release did not pass its health and frontend checks." >&2
exit 1
