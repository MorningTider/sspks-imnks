#!/usr/bin/env bash
# 已配置 LaunchDaemon 的 Mac 单机。只对 launchctl 使用 sudo。
set -euo pipefail
umask 077
app="${SSPKS_HOME:-$HOME/Library/Application Support/SSPKS Platform}"
[[ $# == 1 && -d "$1" && -f "$app/runtime/platform.jar" && -d "$app/web" ]]
app=$(cd -P "$app" && pwd)
stage=$(cd -P "$1" && pwd)
[[ $app != "$stage" && -d "$stage/runtime" && -d "$stage/web" && ! -L "$stage/runtime" && ! -L "$stage/web" ]]
cd "$stage"
# 同一安装只允许一次切换。父 Shell 持有文件描述符，退出时自动释放锁。
if [[ ${CHECK_ONLY:-0} != 1 ]]; then
    exec 9>>"$app/.upgrade.lock"
    "$app/venv/bin/python" -IB - <<'PYLOCK'
import fcntl
import os
try:
    fcntl.flock(9, fcntl.LOCK_EX | fcntl.LOCK_NB)
except BlockingIOError:
    raise SystemExit("已有升级正在执行")
if os.fstat(9).st_dev != os.stat(".").st_dev:
    raise SystemExit("请将交付目录放在安装目录所在的文件系统后重试")
PYLOCK
fi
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
[[ $port =~ ^[1-9][0-9]{0,4}$ ]] && ((port <= 65535)) || exit 2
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
    # 旧库可能没有这两张表。独立重验和可信导入均不占用流水线任务，需分别检查租约。
    local table present
    for table in spk_verification_reports spk_trusted_imports; do
        [[ $active = 0 ]] || break
        present=$(cd "$app/data" && sqlite3 -readonly "$database" "
            SELECT count(*) FROM sqlite_master WHERE type='table' AND name='$table';")
        if [[ $present = 1 ]]; then
            active=$(cd "$app/data" && sqlite3 -readonly "$database" "
                SELECT count(*) FROM $table
                WHERE status='RUNNING' AND created_at > (strftime('%s','now') - 1200) * 1000;")
        fi
    done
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
# 可选。目录由 --init-manager 或 --init-pool 初始化，升级只替换受管理的启动片段。
prepare_pool() {
    [[ -n ${SSPKS_POOL_NAME:-} ]] || return 0
    [[ $SSPKS_POOL_NAME =~ ^[a-z][a-z0-9-]{0,63}$ ]]
    PYTHONPATH="$stage/runtime" "$app/venv/bin/python" -B - "$app" "$SSPKS_POOL_NAME" "$1" <<'PY'
from pathlib import Path
import re
import sys
from sspks.runtime.sspks_pool import manager_credentials, owned, pool_members

app, name, output = Path(sys.argv[1]), sys.argv[2], Path(sys.argv[3])
pool = app / name
managed = (pool / "manager-name").exists()
if managed:
    manager, password = manager_credentials(pool)
    variable = "SPK_POOL_MANAGERS"
    entries = [manager + "=" + password]
else:
    members = pool_members(pool)
    variable = "SPK_WORKER_REGISTRATIONS"
    entries = [key + "=" + (folder / "worker-password").read_text(encoding="ascii").strip()
               for key, folder in members.items()]
owned(pool / "registrations.env", False)
registration = (pool / "registrations.env").read_text(encoding="ascii").strip()
prefix = "export " + variable + "="
if not registration.startswith(prefix) or sorted(registration[len(prefix):].split(",")) != sorted(entries):
    raise SystemExit("Pool registrations do not match private credentials")
for service, lines in {
    "platform": [
        'pool_entries=$(<"$app/' + name + '/registrations.env")',
        'pool_entries=${pool_entries#*=}',
        'case ",${' + variable + ':-}," in',
        '    *,"$pool_entries",*) ;;',
        '    *) ' + variable + '="${' + variable + ':+$' + variable + ',}$pool_entries" ;;',
        'esac',
        'export ' + variable,
        'unset pool_entries',
    ],
    "worker": [
        'unset SPK_POOL_MANAGERS SPK_WORKER_REGISTRATIONS SPK_WORKER_PASSWORD',
        'export SPK_WORKER_POOL="$app/' + name + '"',
        'export SPK_WORKER_POOL_MODE=' + ("managed" if managed else "fixed"),
    ],
}.items():
    filename = "run-" + service + ".sh"
    source = (app / filename).read_text()
    start, end = "# SSPKS pool begin", "# SSPKS pool end"
    source = re.sub("(?ms)^" + start + "\n.*?^" + end + "\n", "", source)
    if len(re.findall(r"(?m)^exec ", source)) != 1 or not re.search(r"(?m)^app=", source):
        raise SystemExit("Unsupported launcher: " + filename)
    block = "\n".join([start, *lines, end, ""])
    target = output / filename
    with target.open("x", encoding="utf-8") as handle:
        handle.write(re.sub(r"(?m)^exec ", lambda _: block + "exec ", source))
    target.chmod(0o700)
if managed:
    print("Validated Worker pool manager:", manager)
else:
    print("Validated Worker pool size:", len(members))
PY
    /bin/bash -n "$1/run-worker.sh"
    /bin/bash -n "$1/run-platform.sh"
}
# 新受管池要收到本次启动后的心跳。常驻数为零时无需等待子进程。
manager_ready() {
    local manager since=$1
    [[ -n ${SSPKS_POOL_NAME:-} && -f "$app/$SSPKS_POOL_NAME/manager-name" ]] || return 0
    manager=$(<"$app/$SSPKS_POOL_NAME/manager-name")
    [[ $manager =~ ^[a-z][a-z0-9-]{0,28}$ ]] || return 1
    [[ $(sqlite3 -readonly "$app/data/platform.db" "SELECT count(*) FROM spk_worker_pools
          WHERE pool='$manager' AND last_seen >= $since * 1000;") == 1 ]]
}
# 启动脚本可能包含本机凭证。临时副本只保存在安装目录，不能随发行包转移。
launch=
cleanup_launch() {
    [[ -n "$launch" ]] || return 0
    rm -f "$launch/run-worker.sh" "$launch/run-platform.sh"
    rmdir "$launch"
    launch=
}
idle
if [[ -n ${SSPKS_POOL_NAME:-} ]]; then
    trap cleanup_launch EXIT
    launch=$(mktemp -d "$app/.pool-launch.XXXXXX")
    prepare_pool "$launch"
fi
# 先检查旧服务与 Worker 的规则是否一致。旧目录保留作回滚，写入只发生在新目录。
policy=("$app/venv/bin/python" -IB "$stage/runtime/sspks/config/migrate.py"
    "$app/runtime/platform.jar" --installed "$app/runtime/sspks/config" --stage "$stage/runtime/sspks/config")
"${policy[@]}" --check
if [[ ${CHECK_ONLY:-0} == 1 ]]; then echo "Preflight ok"; exit 0; fi
sudo -v
previous=$(mktemp -d "$app/rollback.XXXXXX")
worker_stopped=0
platform_stopped=0
new_platform=0
new_worker=0
rollback() {
    local status=$? restored=1
    trap - EXIT
    set +e
    cleanup_launch
    if ((new_worker)); then stop_service worker || restored=0; fi
    if ((new_platform)); then stop_service platform || restored=0; fi
    # 已启动的新进程未能停止时，保留完整现场，禁止替换其正在使用的目录。
    if ((restored)); then
        for part in web runtime; do
            if [[ -d "$previous/$part" ]]; then
                if [[ -d "$app/$part" ]]; then mv "$app/$part" "$previous/failed-$part" || restored=0; fi
                [[ ! -e "$app/$part" ]] && mv "$previous/$part" "$app/$part" || restored=0
            fi
        done
        for script in run-worker.sh run-platform.sh; do
            if [[ -f "$previous/$script" ]]; then mv -f "$previous/$script" "$app/$script" || restored=0; fi
        done
    fi
    if ((restored && platform_stopped)); then start_service platform || restored=0; fi
    if ((restored && worker_stopped)); then start_service worker || restored=0; fi
    if ((!restored)); then
        echo "未能完整恢复旧服务，请检查 $previous 和 LaunchDaemon 状态。" >&2
        exit 1
    fi
    exit "$status"
}
trap rollback EXIT
stop_service worker
worker_stopped=1
idle
stop_service platform
platform_stopped=1
idle
"${policy[@]}"
"$app/venv/bin/python" -IB runtime/sspks_upgrade_contract.py --check-runtime
if [[ -n ${SSPKS_POOL_NAME:-} ]]; then
    for script in run-worker.sh run-platform.sh; do
        mv "$app/$script" "$previous/$script"
        mv "$launch/$script" "$app/$script"
    done
    cleanup_launch
fi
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
        started_at=$(date +%s)
        start_service worker
        new_worker=1
        for j in {1..30}; do
            if manager_ready "$started_at"; then break; fi
            sleep 2
        done
        if ! manager_ready "$started_at"; then
            echo "No new Worker pool heartbeat; rolling back." >&2
            exit 1
        fi
        trap - EXIT
        echo "Ready. Previous release at $previous"
        exit 0
    fi
    sleep 2
done
echo "Health or static asset verification failed; rolling back." >&2
exit 1
