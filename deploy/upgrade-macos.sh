#!/usr/bin/env bash
# 已配置 LaunchDaemon 的 Mac 单机。只对 launchctl 使用 sudo。
set -euo pipefail
umask 077
app="${SSPKS_HOME:-$HOME/Library/Application Support/SSPKS Platform}"
[[ $# == 1 && -d "$1" && -f "$app/runtime/platform.jar" && -d "$app/web" ]]
stage=$(cd "$1" && pwd)
cd "$stage"
shasum -a 256 -c SHA256SUMS >/dev/null
if [[ -f runtime/sspks_upgrade_contract.py ]]; then
    "$app/venv/bin/python" -B runtime/sspks_upgrade_contract.py --check-runtime
fi
"$app/venv/bin/python" -B runtime/build-worker.py --help >/dev/null
bash runtime/build-spk.sh --check-runtime
[[ -s runtime/platform.jar && -s web/index.html ]]
asset=$(grep -oE 'assets/index-[a-zA-Z0-9_-]+\.js' web/index.html)
[[ -s "web/$asset" ]]
port=${SSPKS_PORT:-18090}
base="http://127.0.0.1:$port"
idle() {
    local active database=platform.db
    # macOS 的只读 SQLite 在最后一个连接关闭、WAL 已移除时无法新建共享内存。
    # 仅在服务退出、没有待合并 WAL 的情况下使用静态文件视图。
    if [[ ${platform_stopped:-0} == 1 && ! -s "$app/data/platform.db-wal" ]]; then
        database='file:platform.db?immutable=1'
    fi
    active=$(cd "$app/data" && sqlite3 -readonly "$database" "
        SELECT (SELECT count(*) FROM spk_build_tasks WHERE state IN ('RUNNING','QUEUED','CANCELLING'))
          + (SELECT count(*) FROM upstream_workflow_runs WHERE state IN ('RUNNING','QUEUED'))
          + (SELECT count(*) FROM spk_build_image_preparations WHERE state IN ('RUNNING','QUEUED'));")
    # 老版本没有自动验收表。独立重验不属于流水线任务，单独核对未过期的租约。
    local verification
    verification=$(cd "$app/data" && sqlite3 -readonly "$database" "
        SELECT count(*) FROM sqlite_master WHERE type='table' AND name='spk_verification_reports';")
    if [[ $active = 0 && $verification = 1 ]]; then
        active=$(cd "$app/data" && sqlite3 -readonly "$database" "
            SELECT count(*) FROM spk_verification_reports
            WHERE status='RUNNING' AND created_at > (strftime('%s','now') - 1200) * 1000;")
    fi
    [[ $active = 0 ]] || { echo "Active tasks detected, upgrade cancelled." >&2; return 1; }
}
start_service() {
    sudo -n /bin/launchctl bootstrap system "/Library/LaunchDaemons/com.morningtider.sspks.$1.plist"
}
stop_service() {
    sudo -n /bin/launchctl bootout "system/com.morningtider.sspks.$1"
    for i in {1..20}; do
        if ! /bin/launchctl print "system/com.morningtider.sspks.$1" &>/dev/null; then return 0; fi
        sleep 1
    done
    return 1
}
idle
if [[ ${CHECK_ONLY:-0} == 1 ]]; then echo "Preflight ok"; exit 0; fi
sudo -v
previous=$(mktemp -d "$app/rollback.XXXXXX")
worker_stopped=0
platform_stopped=0
new_platform=0
rollback() {
    set +e
    if ((new_platform)); then stop_service platform; fi
    for part in web runtime; do
        if [[ -d "$previous/$part" ]]; then
            if [[ -d "$app/$part" ]]; then mv "$app/$part" "$stage/failed-$part"; fi
            mv "$previous/$part" "$app/$part"
        fi
    done
    if ((platform_stopped)); then start_service platform; fi
    if ((worker_stopped)); then start_service worker; fi
}
trap rollback EXIT
stop_service worker
worker_stopped=1
idle
stop_service platform
platform_stopped=1
idle
for part in runtime web; do
    mv "$app/$part" "$previous/$part"
    mv "$stage/$part" "$app/$part"
done
start_service platform
new_platform=1
for i in {1..45}; do
    if curl -fs --noproxy '*' --max-time 3 "$base/api/health" | grep -q '"status":"UP"' &&
       curl -fs --noproxy '*' --max-time 3 "$base/" | grep -Fq "$asset" &&
       curl -fs --noproxy '*' --max-time 5 "$base/$asset" | cmp - "$app/web/$asset"; then
        start_service worker
        trap - EXIT
        echo "Ready. Previous release at $previous"
        exit 0
    fi
    sleep 2
done
echo "Health or static asset verification failed; rolling back." >&2
exit 1
