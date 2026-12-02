#!/usr/bin/env bash
# Apply a trusted platform release to an existing systemd installation.
set -euo pipefail

if [[ $# -ne 1 || ! -f "$1" ]]; then
    echo "Usage: $0 /path/to/sspks-platform-release.tar.gz" >&2
    exit 2
fi

release_archive=$(realpath "$1")
install_dir=/opt/sspks-platform
platform_unit=sspks-platform.service
worker_unit=sspks-build-worker.service
timer_unit=sspks-build-worker.timer

cd "$install_dir"
test -f platform.jar
test -d web
exec 9>.upgrade.lock
flock -n 9

umask 077
rollback_dir=$(mktemp -d "$install_dir/release.XXXXXX")
mkdir "$rollback_dir/incoming"
tar -xzf "$release_archive" -C "$rollback_dir/incoming"
(
    cd "$rollback_dir/incoming"
    sha256sum --strict -c SHA256SUMS
    grep -qxE '[0-9a-f]{40}' revision
    mkdir new-web
    tar -xzf web.tar.gz -C new-web
    test -s new-web/index.html
    chmod -R a+rX new-web
)

expected_asset=$(grep -oE 'assets/index-[^" ]+\.js' "$rollback_dir/incoming/new-web/index.html")
test -f "$rollback_dir/incoming/new-web/$expected_asset"

timer_was_active=false
if systemctl is-active --quiet "$timer_unit"; then
    timer_was_active=true
fi
platform_stopped=false
completed=false

finish() {
    status=$?
    trap - EXIT
    set +e
    if [[ "$platform_stopped" == true && "$completed" == false ]]; then
        rollback_ok=true
        systemctl stop "$platform_unit" || rollback_ok=false
        if [[ -f "$rollback_dir/previous.jar" ]]; then
            mv -f "$rollback_dir/previous.jar" platform.jar || rollback_ok=false
        fi
        if [[ -d "$rollback_dir/previous-web" ]]; then
            if [[ -d web ]]; then
                mv web "$rollback_dir/failed-web" || rollback_ok=false
            fi
            mv "$rollback_dir/previous-web" web || rollback_ok=false
        fi
        systemctl start "$platform_unit" || rollback_ok=false
        if [[ "$rollback_ok" == true ]]; then
            echo "Release failed. Restored previous application files from $rollback_dir" >&2
        else
            echo "Release and rollback failed. Inspect the service and files in $rollback_dir." >&2
            status=1
        fi
    fi
    if [[ "$timer_was_active" == true ]]; then
        systemctl start "$timer_unit" || status=1
    fi
    exit "$status"
}
trap finish EXIT

if [[ "$timer_was_active" == true ]]; then
    systemctl stop "$timer_unit"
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
cp -p platform.jar "$rollback_dir/previous.jar"
install -m 644 "$rollback_dir/incoming/platform.jar" "$rollback_dir/next.jar"
mv -f "$rollback_dir/next.jar" platform.jar
mv web "$rollback_dir/previous-web"
mv "$rollback_dir/incoming/new-web" web
systemctl start "$platform_unit"

for ((attempt=0; attempt<30; attempt++)); do
    if curl --noproxy '*' -fsS --max-time 2 http://127.0.0.1:8090/api/health         | grep -q '"status":"UP"' &&
        curl --noproxy '*' -fsS --max-time 2 http://127.0.0.1:8090/         | grep -Fq "$expected_asset"; then
        completed=true
        echo "Platform release $(cat "$rollback_dir/incoming/revision") is healthy."
        echo "Previous application files: $rollback_dir"
        exit 0
    fi
    sleep 1
done
echo "The new release did not pass its health and frontend checks." >&2
exit 1
