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
incoming="$rollback_dir/incoming"
worker_files=(build-worker.py build-spk.sh)
worker_assets=(default-package-icon-64.png default-package-icon-256.png)
worker_update=false
mkdir "$incoming"
tar -xzf "$release_archive" -C "$incoming"
required_files=(platform.jar web.tar.gz revision)
if [[ -e "$incoming/build-application.sh" || -e "$incoming/package-spk.py" ]]; then
    worker_files+=(build-application.sh package-spk.py)
fi
if [[ -e "$incoming/default-package-icon-64.png" || -e "$incoming/default-package-icon-256.png" ]]; then
    worker_files=(build-worker.py build-spk.sh build-application.sh package-spk.py "${worker_assets[@]}")
fi
if [[ -e "$incoming/build-worker.py" || -e "$incoming/build-spk.sh" || ${#worker_files[@]} -gt 2 ]]; then
    required_files+=("${worker_files[@]}")
    worker_update=true
fi
(
    cd "$incoming"
    for file in "${required_files[@]}"; do
        test -f "$file"
        awk -v expected="$file" '$2 == expected { found=1 } END { exit !found }' SHA256SUMS
    done
    sha256sum --strict -c SHA256SUMS
    grep -qxE '[0-9a-f]{40}' revision
    mkdir new-web
    tar -xzf web.tar.gz -C new-web
    test -s new-web/index.html
    chmod -R a+rX new-web
    if [[ "$worker_update" == true ]]; then
        python3 -c 'import ast, pathlib; ast.parse(pathlib.Path("build-worker.py").read_text())'
        bash -n build-spk.sh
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

timer_was_active=false
if systemctl is-active --quiet "$timer_unit"; then
    timer_was_active=true
fi
platform_stopped=false
worker_swap_started=false
revision_swapped=false
timer_restored=false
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
        if [[ "$worker_swap_started" == true ]]; then
            for file in "${worker_files[@]}"; do
                if [[ -f "$rollback_dir/previous-$file" ]]; then
                    mv -f "$rollback_dir/previous-$file" "$file" || rollback_ok=false
                else
                    rm -f "$file" || rollback_ok=false
                fi
            done
        fi
        if [[ "$revision_swapped" == true ]]; then
            if [[ -f "$rollback_dir/previous-revision" ]]; then
                mv -f "$rollback_dir/previous-revision" revision || rollback_ok=false
            else
                rm -f revision || rollback_ok=false
            fi
        fi
        systemctl start "$platform_unit" || rollback_ok=false
        if [[ "$rollback_ok" == true ]]; then
            echo "Release failed. Restored previous application files from $rollback_dir" >&2
        else
            echo "Release and rollback failed. Inspect the service and files in $rollback_dir." >&2
            status=1
        fi
    fi
    if [[ "$timer_was_active" == true && "$timer_restored" == false ]]; then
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
mv "$incoming/new-web" web
if [[ "$worker_update" == true ]]; then
    for file in "${worker_files[@]}"; do
        if [[ -f "$file" ]]; then
            cp -p "$file" "$rollback_dir/previous-$file"
        fi
        if [[ "$file" == *.png ]]; then
            install -m 644 "$incoming/$file" "$rollback_dir/next-$file"
        else
            install -m 755 "$incoming/$file" "$rollback_dir/next-$file"
        fi
    done
    worker_swap_started=true
    for file in "${worker_files[@]}"; do
        mv -f "$rollback_dir/next-$file" "$file"
    done
fi
systemctl start "$platform_unit"

for ((attempt=0; attempt<30; attempt++)); do
    if curl --noproxy '*' -fsS --max-time 2 http://127.0.0.1:8090/api/health \
        | grep -q '"status":"UP"' &&
        curl --noproxy '*' -fsS --max-time 2 http://127.0.0.1:8090/ \
        | grep -Fq "$expected_asset" &&
        served_asset_hash=$(curl --noproxy '*' -fsS --max-time 5 "http://127.0.0.1:8090/$expected_asset" | sha256sum) &&
        [[ "$served_asset_hash" == "$expected_asset_hash" ]]; then
        mv -f "$rollback_dir/next-revision" revision
        revision_swapped=true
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
